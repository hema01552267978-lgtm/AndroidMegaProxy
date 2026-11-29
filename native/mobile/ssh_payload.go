package mobile

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
	"strings"
	"time"
)

const maxSSHPayloadResponse = 64 * 1024

type bufferedSSHConn struct {
	net.Conn
	reader *bufio.Reader
}
func (c *bufferedSSHConn) Read(p []byte) (int, error) { return c.reader.Read(p) }

func expandSSHPayload(template, host string, port int) string {
	crlf := "\r\n"
	replacer := strings.NewReplacer(
		"[method]", "CONNECT", "[host]", host, "[port]", strconv.Itoa(port),
		"[host_port]", net.JoinHostPort(host, strconv.Itoa(port)),
		"[protocol]", "HTTP/1.0", "[ssh]", "SSH-2.0-OpenSSH_8.4",
		"[crlf]", crlf, "[cr]", "\r", "[lf]", "\n", "[lfcr]", "\n\r",
		"\\n", "\n", "\\r", "\r", "[ua]", "MegaProxy Android",
	)
	return replacer.Replace(template)
}

func writePayloadParts(ctx context.Context, conn net.Conn, payload string) error {
	payload = strings.ReplaceAll(payload, "[delay_split]", "\x00DELAY_SPLIT\x00")
	payload = strings.ReplaceAll(payload, "[split]", "\x00SPLIT\x00")
	parts := strings.Split(payload, "\x00SPLIT\x00")
	for i, part := range parts {
		delayed := strings.Contains(part, "\x00DELAY_SPLIT\x00")
		part = strings.ReplaceAll(part, "\x00DELAY_SPLIT\x00", "")
		if part != "" {
			if _, err := io.WriteString(conn, part); err != nil { return fmt.Errorf("write SSH payload: %w", err) }
		}
		if delayed && i < len(parts)-1 {
			timer := time.NewTimer(time.Second)
			select {
			case <-ctx.Done(): timer.Stop(); return ctx.Err()
			case <-timer.C:
			}
		}
	}
	return nil
}

func injectSSHPayload(ctx context.Context, conn net.Conn, c config, reporter Reporter) (net.Conn, error) {
	if c.SSHPayload == "" { return conn, nil }
	if len(c.SSHPayload) > 16*1024 { return nil, errors.New("SSH payload exceeds 16 KiB") }
	payload := expandSSHPayload(c.SSHPayload, c.Host, c.Port)
	deadline := time.Now().Add(12*time.Second)
	if d, ok := ctx.Deadline(); ok && d.Before(deadline) { deadline = d }
	if err := conn.SetDeadline(deadline); err != nil { return nil, err }
	if err := writePayloadParts(ctx, conn, payload); err != nil { return nil, err }
	if c.SSHPayloadMode == "DIRECT" {
		_ = conn.SetDeadline(time.Time{})
		report(reporter, "event=ssh_payload mode=direct result=sent")
		return conn, nil
	}
	reader := bufio.NewReaderSize(conn, 4096)
	total := 0
	status, err := reader.ReadString('\n')
	total += len(status)
	if err != nil { return nil, fmt.Errorf("read SSH payload proxy response: %w", err) }
	if len(status) > 4096 || !strings.HasPrefix(status, "HTTP/") { return nil, errors.New("SSH payload proxy returned an invalid HTTP status line") }
	fields := strings.Fields(status)
	if len(fields) < 2 || fields[1] != "200" { return nil, fmt.Errorf("SSH payload proxy rejected CONNECT: %s", strings.TrimSpace(status)) }
	for {
		line, readErr := reader.ReadString('\n')
		total += len(line)
		if total > maxSSHPayloadResponse { return nil, errors.New("SSH payload proxy response headers exceed 64 KiB") }
		if readErr != nil { return nil, fmt.Errorf("read SSH payload proxy headers: %w", readErr) }
		if line == "\r\n" || line == "\n" { break }
	}
	_ = conn.SetDeadline(time.Time{})
	report(reporter, "event=ssh_payload mode=http result=accepted")
	return &bufferedSSHConn{Conn: conn, reader: reader}, nil
}
