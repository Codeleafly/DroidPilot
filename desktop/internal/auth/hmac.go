package auth

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"strings"
)

type ParsedConnectUrl struct {
	WsEndpointURL string
	PairingCode   string
	IsInsecureWs  bool
	Host          string
}

func ParseSmartUrl(rawURL string) (ParsedConnectUrl, error) {
	trimmed := strings.TrimSpace(rawURL)
	if trimmed == "" {
		return ParsedConnectUrl{}, fmt.Errorf("connection URL is empty")
	}
	u, err := url.Parse(trimmed)
	if err != nil {
		return ParsedConnectUrl{}, fmt.Errorf("invalid URL: %w", err)
	}
	scheme := strings.ToLower(u.Scheme)
	if scheme != "ws" && scheme != "wss" {
		return ParsedConnectUrl{}, fmt.Errorf("URL must start with ws:// or wss://")
	}
	host := u.Hostname()
	if host == "" {
		return ParsedConnectUrl{}, fmt.Errorf("connection URL missing host")
	}

	q := u.Query()
	code := strings.TrimSpace(q.Get("code"))
	q.Del("code")

	normPath := u.Path
	if normPath == "" || normPath == "/" {
		normPath = "/ws"
	}

	endpoint := url.URL{
		Scheme:   scheme,
		Host:     u.Host,
		Path:     normPath,
		RawQuery: q.Encode(),
	}

	return ParsedConnectUrl{
		WsEndpointURL: endpoint.String(),
		PairingCode:   code,
		IsInsecureWs:  scheme == "ws",
		Host:          host,
	}, nil
}

func Sha256Hex(data []byte) string {
	sum := sha256.Sum256(data)
	return hex.EncodeToString(sum[:])
}

func HmacSha256Hex(secret string, message string) string {
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(message))
	return hex.EncodeToString(mac.Sum(nil))
}

func SignChallenge(secret, nonce, deviceID string, serverTs int64) string {
	return HmacSha256Hex(secret, fmt.Sprintf("%s:%s:%d", nonce, deviceID, serverTs))
}

func DeriveSessionSecret(sessionToken string) string {
	return Sha256Hex([]byte(sessionToken))
}

func LoadOrCreateDeviceID(stateDir string) (string, error) {
	if stateDir == "" {
		home, err := os.UserHomeDir()
		if err != nil {
			home = os.TempDir()
		}
		stateDir = filepath.Join(home, ".omnipilot")
	}
	if err := os.MkdirAll(stateDir, 0o700); err != nil {
		return "", err
	}
	idFile := filepath.Join(stateDir, "agent_device_id")
	if b, err := os.ReadFile(idFile); err == nil {
		if existing := strings.TrimSpace(string(b)); existing != "" {
			return existing, nil
		}
	}

	var raw [16]byte
	if _, err := rand.Read(raw[:]); err != nil {
		return "", err
	}
	raw[6] = (raw[6] & 0x0f) | 0x40
	raw[8] = (raw[8] & 0x3f) | 0x80
	id := fmt.Sprintf("%08x-%04x-%04x-%04x-%012x", raw[0:4], raw[4:6], raw[6:8], raw[8:10], raw[10:16])
	_ = os.WriteFile(idFile, []byte(id+"\n"), 0o600)
	return id, nil
}
