package mobile

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	M "github.com/xjasonlyu/tun2socks/v2/metadata"
	"golang.org/x/crypto/ssh"
)

// sshDialer implements OpenSSH-style dynamic forwarding. SOCKS CONNECT semantics
// are mapped directly to SSH direct-tcpip channels; SSH has no general UDP relay.
type sshDialer struct {
	direct         httpsConnectDialer // Owns bypass and virtual DNS sockets.
	stats          *connectionStats
	config         config
	protector      Protector
	reporter       Reporter
	mu             sync.Mutex
	client         *ssh.Client
	closed         atomic.Bool
	openingMu      sync.Mutex
	openingCancel  context.CancelFunc
	jumpClient     *ssh.Client
	channels       chan struct{}
	sessionCreated time.Time
	sessionBytes   atomic.Uint64
	keepaliveStop  chan struct{}
	dohClient      *http.Client
	dohInFlight    chan struct{}
}

func (d *sshDialer) DialContext(ctx context.Context, metadata *M.Metadata) (net.Conn, error) {
	if metadata.DstPort == 53 {
		return dialDNSStream(ctx, metadata, d.DialUDP, d.direct.own)
	}
	return d.connectTarget(ctx, metadata.DestinationAddress())
}

func (d *sshDialer) connectTarget(ctx context.Context, target string) (net.Conn, error) {
	if d.closed.Load() {
		return nil, net.ErrClosed
	}
	if !d.config.AllowIPv6 {
		host, _, _ := net.SplitHostPort(target)
		if ip := net.ParseIP(host); ip != nil && ip.To4() == nil {
			return nil, errors.New("IPv6 destination blocked by IPv4-only mode")
		}
	}
	if d.config.bypassTarget(target) {
		return d.direct.dialDirect(ctx, d.protectedDialer(), "tcp", target)
	}
	d.rotateIfDue()
	d.mu.Lock()
	if d.channels == nil {
		d.channels = make(chan struct{}, d.config.SSHMaxChannels)
	}
	channels := d.channels
	d.mu.Unlock()
	select {
	case channels <- struct{}{}:
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-d.direct.lifetimeContext().Done():
		return nil, net.ErrClosed
	}
	release := true
	defer func() {
		if release {
			<-channels
		}
	}()
	client, err := d.session(ctx)
	if err != nil {
		report(d.reporter, "event=ssh_session result=failed %s", sshFailureDetails(err))
		return nil, err
	}
	started := time.Now()
	dialContext, cancelDial := context.WithTimeout(ctx, 20*time.Second)
	conn, err, abandoned := dialSSHChannel(dialContext, client, target, func() { <-channels }, func() {
		report(d.reporter, "event=ssh_session result=stalled reason=abandoned_channel_open")
		d.invalidateClient(client)
	}, 30*time.Second)
	if abandoned {
		release = false
	} // The blocked worker keeps its slot until it actually ends.
	cancelDial()
	if err != nil {
		var rejected *ssh.OpenChannelError
		if !errors.As(err, &rejected) && !errors.Is(err, context.Canceled) && !errors.Is(err, context.DeadlineExceeded) {
			d.invalidateClient(client)
		}
		report(d.reporter, "event=connection mode=ssh stage=direct_tcpip result=failed reason=%s", errorClass(err))

		return nil, fmt.Errorf("SSH direct-tcpip: %w", err)
	}

	report(d.reporter, "event=connection mode=ssh stage=direct_tcpip result=success elapsed_ms=%d", time.Since(started).Milliseconds())
	release = false
	tracked := &sshTrackedConn{Conn: conn, release: func() { <-channels }, bytes: &d.sessionBytes}
	return &diagnosticConn{Conn: tracked, connectionID: nextDiagnosticConnectionID(), reporter: d.reporter, stats: d.stats}, nil
}

func (d *sshDialer) session(ctx context.Context) (*ssh.Client, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.closed.Load() {
		return nil, net.ErrClosed
	}
	if d.client != nil {
		return d.client, nil
	}
	d.openingMu.Lock()
	if d.closed.Load() {
		d.openingMu.Unlock()
		return nil, net.ErrClosed
	}
	ctx, cancel := context.WithCancel(ctx)
	d.openingCancel = cancel
	d.openingMu.Unlock()
	defer func() {
		cancel()
		d.openingMu.Lock()
		d.openingCancel = nil
		d.openingMu.Unlock()
	}()
	if d.config.Type == "SSH_JUMP" {
		started := time.Now()
		raw, err := dialMeasuredTCP(ctx, d.protectedDialer(), d.config.jumpAddress(), d.stats)
		if err != nil {
			report(d.reporter, "event=ssh_transport hop=jump stage=tcp_connect result=failed reason=%s elapsed_ms=%d", errorClass(err), time.Since(started).Milliseconds())
			return nil, fmt.Errorf("dial jump host: %w", err)
		}
		report(d.reporter, "event=ssh_transport hop=jump stage=tcp_connect result=success elapsed_ms=%d", time.Since(started).Milliseconds())
		jump, err := newSSHClient(ctx, raw, d.config.JumpHost, d.config.JumpUsername, d.config.JumpPassword, d.config.JumpPrivateKey, d.config.JumpPrivateKeyPassphrase, d.config.JumpTrustedHostKey, d.config.JumpAcceptAnyHostKey, d.config.SSHProfile, d.config.SSHAuthMode, "jump", d.reporter)
		if err != nil {
			raw.Close()
			return nil, err
		}
		started = time.Now()
		nested, err := jump.DialContext(ctx, "tcp", d.config.address())
		if err != nil {
			jump.Close()
			report(d.reporter, "event=ssh_transport hop=destination stage=direct_tcpip result=failed reason=%s elapsed_ms=%d", errorClass(err), time.Since(started).Milliseconds())
			return nil, fmt.Errorf("jump host could not reach destination SSH host: %w", err)
		}
		report(d.reporter, "event=ssh_transport hop=destination stage=direct_tcpip result=success elapsed_ms=%d", time.Since(started).Milliseconds())
		payloadConn, payloadErr := injectSSHPayload(ctx, &sshJumpConn{Conn: nested, transport: raw}, d.config, d.reporter)
		if payloadErr != nil { jump.Close(); return nil, payloadErr }
		destinationHost := strings.TrimSpace(d.config.SSHPayloadTargetHost)
		if destinationHost == "" { destinationHost = d.config.Host }
		client, err := newSSHClient(ctx, payloadConn, destinationHost, d.config.Username, d.config.Password, d.config.PrivateKey, d.config.PrivateKeyPassphrase, d.config.TrustedHostKey, d.config.AcceptAnyHostKey, d.config.SSHProfile, d.config.SSHAuthMode, "destination", d.reporter)
		if err != nil {
			jump.Close()
			return nil, err
		}
		d.jumpClient, d.client = jump, client
	} else {
		started := time.Now()
		raw, err := dialMeasuredTCP(ctx, d.protectedDialer(), d.config.address(), d.stats)
		if err != nil {
			report(d.reporter, "event=ssh_transport hop=destination stage=tcp_connect result=failed reason=%s elapsed_ms=%d", errorClass(err), time.Since(started).Milliseconds())
			return nil, fmt.Errorf("dial SSH host: %w", err)
		}
		report(d.reporter, "event=ssh_transport hop=destination stage=tcp_connect result=success elapsed_ms=%d", time.Since(started).Milliseconds())
		payloadConn, payloadErr := injectSSHPayload(ctx, raw, d.config, d.reporter)
		if payloadErr != nil { raw.Close(); return nil, payloadErr }
		destinationHost := strings.TrimSpace(d.config.SSHPayloadTargetHost)
		if destinationHost == "" { destinationHost = d.config.Host }
		client, err := newSSHClient(ctx, payloadConn, destinationHost, d.config.Username, d.config.Password, d.config.PrivateKey, d.config.PrivateKeyPassphrase, d.config.TrustedHostKey, d.config.AcceptAnyHostKey, d.config.SSHProfile, d.config.SSHAuthMode, "destination", d.reporter)
		if err != nil {
			raw.Close()
			return nil, err
		}
		d.client = client
	}
	report(d.reporter, "event=ssh_session result=established type=%s profile=%s", d.config.Type, d.config.SSHProfile)
	d.sessionCreated = time.Now()
	d.sessionBytes.Store(0)
	d.startKeepalive()
	return d.client, nil
}

// The destination owns its dedicated jump transport. Closing only an SSH
// channel cannot unblock a handshake when the jump peer stops responding.
type sshJumpConn struct {
	net.Conn
	transport net.Conn
}

func (c *sshJumpConn) Close() error { return c.transport.Close() }

func newSSHClient(ctx context.Context, conn net.Conn, hostname, username, password, privateKey, passphrase, trusted string, acceptAny bool, profile, authMode, hop string, reporter Reporter) (*ssh.Client, error) {
	auth, err := sshAuthMethods(privateKey, passphrase, password, authMode)
	if err != nil {
		return nil, err
	}
	cfg := &ssh.ClientConfig{User: username, Auth: auth, HostKeyCallback: hostKeyCallback(trusted, acceptAny, hop), Timeout: 20 * time.Second}
	applySSHProfile(cfg, profile)
	type handshakeResult struct {
		conn     ssh.Conn
		channels <-chan ssh.NewChannel
		requests <-chan *ssh.Request
		err      error
	}
	result := make(chan handshakeResult, 1)
	observed := &sshResponseObserver{Conn: conn, reporter: reporter, hop: hop, started: time.Now()}
	go func() {
		cc, channels, requests, err := ssh.NewClientConn(observed, net.JoinHostPort(hostname, "22"), cfg)
		result <- handshakeResult{conn: cc, channels: channels, requests: requests, err: err}
	}()
	timer := time.NewTimer(20 * time.Second)
	defer timer.Stop()
	var handshake handshakeResult
	select {
	case handshake = <-result:
	case <-ctx.Done():
		conn.Close()
		<-result
		return nil, fmt.Errorf("SSH %s handshake: %w", hop, ctx.Err())
	case <-timer.C:
		conn.Close()
		<-result
		report(reporter, "event=ssh_transport hop=%s stage=handshake_timeout result=failed read_bytes=%d written_bytes=%d", hop, observed.readBytes.Load(), observed.writtenBytes.Load())
		if observed.received.Load() {
			return nil, fmt.Errorf("SSH %s handshake: timeout after server response", hop)
		}
		return nil, fmt.Errorf("SSH %s handshake: timeout before server response", hop)
	}
	cc, channels, requests, err := handshake.conn, handshake.channels, handshake.requests, handshake.err
	if err != nil {
		return nil, fmt.Errorf("SSH %s handshake: %w", hop, err)
	}
	if metadata, ok := cc.(ssh.AlgorithmsConnMetadata); ok {
		report(reporter, "event=ssh_handshake hop=%s result=success %s", hop, sshNegotiationDetails(metadata.Algorithms()))
	} else {
		report(reporter, "event=ssh_handshake hop=%s result=success algorithms=unavailable", hop)
	}
	report(reporter, "event=transport_capability transport=ssh hop=%s client_family=%s server_family=%s direct_tcpip=true multiplexed=true rekey_mb=%d", hop, sshClientFamily(profile), sshServerFamily(string(cc.ServerVersion())), sshRekeyBytes/(1024*1024))
	return ssh.NewClient(cc, channels, requests), nil
}

type sshResponseObserver struct {
	net.Conn
	reporter     Reporter
	hop          string
	started      time.Time
	received     atomic.Bool
	readBytes    atomic.Uint64
	writtenBytes atomic.Uint64
	serverBanner atomic.Bool
	serverBinary atomic.Bool
	clientBanner atomic.Bool
	clientBinary atomic.Bool
}

func (c *sshResponseObserver) Read(p []byte) (int, error) {
	n, err := c.Conn.Read(p)
	if n > 0 {
		c.readBytes.Add(uint64(n))
		if c.received.CompareAndSwap(false, true) {
			report(c.reporter, "event=ssh_transport hop=%s stage=server_response result=received elapsed_ms=%d", c.hop, time.Since(c.started).Milliseconds())
		}
		payload := p[:n]
		if !c.serverBanner.Load() {
			if newline := bytes.IndexByte(payload, '\n'); newline >= 0 && c.serverBanner.CompareAndSwap(false, true) {
				report(c.reporter, "event=ssh_transport hop=%s stage=server_banner result=received elapsed_ms=%d", c.hop, time.Since(c.started).Milliseconds())
				if newline+1 < len(payload) && c.serverBinary.CompareAndSwap(false, true) {
					report(c.reporter, "event=ssh_transport hop=%s stage=server_binary_packet result=received elapsed_ms=%d", c.hop, time.Since(c.started).Milliseconds())
				}
			}
		} else if c.serverBinary.CompareAndSwap(false, true) {
			report(c.reporter, "event=ssh_transport hop=%s stage=server_binary_packet result=received elapsed_ms=%d", c.hop, time.Since(c.started).Milliseconds())
		}
	}
	return n, err
}

func (c *sshResponseObserver) Write(p []byte) (int, error) {
	n, err := c.Conn.Write(p)
	if n > 0 {
		c.writtenBytes.Add(uint64(n))
		payload := p[:n]
		if !c.clientBanner.Load() && bytes.HasPrefix(payload, []byte("SSH-")) && c.clientBanner.CompareAndSwap(false, true) {
			report(c.reporter, "event=ssh_transport hop=%s stage=client_banner result=sent elapsed_ms=%d", c.hop, time.Since(c.started).Milliseconds())
			if newline := bytes.IndexByte(payload, '\n'); newline >= 0 && newline+1 < len(payload) && c.clientBinary.CompareAndSwap(false, true) {
				report(c.reporter, "event=ssh_transport hop=%s stage=client_binary_packet result=sent elapsed_ms=%d", c.hop, time.Since(c.started).Milliseconds())
			}
		} else if c.clientBanner.Load() && c.clientBinary.CompareAndSwap(false, true) {
			report(c.reporter, "event=ssh_transport hop=%s stage=client_binary_packet result=sent elapsed_ms=%d", c.hop, time.Since(c.started).Milliseconds())
		}
	}
	return n, err
}

// CheckSSHKeyPassphrase validates a protected key locally before remembering its phrase.
func CheckSSHKeyPassphrase(privateKey, passphrase string) error {
	if passphrase == "" {
		return errors.New("missing SSH key passphrase")
	}
	_, err := parseSSHKey(privateKey, passphrase)
	return err
}

func parseSSHKey(privateKey, passphrase string) (ssh.Signer, error) {
	if passphrase != "" {
		signer, err := ssh.ParsePrivateKeyWithPassphrase([]byte(privateKey), []byte(passphrase))
		if err != nil {
			return nil, errors.New("cannot unlock SSH private key")
		}
		return signer, nil
	}
	signer, err := ssh.ParsePrivateKey([]byte(privateKey))
	var missing *ssh.PassphraseMissingError
	if errors.As(err, &missing) {
		return nil, errors.New("unlock the SSH private key in the profile editor")
	}
	if err != nil {
		return nil, fmt.Errorf("invalid SSH private key: %w", err)
	}
	return signer, nil
}

func sshAuthMethods(privateKey, passphrase, password, authMode string) ([]ssh.AuthMethod, error) {
	methods := make([]ssh.AuthMethod, 0, 2)
	if authMode != "PASSWORD_ONLY" && strings.TrimSpace(privateKey) != "" {
		signer, err := parseSSHKey(privateKey, passphrase)
		if err != nil {
			return nil, err
		}
		methods = append(methods, ssh.PublicKeys(signer))
	}
	if authMode != "KEY_ONLY" && password != "" {
		methods = append(methods, ssh.Password(password))
		methods = append(methods, ssh.KeyboardInteractive(func(_ string, _ string, questions []string, _ []bool) ([]string, error) {
			answers := make([]string, len(questions))
			for i := range answers {
				answers[i] = password
			}
			return answers, nil
		}))
	}
	return methods, nil
}

func hostKeyCallback(trusted string, acceptAny bool, hop string) ssh.HostKeyCallback {
	return func(_ string, _ net.Addr, key ssh.PublicKey) error {
		fingerprint := ssh.FingerprintSHA256(key)
		if acceptAny || trusted == fingerprint {
			return nil
		}
		if trusted == "" {
			return fmt.Errorf("SSH_HOST_KEY_UNKNOWN|%s|%s|%s", hop, key.Type(), fingerprint)
		}
		return fmt.Errorf("SSH_HOST_KEY_CHANGED|%s|%s|%s|%s", hop, key.Type(), trusted, fingerprint)
	}
}

func applySSHProfile(c *ssh.ClientConfig, profile string) {
	switch profile {
	case "CONNECTBOT":
		c.ClientVersion = "SSH-2.0-ConnectBot"
	case "JUICESSH":
		c.ClientVersion = "SSH-2.0-JuiceSSH"
	case "TERMIUS_ANDROID":
		c.ClientVersion = "SSH-2.0-Termius"
	default:
		// OpenSSH 8.4 is a better claim than a newer banner whose mandatory/default
		// post-quantum proposal cannot be reproduced byte-for-byte by this stack.
		c.ClientVersion = "SSH-2.0-OpenSSH_8.4"
	}
	// This is the common modern OpenSSH-style order supported by x/crypto. It
	// avoids the distinctive Go defaults and weak legacy algorithms while keeping
	// compatibility with ordinary servers and dynamic forwarding (`ssh -D`).
	c.Config.KeyExchanges = []string{
		ssh.KeyExchangeCurve25519,
		ssh.KeyExchangeECDHP256,
		ssh.KeyExchangeECDHP384,
		ssh.KeyExchangeECDHP521,
		ssh.KeyExchangeDHGEXSHA256,
		ssh.KeyExchangeDH16SHA512,
		ssh.KeyExchangeDH14SHA256,
	}
	c.Config.Ciphers = []string{"chacha20-poly1305@openssh.com", "aes128-gcm@openssh.com", "aes256-gcm@openssh.com", "aes128-ctr", "aes192-ctr", "aes256-ctr"}
	c.Config.MACs = []string{ssh.HMACSHA256ETM, ssh.HMACSHA512ETM, ssh.HMACSHA256, ssh.HMACSHA512}
	c.Config.RekeyThreshold = sshRekeyBytes
}

const sshRekeyBytes = 1 << 30

func sshClientFamily(profile string) string {
	switch profile {
	case "CONNECTBOT":
		return "connectbot"
	case "JUICESSH":
		return "juicessh"
	case "TERMIUS_ANDROID":
		return "termius"
	default:
		return "openssh"
	}
}

func sshServerFamily(version string) string {
	value := strings.ToLower(version)
	switch {
	case strings.Contains(value, "openssh"):
		return "openssh"
	case strings.Contains(value, "dropbear"):
		return "dropbear"
	default:
		return "other"
	}
}

func (d *sshDialer) protectedDialer() *net.Dialer {
	return &net.Dialer{Timeout: 15 * time.Second, KeepAlive: 30 * time.Second, Control: func(_, _ string, raw syscall.RawConn) error {
		var protectErr error
		if err := raw.Control(func(fd uintptr) {
			if !d.protector.Protect(int(fd)) {
				protectErr = errors.New("VpnService.protect rejected upstream socket")
			}
		}); err != nil {
			return err
		}
		return protectErr
	}}
}

func (d *sshDialer) DialUDP(metadata *M.Metadata) (net.PacketConn, error) {
	if d.closed.Load() {
		return nil, net.ErrClosed
	}
	if metadata.DstPort != 53 {
		return nil, errUDPBlocked
	}
	client, limiter := d.sharedDoHResources()
	return d.direct.dnsFlows.open(metadata.Network == M.UDP, func() *dohPacketConn {
		packet := newDoHPacketConnWithClient(d.config, d.reporter, d.connectTarget, d.config.DoHURL, client, limiter)
		packet.connectUDP = d.connectDNSUDP
		return packet
	})
}

func (d *sshDialer) sharedDoHResources() (*http.Client, chan struct{}) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.dohClient == nil {
		d.dohClient = newDoHHTTPClient(d.connectTarget, d.config.AllowInvalidDoHCertificate)
	}
	if d.dohInFlight == nil {
		d.dohInFlight = make(chan struct{}, 8)
	}
	return d.dohClient, d.dohInFlight
}

func (d *sshDialer) invalidate() { d.invalidateClient(nil) }

func (d *sshDialer) invalidateClient(expected *ssh.Client) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.invalidateClientLocked(expected)
}

func (d *sshDialer) invalidateClientLocked(expected *ssh.Client) {
	// An error from an old channel must not tear down a replacement session.
	if expected != nil && d.client != expected {
		return
	}
	if d.client != nil {
		d.client.Close()
	}
	if d.jumpClient != nil {
		d.jumpClient.Close()
	}
	d.client, d.jumpClient = nil, nil
	if d.keepaliveStop != nil {
		close(d.keepaliveStop)
		d.keepaliveStop = nil
	}
}

func (d *sshDialer) Close() error {
	d.closed.Store(true)
	_ = d.direct.Close()
	d.openingMu.Lock()
	if d.openingCancel != nil {
		d.openingCancel()
	}
	d.openingMu.Unlock()
	d.invalidate()
	d.mu.Lock()
	if d.dohClient != nil {
		d.dohClient.CloseIdleConnections()
		d.dohClient = nil
	}
	d.mu.Unlock()
	return nil
}

func (d *sshDialer) rotateIfDue() {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.client == nil || len(d.channels) > 0 {
		return
	}
	if d.config.SSHRotationMinutes > 0 && time.Since(d.sessionCreated) >= time.Duration(d.config.SSHRotationMinutes)*time.Minute {
		d.invalidateClientLocked(nil)
		return
	}
	if d.config.SSHRotationMB > 0 && d.sessionBytes.Load() >= uint64(d.config.SSHRotationMB)*1024*1024 {
		d.invalidateClientLocked(nil)
	}
}

func (d *sshDialer) startKeepalive() {
	if d.config.SSHKeepaliveSeconds <= 0 || d.client == nil {
		return
	}
	stop := make(chan struct{})
	d.keepaliveStop = stop
	client := d.client
	interval := time.Duration(d.config.SSHKeepaliveSeconds) * time.Second
	go func() {
		ticker := time.NewTicker(interval)
		defer ticker.Stop()
		for {
			select {
			case <-ticker.C:
				if err := sendSSHKeepalive(client, stop, 10*time.Second); err != nil {
					if errors.Is(err, context.Canceled) {
						return
					}
					report(d.reporter, "event=ssh_keepalive result=failed reason=%s", errorClass(err))
					d.invalidateClient(client)
					return
				}
			case <-stop:
				return
			}
		}
	}()
}

type sshTrackedConn struct {
	net.Conn
	release func()
	bytes   *atomic.Uint64
	once    sync.Once
}

func (c *sshTrackedConn) Read(p []byte) (int, error) {
	n, err := c.Conn.Read(p)
	c.bytes.Add(uint64(n))
	return n, err
}
func (c *sshTrackedConn) Write(p []byte) (int, error) {
	n, err := c.Conn.Write(p)
	c.bytes.Add(uint64(n))
	return n, err
}
func (c *sshTrackedConn) Close() error      { err := c.Conn.Close(); c.once.Do(c.release); return err }
func (c *sshTrackedConn) CloseRead() error  { return closeConnRead(c.Conn) }
func (c *sshTrackedConn) CloseWrite() error { return closeConnWrite(c.Conn) }

// x/crypto's DialContext returns on cancellation while its internal Dial may still
// wait for CHANNEL_OPEN confirmation. Keep admission charged to that worker.
func dialSSHChannel(ctx context.Context, client *ssh.Client, target string, releaseAbandoned, abortStalled func(), grace time.Duration) (net.Conn, error, bool) {
	if err := ctx.Err(); err != nil {
		return nil, err, false
	}
	type result struct {
		conn net.Conn
		err  error
	}
	results := make(chan result)
	workerDone := make(chan struct{})
	go func() {
		defer close(workerDone)
		conn, err := client.Dial("tcp", target)
		select {
		case results <- result{conn, err}:
		case <-ctx.Done():
			if conn != nil {
				_ = conn.Close()
			}
			releaseAbandoned()
		}
	}()
	select {
	case outcome := <-results:
		return outcome.conn, outcome.err, false
	case <-ctx.Done():
		// Cancellation must not release admission early, but a peer that never answers
		// CHANNEL_OPEN must not consume the entire pool forever either.
		go func() {
			timer := time.NewTimer(grace)
			defer timer.Stop()
			select {
			case <-workerDone:
			case <-timer.C:
				select {
				case <-workerDone:
					return
				default:
					abortStalled()
				}
			}
		}()
		return nil, ctx.Err(), true
	}
}

func sendSSHKeepalive(client *ssh.Client, stop <-chan struct{}, timeout time.Duration) error {
	done := make(chan error, 1)
	go func() { _, _, err := client.SendRequest("keepalive@openssh.com", true, nil); done <- err }()
	timer := time.NewTimer(timeout)
	defer timer.Stop()
	select {
	case err := <-done:
		return err
	case <-stop:
		return context.Canceled
	case <-timer.C:
		return context.DeadlineExceeded
	}
}

func (d *sshDialer) connectDNSUDP(ctx context.Context, target string) (net.PacketConn, error) {
	return directDNSUDP(ctx, target, &d.direct, d.protector)
}
