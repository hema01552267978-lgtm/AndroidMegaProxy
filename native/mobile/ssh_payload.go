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
	const split = "\x00SPLIT\x00"
	const delayed = "\x00DELAY_SPLIT\x00"
	payload = strings.ReplaceAll(payload, "[split]", split)
	payload = strings.ReplaceAll(payload, "[delay_split]", delayed)
	for payload != "" {
		splitAt, delayedAt := strings.Index(payload, split), strings.Index(payload, delayed)
		at, marker := splitAt, split
		if delayedAt >= 0 && (at < 0 || delayedAt < at) { at, marker = delayedAt, delayed }
		if at < 0 {
			if _, err := io.WriteString(conn, payload); err != nil { return fmt.Errorf("write SSH payload: %w", err) }
			break
		}
		if at > 0 {
			if _, err := io.WriteString(conn, payload[:at]); err != nil { return fmt.Errorf("write SSH payload: %w", err) }
		}
		payload = payload[at+len(marker):]
		if marker == delayed {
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
	stopCancellation := context.AfterFunc(ctx, func() { _ = conn.Close() })
	defer stopCancellation()
	if len(c.SSHPayload) > 16*1024 { return nil, errors.New("SSH payload exceeds 16 KiB") }
	targetHost := strings.TrimSpace(c.SSHPayloadTargetHost)
	if targetHost == "" { targetHost = c.Host }
	targetPort := c.SSHPayloadTargetPort
	if targetPort == 0 { targetPort = c.Port }
	payload := expandSSHPayload(c.SSHPayload, targetHost, targetPort)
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
	statusBytes, err := reader.ReadSlice('\n')
	total += len(statusBytes)
	if err != nil { return nil, fmt.Errorf("read SSH payload proxy response: %w", err) }
	status := string(statusBytes)
	if !strings.HasPrefix(status, "HTTP/") { return nil, errors.New("SSH payload proxy returned an invalid HTTP status line") }
	fields := strings.Fields(status)
	if len(fields) < 2 || fields[1] != "200" { return nil, fmt.Errorf("SSH payload proxy rejected CONNECT: %s", strings.TrimSpace(status)) }
	for {
		lineBytes, readErr := reader.ReadSlice('\n')
		line := string(lineBytes)
		total += len(lineBytes)
		if total > maxSSHPayloadResponse { return nil, errors.New("SSH payload proxy response headers exceed 64 KiB") }
		if readErr != nil { return nil, fmt.Errorf("read SSH payload proxy headers: %w", readErr) }
		if line == "\r\n" || line == "\n" { break }
	}
	_ = conn.SetDeadline(time.Time{})
	report(reporter, "event=ssh_payload mode=http result=accepted")
	return &bufferedSSHConn{Conn: conn, reader: reader}, nil
}
