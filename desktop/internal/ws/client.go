package ws

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/sha1"
	"crypto/tls"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"runtime"
	"strings"
	"sync"
	"time"

	"github.com/Codeleafly/OmniPilot/desktop/internal/auth"
	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

const wsMagicGUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
const binaryChunkSize = 512 * 1024
const maxIncomingBinaryChunks = 100_000

type ConnectionState string

const (
	StateDisconnected   ConnectionState = "DISCONNECTED"
	StateConnecting     ConnectionState = "CONNECTING"
	StateAuthenticating ConnectionState = "AUTHENTICATING"
	StateConnected      ConnectionState = "CONNECTED"
	StateReconnecting   ConnectionState = "RECONNECTING"
)

type StatusUpdate struct {
	State        ConnectionState
	Host         string
	ErrorMessage string
}

type CommandHandler func(ctx context.Context, id string, command string, params json.RawMessage, uploaded []byte)

type Client struct {
	deviceID     string
	deviceName   string
	platformName string
	osVersion    string
	capabilities []string
	handler      CommandHandler
	onStatus     func(StatusUpdate)

	mu            sync.Mutex
	writeMu       sync.Mutex
	conn          net.Conn
	shouldRun     bool
	endpointURL   string
	hostLabel     string
	pairingSecret string
	sessionToken  string
	sessionSecret string
	reconnectTry  int
	state         ConnectionState
	stopCh        chan struct{}
	cmdCancel     context.CancelFunc

	inMu       sync.Mutex
	inChunks   map[string]map[int][]byte
	inTotals   map[string]int
	inExpected map[string]string
}

func NewClient(deviceID, deviceName, platformName, osVersion string, capabilities []string, handler CommandHandler, onStatus func(StatusUpdate)) *Client {
	if deviceName == "" {
		if h, err := os.Hostname(); err == nil && h != "" {
			deviceName = h
		} else {
			deviceName = platformName + "-host"
		}
	}
	return &Client{
		deviceID:     deviceID,
		deviceName:   deviceName,
		platformName: platformName,
		osVersion:    osVersion,
		capabilities: capabilities,
		handler:      handler,
		onStatus:     onStatus,
		state:        StateDisconnected,
		inChunks:     make(map[string]map[int][]byte),
		inTotals:     make(map[string]int),
		inExpected:   make(map[string]string),
	}
}

func (c *Client) Connect(rawURL string, allowInsecure bool) error {
	parsed, err := auth.ParseSmartUrl(rawURL)
	if err != nil {
		c.setStatus(StateDisconnected, "", err.Error())
		return err
	}
	if parsed.IsInsecureWs && !allowInsecure {
		err := errors.New("insecure ws:// blocked; pass --allow-insecure-ws or use wss://")
		c.setStatus(StateDisconnected, parsed.Host, err.Error())
		return err
	}

	c.Disconnect(true)

	c.mu.Lock()
	c.shouldRun = true
	c.endpointURL = parsed.WsEndpointURL
	c.hostLabel = parsed.Host
	c.pairingSecret = parsed.PairingCode
	c.reconnectTry = 0
	c.stopCh = make(chan struct{})
	stopCh := c.stopCh
	c.mu.Unlock()

	go c.connectionLoop(stopCh)
	return nil
}

func (c *Client) Wait() {
	c.mu.Lock()
	ch := c.stopCh
	c.mu.Unlock()
	if ch != nil {
		<-ch
	}
}

func closeStopChLocked(ch chan struct{}) {
	if ch == nil {
		return
	}
	select {
	case <-ch:
	default:
		close(ch)
	}
}

func (c *Client) Disconnect(clearCredentials bool) {
	c.mu.Lock()
	wasActive := c.shouldRun || c.state != StateDisconnected || c.conn != nil
	c.shouldRun = false
	if c.cmdCancel != nil {
		c.cmdCancel()
		c.cmdCancel = nil
	}
	conn := c.conn
	c.conn = nil
	if clearCredentials {
		c.pairingSecret = ""
		c.sessionToken = ""
		c.sessionSecret = ""
	}
	stopCh := c.stopCh
	c.stopCh = nil
	closeStopChLocked(stopCh)
	c.mu.Unlock()

	if conn != nil {
		_ = c.writeRawFrame(conn, func() ([]byte, error) {
			return EncodeCloseFrame(1000, "User disconnected", true)
		})
		_ = conn.Close()
	}
	c.clearIncoming()
	if wasActive {
		c.setStatus(StateDisconnected, "", "")
	}
}

func (c *Client) SendCommandResponse(id string, ok bool, data any, cmdErr *protocol.CmdErrorDto) error {
	msg := protocol.CmdResponseMsg{
		Type:  "cmd_response",
		ID:    id,
		OK:    ok,
		Data:  data,
		Error: cmdErr,
	}
	raw, err := json.Marshal(msg)
	if err != nil {
		return err
	}
	return c.sendText(string(raw))
}

func (c *Client) SendDeviceStatus(status protocol.DeviceStatusMsg) error {
	c.mu.Lock()
	connected := c.state == StateConnected
	c.mu.Unlock()
	if !connected {
		return nil
	}
	status.Type = "device_status"
	raw, err := json.Marshal(status)
	if err != nil {
		return err
	}
	return c.sendText(string(raw))
}

func (c *Client) SendBinaryPayload(id, kind, mime string, data []byte, sha256Hex string) (int, error) {
	totalChunks := (len(data) + binaryChunkSize - 1) / binaryChunkSize
	if totalChunks < 1 {
		totalChunks = 1
	}
	for i := 0; i < totalChunks; i++ {
		start := i * binaryChunkSize
		end := start + binaryChunkSize
		if end > len(data) {
			end = len(data)
		}
		slice := data[start:end]
		framePayload, err := protocol.EncodeBinaryFrame(protocol.BinaryFrameMetadata{
			ID:          id,
			Kind:        kind,
			Mime:        mime,
			ChunkIndex:  i,
			TotalChunks: totalChunks,
			Sha256:      sha256Hex,
		}, slice)
		if err != nil {
			return 0, err
		}
		if err := c.sendBinary(framePayload); err != nil {
			return 0, err
		}
	}
	return totalChunks, nil
}

func (c *Client) sendText(text string) error {
	c.mu.Lock()
	conn := c.conn
	c.mu.Unlock()
	if conn == nil {
		return errors.New("websocket not connected")
	}
	return c.writeRawFrame(conn, func() ([]byte, error) {
		return EncodeTextFrame(text, true)
	})
}

func (c *Client) sendBinary(payload []byte) error {
	c.mu.Lock()
	conn := c.conn
	c.mu.Unlock()
	if conn == nil {
		return errors.New("websocket not connected")
	}
	return c.writeRawFrame(conn, func() ([]byte, error) {
		return EncodeBinaryFrame(payload, true)
	})
}

func (c *Client) writeRawFrame(conn net.Conn, build func() ([]byte, error)) error {
	frame, err := build()
	if err != nil {
		return err
	}
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	_ = conn.SetWriteDeadline(time.Now().Add(15 * time.Second))
	_, err = conn.Write(frame)
	_ = conn.SetWriteDeadline(time.Time{})
	return err
}

func (c *Client) setStatus(state ConnectionState, host, errMsg string) {
	c.mu.Lock()
	c.state = state
	c.mu.Unlock()
	if c.onStatus != nil {
		c.onStatus(StatusUpdate{State: state, Host: host, ErrorMessage: errMsg})
	}
}

func (c *Client) connectionLoop(stopCh chan struct{}) {
	for {
		c.mu.Lock()
		if !c.shouldRun || c.stopCh != stopCh {
			c.mu.Unlock()
			return
		}
		endpoint := c.endpointURL
		host := c.hostLabel
		attempt := c.reconnectTry
		c.mu.Unlock()

		if attempt > 0 {
			c.setStatus(StateReconnecting, host, fmt.Sprintf("Reconnecting (attempt %d)...", attempt))
		} else {
			c.setStatus(StateConnecting, host, "")
		}

		closeCode, reason, err := c.runOnce(stopCh, endpoint, host)

		c.mu.Lock()
		isOwner := c.stopCh == stopCh
		if isOwner {
			if c.cmdCancel != nil {
				c.cmdCancel()
				c.cmdCancel = nil
			}
			c.conn = nil
		}
		shouldRun := c.shouldRun && isOwner
		c.mu.Unlock()
		if !isOwner {
			return
		}
		c.clearIncoming()

		if !shouldRun || closeCode == 4001 || closeCode == 4003 {
			c.mu.Lock()
			isOwner = c.stopCh == stopCh
			if isOwner {
				c.shouldRun = false
				closeStopChLocked(stopCh)
			}
			c.mu.Unlock()
			if !isOwner {
				return
			}
			msg := reason
			if msg == "" && err != nil {
				msg = err.Error()
			}
			c.setStatus(StateDisconnected, host, msg)
			return
		}

		shift := attempt
		if shift > 4 {
			shift = 4
		}
		delay := time.Duration(1<<shift) * time.Second
		if delay > 15*time.Second {
			delay = 15 * time.Second
		}
		c.mu.Lock()
		isOwner = c.stopCh == stopCh
		if isOwner {
			c.reconnectTry++
		}
		c.mu.Unlock()
		if !isOwner {
			return
		}

		errText := reason
		if errText == "" && err != nil {
			errText = err.Error()
		}
		c.setStatus(StateReconnecting, host, fmt.Sprintf("Reconnecting in %s (%s)", delay, errText))

		select {
		case <-stopCh:
			return
		case <-time.After(delay):
		}
	}
}

func (c *Client) runOnce(stopCh chan struct{}, endpointURL, hostLabel string) (int, string, error) {
	conn, br, buffered, err := dialWebSocket(endpointURL)
	if err != nil {
		return 1006, err.Error(), err
	}
	defer conn.Close()

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	c.mu.Lock()
	if !c.shouldRun || c.stopCh != stopCh {
		c.mu.Unlock()
		return 1000, "stopped", nil
	}
	c.conn = conn
	c.cmdCancel = cancel
	c.mu.Unlock()

	c.setStatus(StateAuthenticating, hostLabel, "")

	parser := NewFrameParser(false, DefaultMaxPayload)
	if len(buffered) > 0 {
		frames, err := parser.Push(buffered)
		if err != nil {
			return 1002, err.Error(), err
		}
		for _, f := range frames {
			if code, reason, done := c.dispatchWsFrame(ctx, conn, f); done {
				return code, reason, nil
			}
		}
	}

	buf := make([]byte, 32*1024)
	for {
		n, readErr := br.Read(buf)
		if n > 0 {
			frames, parseErr := parser.Push(buf[:n])
			if parseErr != nil {
				return 1002, parseErr.Error(), parseErr
			}
			for _, f := range frames {
				if code, reason, done := c.dispatchWsFrame(ctx, conn, f); done {
					return code, reason, nil
				}
			}
		}
		if readErr != nil {
			if errors.Is(readErr, io.EOF) {
				return 1006, "connection closed", nil
			}
			return 1006, readErr.Error(), readErr
		}
	}
}

func (c *Client) dispatchWsFrame(ctx context.Context, conn net.Conn, f Frame) (int, string, bool) {
	switch f.Type {
	case "ping":
		_ = c.writeRawFrame(conn, func() ([]byte, error) {
			return EncodePongFrame(f.Data, true)
		})
	case "pong":
	case "close":
		_ = c.writeRawFrame(conn, func() ([]byte, error) {
			return EncodeCloseFrame(f.Code, f.Reason, true)
		})
		return f.Code, f.Reason, true
	case "binary":
		c.handleBinaryMessage(f.Data)
	case "text":
		return c.handleTextMessage(ctx, conn, f.Text)
	}
	return 0, "", false
}

func (c *Client) handleTextMessage(ctx context.Context, conn net.Conn, raw string) (int, string, bool) {
	var env protocol.WsEnvelope
	if err := json.Unmarshal([]byte(raw), &env); err != nil {
		return 0, "", false
	}
	switch env.Type {
	case "auth_challenge":
		c.mu.Lock()
		secret := c.sessionSecret
		if secret == "" {
			secret = c.pairingSecret
		}
		c.mu.Unlock()
		if secret == "" {
			_ = c.writeRawFrame(conn, func() ([]byte, error) {
				return EncodeCloseFrame(4001, "No credentials", true)
			})
			return 4001, "Missing pairing code or session token", true
		}
		sig := auth.SignChallenge(secret, env.Nonce, c.deviceID, env.ServerTs)
		reply := protocol.AuthResponseMsg{
			Type:         "auth_response",
			DeviceID:     c.deviceID,
			DeviceName:   c.deviceName,
			Platform:     c.platformName,
			OsVersion:    c.osVersion,
			Arch:         runtime.GOARCH,
			AppVersion:   protocol.AppVersion,
			Capabilities: c.capabilities,
			Hmac:         sig,
		}
		b, _ := json.Marshal(reply)
		_ = c.sendText(string(b))

	case "auth_ok":
		if env.SessionToken != "" {
			c.mu.Lock()
			c.sessionToken = env.SessionToken
			c.sessionSecret = auth.DeriveSessionSecret(env.SessionToken)
			c.pairingSecret = ""
			c.reconnectTry = 0
			host := c.hostLabel
			c.mu.Unlock()
			c.setStatus(StateConnected, host, "")
		}

	case "auth_error":
		c.mu.Lock()
		c.shouldRun = false
		c.mu.Unlock()
		msg := env.Message
		if msg == "" {
			msg = "Authentication failed (" + env.Code + ")"
		}
		return 4001, msg, true

	case "ping":
		_ = c.sendText(`{"type":"pong"}`)

	case "cmd_request":
		if env.ID == "" || env.Command == "" {
			return 0, "", false
		}
		uploaded, err := c.takeUploadedBytes(env.ID)
		if err != nil {
			_ = c.SendCommandResponse(env.ID, false, nil, &protocol.CmdErrorDto{
				Code:    protocol.ErrInvalidPayload,
				Message: err.Error(),
			})
			return 0, "", false
		}
		params := env.Params
		if len(params) == 0 {
			params = json.RawMessage(`{}`)
		}
		go c.handler(ctx, env.ID, env.Command, params, uploaded)
	}
	return 0, "", false
}

func (c *Client) handleBinaryMessage(raw []byte) {
	meta, payload, err := protocol.DecodeBinaryFrame(raw)
	if err != nil {
		return
	}
	if meta.ChunkIndex < 0 || meta.TotalChunks < 1 || meta.TotalChunks > maxIncomingBinaryChunks || meta.ChunkIndex >= meta.TotalChunks {
		return
	}
	c.inMu.Lock()
	defer c.inMu.Unlock()
	if len(c.inChunks) >= 64 && c.inChunks[meta.ID] == nil {
		return
	}
	if prevTotal, exists := c.inTotals[meta.ID]; exists && prevTotal != meta.TotalChunks {
		delete(c.inChunks, meta.ID)
		delete(c.inTotals, meta.ID)
		delete(c.inExpected, meta.ID)
		return
	}
	c.inTotals[meta.ID] = meta.TotalChunks
	if meta.Sha256 != "" {
		c.inExpected[meta.ID] = meta.Sha256
	}
	m := c.inChunks[meta.ID]
	if m == nil {
		m = make(map[int][]byte)
		c.inChunks[meta.ID] = m
	}
	m[meta.ChunkIndex] = payload
}

func (c *Client) takeUploadedBytes(id string) ([]byte, error) {
	c.inMu.Lock()
	chunks, ok := c.inChunks[id]
	if !ok {
		c.inMu.Unlock()
		return nil, nil
	}
	delete(c.inChunks, id)
	total := c.inTotals[id]
	delete(c.inTotals, id)
	expectedSha := c.inExpected[id]
	delete(c.inExpected, id)
	c.inMu.Unlock()

	if total <= 0 || len(chunks) < total {
		return nil, errors.New("incomplete uploaded binary payload")
	}
	totalSize := 0
	for i := 0; i < total; i++ {
		part, exists := chunks[i]
		if !exists {
			return nil, errors.New("missing binary upload chunk")
		}
		totalSize += len(part)
	}
	out := make([]byte, 0, totalSize)
	for i := 0; i < total; i++ {
		out = append(out, chunks[i]...)
	}
	if expectedSha != "" && !strings.EqualFold(auth.Sha256Hex(out), expectedSha) {
		return nil, errors.New("uploaded payload SHA-256 checksum mismatch")
	}
	return out, nil
}

func (c *Client) clearIncoming() {
	c.inMu.Lock()
	c.inChunks = make(map[string]map[int][]byte)
	c.inTotals = make(map[string]int)
	c.inExpected = make(map[string]string)
	c.inMu.Unlock()
}

func dialWebSocket(endpointURL string) (net.Conn, *bufio.Reader, []byte, error) {
	u, err := url.Parse(endpointURL)
	if err != nil {
		return nil, nil, nil, err
	}
	if u.Hostname() == "" {
		return nil, nil, nil, errors.New("websocket URL missing hostname")
	}
	host := u.Host
	if u.Port() == "" {
		if u.Scheme == "wss" {
			host = net.JoinHostPort(u.Hostname(), "443")
		} else {
			host = net.JoinHostPort(u.Hostname(), "80")
		}
	}

	dialer := &net.Dialer{Timeout: 10 * time.Second}
	var conn net.Conn
	if u.Scheme == "wss" {
		conn, err = tls.DialWithDialer(dialer, "tcp", host, &tls.Config{
			ServerName: u.Hostname(),
			MinVersion: tls.VersionTLS12,
		})
	} else {
		conn, err = dialer.Dial("tcp", host)
	}
	if err != nil {
		return nil, nil, nil, err
	}

	var keyBytes [16]byte
	if _, err := rand.Read(keyBytes[:]); err != nil {
		_ = conn.Close()
		return nil, nil, nil, err
	}
	wsKey := base64.StdEncoding.EncodeToString(keyBytes[:])
	reqURI := u.RequestURI()

	var reqBuf strings.Builder
	reqBuf.WriteString(fmt.Sprintf("GET %s HTTP/1.1\r\n", reqURI))
	reqBuf.WriteString(fmt.Sprintf("Host: %s\r\n", u.Host))
	reqBuf.WriteString("Upgrade: websocket\r\n")
	reqBuf.WriteString("Connection: Upgrade\r\n")
	reqBuf.WriteString("Sec-WebSocket-Version: 13\r\n")
	reqBuf.WriteString(fmt.Sprintf("Sec-WebSocket-Key: %s\r\n", wsKey))
	reqBuf.WriteString(fmt.Sprintf("User-Agent: OmniPilot-Agent/%s\r\n\r\n", protocol.AppVersion))

	_ = conn.SetDeadline(time.Now().Add(10 * time.Second))
	if _, err := io.WriteString(conn, reqBuf.String()); err != nil {
		_ = conn.Close()
		return nil, nil, nil, err
	}

	br := bufio.NewReaderSize(conn, 64*1024)
	resp, err := http.ReadResponse(br, &http.Request{Method: http.MethodGet})
	_ = conn.SetDeadline(time.Time{})
	if err != nil {
		_ = conn.Close()
		return nil, nil, nil, err
	}
	if resp.StatusCode != http.StatusSwitchingProtocols {
		_ = conn.Close()
		return nil, nil, nil, fmt.Errorf("websocket upgrade rejected: HTTP %d", resp.StatusCode)
	}

	h := sha1.Sum([]byte(wsKey + wsMagicGUID))
	expectedAccept := base64.StdEncoding.EncodeToString(h[:])
	if !strings.EqualFold(resp.Header.Get("Sec-WebSocket-Accept"), expectedAccept) {
		_ = conn.Close()
		return nil, nil, nil, errors.New("invalid Sec-WebSocket-Accept header from server")
	}

	var leftover []byte
	if n := br.Buffered(); n > 0 {
		leftover = make([]byte, n)
		_, _ = io.ReadFull(br, leftover)
	}
	return conn, br, leftover, nil
}
