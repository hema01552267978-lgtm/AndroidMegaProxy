package mobile

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

const maxSSHPayloadResponse = 64 * 1024
const websocketGUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

type bufferedSSHConn struct {
	net.Conn
	reader *bufio.Reader
}
func (c *bufferedSSHConn) Read(p []byte) (int, error) { return c.reader.Read(p) }

func expandSSHPayload(template, host string, port int) string {
	return expandSSHPayloadWithKey(template, host, port, "")
}

func expandSSHPayloadWithKey(template, host string, port int, websocketKey string) string {
	crlf := "\r\n"
	replacer := strings.NewReplacer(
		"[method]", "CONNECT", "[host]", host, "[port]", strconv.Itoa(port),
		"[host_port]", net.JoinHostPort(host, strconv.Itoa(port)),
		"[protocol]", "HTTP/1.0", "[ssh]", "SSH-2.0-OpenSSH_8.4",
		"[crlf]", crlf, "[cr]", "\r", "[lf]", "\n", "[lfcr]", "\n\r",
		"[ua]", "MegaProxy Android", "[ws_key]", websocketKey,
		"\\n", "\n", "\\r", "\r",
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

func websocketAccept(key string) string {
	sum := sha1.Sum([]byte(key + websocketGUID))
	return base64.StdEncoding.EncodeToString(sum[:])
}

func websocketPayloadKey(payload, generated string) (string, string, error) {
	lines := strings.Split(payload, "\r\n")
	found := false
	for i, line := range lines {
		if strings.HasPrefix(strings.ToLower(line), "sec-websocket-key:") {
			lines[i] = "Sec-WebSocket-Key: " + generated
			found = true
		}
	}
	if !found {
		joined := strings.Join(lines, "\r\n")
		if !strings.Contains(joined, "\r\n\r\n") {
			return "", "", errors.New("WebSocket payload must end its HTTP headers with a blank line")
		}
		joined = strings.Replace(joined, "\r\n\r\n", "\r\nSec-WebSocket-Key: "+generated+"\r\n\r\n", 1)
		payload = joined
	} else {
		payload = strings.Join(lines, "\r\n")
	}
	req, err := http.ReadRequest(bufio.NewReader(strings.NewReader(payload)))
	if err != nil { return "", "", fmt.Errorf("invalid WebSocket payload request: %w", err) }
	defer req.Body.Close()
	if req.Method != http.MethodGet { return "", "", errors.New("WebSocket payload must use GET") }
	if !strings.EqualFold(req.Header.Get("Upgrade"), "websocket") {
		return "", "", errors.New("WebSocket payload is missing Upgrade: websocket")
	}
	if !strings.Contains(strings.ToLower(req.Header.Get("Connection")), "upgrade") {
		return "", "", errors.New("WebSocket payload is missing Connection: Upgrade")
	}
	return payload, req.Header.Get("Sec-WebSocket-Key"), nil
}

type websocketSSHConn struct {
	net.Conn
	reader *bufio.Reader
	readMu sync.Mutex
	writeMu sync.Mutex
	readBuf []byte
	fragment []byte
	fragmentOpcode byte
	closeOnce sync.Once
}

func (c *websocketSSHConn) writeFrame(opcode byte, payload []byte) error {
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	if len(payload) > 16*1024*1024 { return errors.New("WebSocket frame exceeds 16 MiB") }
	header := make([]byte, 0, 14+len(payload))
	header = append(header, 0x80|opcode)
	switch n := len(payload); {
	case n < 126:
		header = append(header, 0x80|byte(n))
	case n <= 65535:
		header = append(header, 0x80|126, byte(n>>8), byte(n))
	default:
		header = append(header, 0x80|127, 0, 0, 0, 0, byte(uint64(n)>>24), byte(uint64(n)>>16), byte(uint64(n)>>8), byte(n))
	}
	var mask [4]byte
	if _, err := rand.Read(mask[:]); err != nil { return err }
	header = append(header, mask[:]...)
	masked := make([]byte, len(payload))
	for i := range payload { masked[i] = payload[i] ^ mask[i&3] }
	if err := writeAll(c.Conn, header); err != nil { return err }
	return writeAll(c.Conn, masked)
}

func writeAll(w io.Writer, p []byte) error {
	for len(p) > 0 {
		n, err := w.Write(p)
		if err != nil { return err }
		if n == 0 { return io.ErrShortWrite }
		p = p[n:]
	}
	return nil
}

func (c *websocketSSHConn) readFrame() (byte, bool, []byte, error) {
	var h [2]byte
	if _, err := io.ReadFull(c.reader, h[:]); err != nil { return 0, false, nil, err }
	if h[0]&0x70 != 0 { return 0, false, nil, errors.New("unsupported WebSocket RSV bits") }
	opcode := h[0] & 0x0f
	masked := h[1]&0x80 != 0
	n := uint64(h[1] & 0x7f)
	if n == 126 {
		var b [2]byte
		if _, err := io.ReadFull(c.reader, b[:]); err != nil { return 0, false, nil, err }
		n = uint64(binary.BigEndian.Uint16(b[:]))
	} else if n == 127 {
		var b [8]byte
		if _, err := io.ReadFull(c.reader, b[:]); err != nil { return 0, false, nil, err }
		n = binary.BigEndian.Uint64(b[:])
		if n>>63 != 0 { return 0, false, nil, errors.New("invalid WebSocket frame length") }
	}
	if n > 16*1024*1024 { return 0, false, nil, errors.New("WebSocket frame exceeds 16 MiB") }
	var mask [4]byte
	if masked { if _, err := io.ReadFull(c.reader, mask[:]); err != nil { return 0, false, nil, err } }
	payload := make([]byte, int(n))
	if _, err := io.ReadFull(c.reader, payload); err != nil { return 0, false, nil, err }
	if masked { for i := range payload { payload[i] ^= mask[i&3] } }
	return opcode, h[0]&0x80 != 0, payload, nil
}

func (c *websocketSSHConn) Read(p []byte) (int, error) {
	c.readMu.Lock()
	defer c.readMu.Unlock()
	for len(c.readBuf) == 0 {
		opcode, fin, payload, err := c.readFrame()
		if err != nil { return 0, err }
		switch opcode {
		case 0x0:
			if c.fragmentOpcode == 0 { return 0, errors.New("unexpected WebSocket continuation frame") }
			c.fragment = append(c.fragment, payload...)
			if len(c.fragment) > 16*1024*1024 { return 0, errors.New("fragmented WebSocket message exceeds 16 MiB") }
			if fin { c.readBuf = c.fragment; c.fragment = nil; c.fragmentOpcode = 0 }
		case 0x1, 0x2:
			if c.fragmentOpcode != 0 { return 0, errors.New("interleaved fragmented WebSocket messages") }
			if fin { c.readBuf = payload } else { c.fragmentOpcode = opcode; c.fragment = append(c.fragment[:0], payload...) }
		case 0x8:
			return 0, io.EOF
		case 0x9:
			if err := c.writeFrame(0xA, payload); err != nil { return 0, err }
		case 0xA:
			continue
		default:
			return 0, fmt.Errorf("unsupported WebSocket opcode %d", opcode)
		}
	}
	n := copy(p, c.readBuf)
	c.readBuf = c.readBuf[n:]
	return n, nil
}

func (c *websocketSSHConn) Write(p []byte) (int, error) {
	written := 0
	for len(p) > 0 {
		n := len(p)
		if n > 16*1024 { n = 16*1024 }
		if err := c.writeFrame(0x2, p[:n]); err != nil { return written, err }
		written += n
		p = p[n:]
	}
	return written, nil
}

func (c *websocketSSHConn) Close() error {
	c.closeOnce.Do(func() { _ = c.writeFrame(0x8, nil) })
	return c.Conn.Close()
}
func (c *websocketSSHConn) CloseRead() error { return closeConnRead(c.Conn) }
func (c *websocketSSHConn) CloseWrite() error { return closeConnWrite(c.Conn) }

func injectWebSocketPayload(ctx context.Context, conn net.Conn, payload string, reporter Reporter) (net.Conn, error) {
	var keyBytes [16]byte
	if _, err := rand.Read(keyBytes[:]); err != nil { return nil, fmt.Errorf("generate WebSocket key: %w", err) }
	key := base64.StdEncoding.EncodeToString(keyBytes[:])
	payload = strings.ReplaceAll(payload, "[ws_key]", key)
	payload, key, err := websocketPayloadKey(payload, key)
	if err != nil { return nil, err }
	if err := writePayloadParts(ctx, conn, payload); err != nil { return nil, err }
	reader := bufio.NewReaderSize(conn, 4096)
	response, err := http.ReadResponse(reader, &http.Request{Method: http.MethodGet})
	if err != nil { return nil, fmt.Errorf("read WebSocket upgrade response: %w", err) }
	if response.StatusCode != http.StatusSwitchingProtocols {
		_ = response.Body.Close()
		return nil, fmt.Errorf("WebSocket upgrade rejected: %s", response.Status)
	}
	if !strings.EqualFold(response.Header.Get("Upgrade"), "websocket") ||
		!strings.Contains(strings.ToLower(response.Header.Get("Connection")), "upgrade") {
		return nil, errors.New("invalid WebSocket upgrade response headers")
	}
	if response.Header.Get("Sec-WebSocket-Accept") != websocketAccept(key) {
		return nil, errors.New("WebSocket server returned an invalid Sec-WebSocket-Accept")
	}
	_ = conn.SetDeadline(time.Time{})
	report(reporter, "event=ssh_payload mode=websocket result=accepted")
	return &websocketSSHConn{Conn: conn, reader: reader}, nil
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
	deadline := time.Now().Add(12*time.Second)
	if d, ok := ctx.Deadline(); ok && d.Before(deadline) { deadline = d }
	if err := conn.SetDeadline(deadline); err != nil { return nil, err }
	if c.SSHPayloadMode == "WEBSOCKET" {
		payload := expandSSHPayloadWithKey(c.SSHPayload, targetHost, targetPort, "")
		return injectWebSocketPayload(ctx, conn, payload, reporter)
	}
	payload := expandSSHPayload(c.SSHPayload, targetHost, targetPort)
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
