package mobile

import (
	"context"
	"io"
	"net"
	"strings"
	"testing"
	"time"
)

func TestExpandSSHPayloadPlaceholders(t *testing.T) {
	got := expandSSHPayload("[method] [host_port] [protocol][crlf]X:[host]:[port][crlf][ua]", "ssh.example", 22)
	want := "CONNECT ssh.example:22 HTTP/1.0\r\nX:ssh.example:22\r\nMegaProxy Android"
	if got != want { t.Fatalf("payload expansion = %q, want %q", got, want) }
}

func TestInjectSSHPayloadWaitsForHTTP200AndPreservesBufferedSSHBanner(t *testing.T) {
	client, server := net.Pipe()
	defer client.Close()
	defer server.Close()
	done := make(chan error, 1)
	go func() {
		defer server.Close()
		reader := make([]byte, 256)
		n, err := server.Read(reader)
		if err != nil { done <- err; return }
		request := string(reader[:n])
		if !strings.Contains(request, "CONNECT ssh.example:22 HTTP/1.0\r\n") { done <- io.ErrUnexpectedEOF; return }
		_, err = io.WriteString(server, "HTTP/1.1 200 Connection established\r\nX-Test: ok\r\n\r\nSSH-2.0-fixture\r\n")
		done <- err
	}()
	cfg := config{Host:"ssh.example", Port:22, SSHPayload:"[method] [host_port] [protocol][crlf][crlf]", SSHPayloadMode:"HTTP"}
	conn, err := injectSSHPayload(context.Background(), client, cfg, nil)
	if err != nil { t.Fatal(err) }
	banner := make([]byte, len("SSH-2.0-fixture\r\n"))
	if _, err := io.ReadFull(conn, banner); err != nil { t.Fatal(err) }
	if string(banner) != "SSH-2.0-fixture\r\n" { t.Fatalf("banner = %q", banner) }
	if err := <-done; err != nil { t.Fatal(err) }
}

func TestInjectSSHPayloadRejectsNon200(t *testing.T) {
	client, server := net.Pipe()
	defer client.Close()
	defer server.Close()
	go func() {
		buf := make([]byte, 256)
		_, _ = server.Read(buf)
		_, _ = io.WriteString(server, "HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\n\r\n")
	}()
	cfg := config{Host:"ssh.example", Port:22, SSHPayload:"CONNECT [host_port] HTTP/1.0[crlf][crlf]", SSHPayloadMode:"HTTP"}
	if _, err := injectSSHPayload(context.Background(), client, cfg, nil); err == nil || !strings.Contains(err.Error(), "407") {
		t.Fatalf("expected HTTP 407 rejection, got %v", err)
	}
}

func TestInjectSSHPayloadDirectModeSkipsHTTPResponse(t *testing.T) {
	client, server := net.Pipe()
	defer client.Close()
	defer server.Close()
	done := make(chan string, 1)
	go func() { b:=make([]byte,64); n,_:=server.Read(b); done<-string(b[:n]) }()
	cfg := config{Host:"ssh.example", Port:22, SSHPayload:"RAW [host][crlf]", SSHPayloadMode:"DIRECT"}
	conn, err := injectSSHPayload(context.Background(), client, cfg, nil)
	if err != nil { t.Fatal(err) }
	if conn != client { t.Fatal("direct mode replaced the connection") }
	select {
	case got:=<-done:
		if got!="RAW ssh.example\r\n" { t.Fatalf("payload = %q",got) }
	case <-time.After(time.Second): t.Fatal("payload was not written")
	}
}
