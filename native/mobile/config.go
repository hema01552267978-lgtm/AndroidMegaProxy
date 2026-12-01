package mobile

import (
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"strconv"
	"strings"

	tls "github.com/refraction-networking/utls"
)

type config struct {
	AllowInvalidDoHCertificate       bool     `json:"allowInvalidDohCertificate"`
	AllowInsecureDNS                 bool     `json:"allowInsecureDns"`
	AuthProbeHost                    string   `json:"authProbeHost"`
	PreferHTTP3                      bool     `json:"preferHttp3"`
	Type                             string   `json:"type"`
	Host                             string   `json:"host"`
	DialHost                         string   `json:"dialHost"`
	Port                             int      `json:"port"`
	Username                         string   `json:"username"`
	Password                         string   `json:"password"`
	AllowInvalidProxyCertificate     bool     `json:"allowInvalidProxyCertificate"`
	Profile                          string   `json:"profile"`
	CustomJA3                        string   `json:"customJa3"`
	DoHURL                           string   `json:"dohUrl"`
	DoHFallbackURLs                  []string `json:"dohFallbackUrls"`
	AllowIPv6                        bool     `json:"allowIpv6"`
	BypassLocalNetworks              bool     `json:"bypassLocalNetworks"`
	PrivateKey                       string   `json:"privateKey"`
	PrivateKeyPassphrase             string   `json:"privateKeyPassphrase"`
	SSHProfile                       string   `json:"sshProfile"`
	TrustedHostKey                   string   `json:"trustedHostKey"`
	AcceptAnyHostKey                 bool     `json:"acceptAnyHostKey"`
	JumpHost                         string   `json:"jumpHost"`
	JumpDialHost                     string   `json:"jumpDialHost"`
	JumpPort                         int      `json:"jumpPort"`
	JumpUsername                     string   `json:"jumpUsername"`
	JumpPassword                     string   `json:"jumpPassword"`
	JumpPrivateKey                   string   `json:"jumpPrivateKey"`
	JumpPrivateKeyPassphrase         string   `json:"jumpPrivateKeyPassphrase"`
	JumpTrustedHostKey               string   `json:"jumpTrustedHostKey"`
	JumpAllowInvalidProxyCertificate bool     `json:"jumpAllowInvalidProxyCertificate"`
	JumpAcceptAnyHostKey             bool     `json:"jumpAcceptAnyHostKey"`
	SameJumpAuthentication           bool     `json:"sameJumpAuthentication"`
	SSHAuthMode                      string   `json:"sshAuthMode"`
	SSHKeepaliveSeconds              int      `json:"sshKeepaliveSeconds"`
	SSHMaxChannels                   int      `json:"sshMaxChannels"`
	SSHRotationMinutes               int      `json:"sshRotationMinutes"`
	SSHRotationMB                    int      `json:"sshRotationMb"`
	SSHPayload                       string   `json:"sshPayload"`
	SSHPayloadMode                   string   `json:"sshPayloadMode"`
	SSHPayloadTargetHost              string   `json:"sshPayloadTargetHost"`
	SSHPayloadTargetPort              int      `json:"sshPayloadTargetPort"`
}

func parseConfig(raw string) (config, error) {
	var c config
	if len(raw) > 1024*1024 {
		return c, errors.New("native config exceeds 1 MiB")
	}
	if err := json.Unmarshal([]byte(raw), &c); err != nil {
		return c, fmt.Errorf("decode config: %w", err)
	}
	if len(c.DoHFallbackURLs) > 16 {
		return c, errors.New("too many fallback DoH providers")
	}
	if c.SSHKeepaliveSeconds < 0 || c.SSHKeepaliveSeconds > 3600 ||
		c.SSHRotationMinutes < 0 || c.SSHRotationMinutes > 1440 ||
		c.SSHRotationMB < 0 || c.SSHRotationMB > 10240 {
		return c, errors.New("invalid SSH keepalive or rotation limit")
	}
	c.AuthProbeHost = strings.TrimSpace(c.AuthProbeHost)
	if !validAuthProbeHost(c.AuthProbeHost) {
		return c, errors.New("invalid diagnostic probe hostname")
	}
	c.Host = normalizeProxyHost(c.Host)
	c.JumpHost = normalizeProxyHost(c.JumpHost)
	c.DialHost = strings.TrimSpace(c.DialHost)
	if c.Type == "" {
		c.Type = "HTTPS"
	}
	if !validProxyHost(c.Host) {
		return c, errors.New("invalid proxy hostname")
	}
	if c.Type != "HTTPS_JUMP" && net.ParseIP(c.DialHost) == nil {
		return c, errors.New("proxy bootstrap IP is missing or invalid")
	}
	if c.Port < 1 || c.Port > 65535 {
		return c, errors.New("invalid proxy port")
	}
	if c.isHTTPProxy() && (c.Username == "" || c.Password == "") {
		return c, errors.New("basic auth credentials are required")
	}
	if c.isHTTPProxy() && strings.Contains(c.Username, ":") {
		return c, errors.New("basic auth username must not contain a colon")
	}
	if (c.Type == "SSH" || c.Type == "SSH_JUMP") && c.Username == "" {
		return c, errors.New("SSH username is required")
	}
	if c.Type == "SOCKS5" && ((c.Username == "") != (c.Password == "") || len(c.Username) > 255 || len(c.Password) > 255) {
		return c, errors.New("SOCKS5 requires no credentials or a username and password of 1 to 255 UTF-8 bytes each")
	}
	if c.Type == "SSH_JUMP" || c.Type == "HTTPS_JUMP" {
		if !validProxyHost(c.JumpHost) {
			return c, errors.New("invalid jump hostname")
		}
		if net.ParseIP(c.JumpDialHost) == nil {
			return c, errors.New("jump bootstrap IP is missing or invalid")
		}
		if c.JumpPort < 1 || c.JumpPort > 65535 {
			return c, errors.New("invalid jump port")
		}
		if c.SameJumpAuthentication {
			c.JumpPrivateKeyPassphrase = c.PrivateKeyPassphrase
			c.JumpUsername, c.JumpPassword, c.JumpPrivateKey = c.Username, c.Password, c.PrivateKey
		}
		if c.Type == "HTTPS_JUMP" && (c.JumpUsername == "" || c.JumpPassword == "") {
			return c, errors.New("jump basic auth credentials are required")
		}
		if c.Type == "HTTPS_JUMP" && strings.Contains(c.JumpUsername, ":") {
			return c, errors.New("jump basic auth username must not contain a colon")
		}
		if c.JumpUsername == "" {
			return c, errors.New("jump SSH username is required")
		}
	}
	if c.plainDNS() {
		if !c.AllowInsecureDNS {
			return c, errors.New("insecure DNS requires local approval")
		}
		if _, _, err := plainDNSTarget(c.DoHURL); err != nil {
			return c, err
		}
		if len(c.DoHFallbackURLs) != 0 {
			return c, errors.New("plain DNS must not enable DoH fallbacks")
		}
	} else if err := validateDoHURL(c.DoHURL); err != nil {
		return c, err
	}
	for _, fallbackURL := range c.DoHFallbackURLs {
		if err := validateDoHURL(fallbackURL); err != nil {
			return c, fmt.Errorf("invalid fallback DoH URL: %w", err)
		}
	}
	if c.Type == "MASQUE" {
		if _, err := c.quicSpec(); err != nil {
			return c, err
		}
	} else if c.isHTTPS() {
		if _, err := c.helloID(); err != nil {
			return c, err
		}
	}
	if !c.isHTTPProxy() && c.Type != "SSH" && c.Type != "SSH_JUMP" && c.Type != "SOCKS5" {
		return c, fmt.Errorf("unsupported proxy type %q", c.Type)
	}
	if len(c.SSHPayload) > 16*1024 {
		return c, errors.New("SSH payload exceeds 16 KiB")
	}
	if c.SSHPayloadMode == "" { c.SSHPayloadMode = "HTTP" }
	if c.SSHPayloadTargetHost != "" && !validProxyHost(strings.TrimSpace(c.SSHPayloadTargetHost)) { return c, errors.New("invalid SSH payload target host") }
	if c.SSHPayloadTargetPort < 0 || c.SSHPayloadTargetPort > 65535 { return c, errors.New("invalid SSH payload target port") }
	if c.SSHPayloadMode != "HTTP" && c.SSHPayloadMode != "DIRECT" && c.SSHPayloadMode != "WEBSOCKET" {
		return c, errors.New("invalid SSH payload mode")
	}
	if c.SSHAuthMode == "" {
		c.SSHAuthMode = "AUTO"
	}
	if c.SSHAuthMode != "AUTO" && c.SSHAuthMode != "PASSWORD_ONLY" && c.SSHAuthMode != "KEY_ONLY" {
		return c, errors.New("invalid SSH authentication mode")
	}
	if c.SSHMaxChannels == 0 {
		c.SSHMaxChannels = 32
	}
	if c.SSHMaxChannels < 1 || c.SSHMaxChannels > 256 {
		return c, errors.New("invalid SSH channel limit")
	}
	return c, nil
}

func normalizeProxyHost(host string) string {
	host = strings.TrimSpace(host)
	if strings.HasPrefix(host, "[") && strings.HasSuffix(host, "]") && net.ParseIP(host[1:len(host)-1]) != nil {
		return host[1 : len(host)-1]
	}
	return host
}

func validProxyHost(host string) bool {
	return net.ParseIP(host) != nil || (host != "" && !strings.ContainsAny(host, "/: \t\r\n[]@?#%"))
}

func (c config) isHTTPProxy() bool { return c.isHTTPS() || c.Type == "MASQUE" }

func (c config) isHTTPS() bool { return c.Type == "HTTPS" || c.Type == "HTTPS_JUMP" }

func (c config) address() string { return net.JoinHostPort(c.DialHost, strconv.Itoa(c.Port)) }

func (c config) displayAddress() string { return net.JoinHostPort(c.Host, strconv.Itoa(c.Port)) }
func (c config) jumpAddress() string {
	return net.JoinHostPort(c.JumpDialHost, strconv.Itoa(c.JumpPort))
}

func (c config) helloID() (tls.ClientHelloID, error) {
	switch c.Profile {
	case "CHROME_ANDROID":
		return tls.HelloChrome_133, nil
	case "FIREFOX_ANDROID":
		return tls.HelloFirefox_120, nil
	case "EDGE_ANDROID":
		return tls.HelloEdge_85, nil
	case "RANDOMIZED":
		return tls.HelloRandomizedALPN, nil
	case "CUSTOM":
		if _, err := parseJA3(c.CustomJA3); err != nil {
			return tls.ClientHelloID{}, err
		}
		return tls.HelloCustom, nil
	default:
		return tls.ClientHelloID{}, fmt.Errorf("unsupported TLS profile %q", c.Profile)
	}
}

type ja3Spec struct {
	Version    uint16
	Ciphers    []uint16
	Extensions []uint16
	Groups     []uint16
	Points     []uint8
}

func parseJA3(raw string) (ja3Spec, error) {
	var out ja3Spec
	if len(raw) > 8192 {
		return out, errors.New("JA3 is too long")
	}
	fields := strings.Split(strings.TrimSpace(raw), ",")
	if len(fields) != 5 {
		return out, errors.New("JA3 must contain five comma-separated fields")
	}
	values := make([][]uint16, 5)
	for i, field := range fields {
		if field == "" && i > 0 {
			continue
		}
		for _, token := range strings.Split(field, "-") {
			if len(values[i]) >= 256 {
				return out, errors.New("JA3 field contains too many values")
			}
			n, err := strconv.ParseUint(token, 10, 16)
			if err != nil {
				return out, fmt.Errorf("invalid JA3 number %q", token)
			}
			values[i] = append(values[i], uint16(n))
		}
	}
	if len(values[0]) != 1 {
		return out, errors.New("JA3 TLS version is required")
	}
	out.Version, out.Ciphers, out.Extensions, out.Groups = values[0][0], values[1], values[2], values[3]
	if out.Version != tls.VersionTLS12 && out.Version != tls.VersionTLS13 {
		return out, errors.New("JA3 TLS version must be TLS 1.2 or TLS 1.3")
	}
	if len(out.Ciphers) == 0 {
		return out, errors.New("JA3 must contain at least one cipher suite")
	}
	for _, point := range values[4] {
		if point > 255 {
			return out, errors.New("EC point format exceeds 255")
		}
		out.Points = append(out.Points, uint8(point))
	}
	return out, nil
}
