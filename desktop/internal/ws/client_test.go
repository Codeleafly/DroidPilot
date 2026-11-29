package ws

import (
	"bufio"
	"context"
	"crypto/sha1"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"sync"
	"testing"
	"time"

	"github.com/Codeleafly/OmniPilot/desktop/internal/auth"
	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

func TestClientHandshakeCommandAndChunkConsistency(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()

	const pairingCode = "123456"
	const sessionToken = "sess-tok-abc"
	cmdRespCh := make(chan protocol.CmdResponseMsg, 1)
	serverErrCh := make(chan error, 1)

	go func() {
		conn, err := ln.Accept()
		if err != nil {
			serverErrCh <- err
			return
		}
		defer conn.Close()

		br := bufio.NewReader(conn)
		req, err := http.ReadRequest(br)
		if err != nil {
			serverErrCh <- err
			return
		}
		wsKey := req.Header.Get("Sec-WebSocket-Key")
		sum := sha1.Sum([]byte(wsKey + wsMagicGUID))
		accept := base64.StdEncoding.EncodeToString(sum[:])

		_, _ = io.WriteString(conn, "HTTP/1.1 101 Switching Protocols\r\n"+
			"Upgrade: websocket\r\n"+
			"Connection: Upgrade\r\n"+
			"Sec-WebSocket-Accept: "+accept+"\r\n\r\n")

		sendServerText := func(v any) error {
			b, _ := json.Marshal(v)
			f, err := EncodeTextFrame(string(b), false)
			if err != nil {
				return err
			}
			_, err = conn.Write(f)
			return err
		}

		if err := sendServerText(map[string]any{
			"type":     "auth_challenge",
			"nonce":    "nonce-xyz",
			"serverTs": 1700000000000,
		}); err != nil {
			serverErrCh <- err
			return
		}

		parser := NewFrameParser(true, DefaultMaxPayload)
		buf := make([]byte, 16*1024)
		authed := false
		for {
			n, rerr := br.Read(buf)
			if n > 0 {
				frames, perr := parser.Push(buf[:n])
				if perr != nil {
					serverErrCh <- perr
					return
				}
				for _, f := range frames {
					if f.Type == "close" {
						return
					}
					if f.Type != "text" {
						continue
					}
					var env protocol.WsEnvelope
					if err := json.Unmarshal([]byte(f.Text), &env); err != nil {
						serverErrCh <- err
						return
					}
					if !authed && env.Type == "auth_response" {
						var authMsg protocol.AuthResponseMsg
						if err := json.Unmarshal([]byte(f.Text), &authMsg); err != nil {
							serverErrCh <- err
							return
						}
						expected := auth.SignChallenge(pairingCode, "nonce-xyz", "dev-1", 1700000000000)
						if authMsg.Hmac != expected {
							serverErrCh <- fmt.Errorf("bad hmac: got %s want %s", authMsg.Hmac, expected)
							return
						}
						authed = true
						if err := sendServerText(map[string]any{
							"type":         "auth_ok",
							"sessionToken": sessionToken,
						}); err != nil {
							serverErrCh <- err
							return
						}
						if err := sendServerText(map[string]any{
							"type":    "cmd_request",
							"id":      "req-1",
							"command": "device_info",
							"params":  map[string]any{},
						}); err != nil {
							serverErrCh <- err
							return
						}
					} else if env.Type == "cmd_response" {
						var resp protocol.CmdResponseMsg
						if err := json.Unmarshal([]byte(f.Text), &resp); err != nil {
							serverErrCh <- err
							return
						}
						cmdRespCh <- resp
						return
					}
				}
			}
			if rerr != nil {
				return
			}
		}
	}()

	var mu sync.Mutex
	var states []ConnectionState
	var client *Client
	client = NewClient(
		"dev-1",
		"TestBox",
		"linux",
		"6.0",
		[]string{"click"},
		func(ctx context.Context, id, command string, params json.RawMessage, uploaded []byte) {
			_ = client.SendCommandResponse(id, true, map[string]any{"command": command}, nil)
		},
		func(su StatusUpdate) {
			mu.Lock()
			states = append(states, su.State)
			mu.Unlock()
		},
	)

	// Verify inconsistent TotalChunks fails cleanly rather than mixing chunks.
	f1, err := protocol.EncodeBinaryFrame(protocol.BinaryFrameMetadata{
		ID: "up-1", Kind: "file", ChunkIndex: 0, TotalChunks: 2,
	}, []byte("ab"))
	if err != nil {
		t.Fatal(err)
	}
	f2, err := protocol.EncodeBinaryFrame(protocol.BinaryFrameMetadata{
		ID: "up-1", Kind: "file", ChunkIndex: 1, TotalChunks: 3,
	}, []byte("cd"))
	if err != nil {
		t.Fatal(err)
	}
	client.handleBinaryMessage(f1)
	client.handleBinaryMessage(f2)
	if _, err := client.takeUploadedBytes("up-1"); err != nil {
		// Corrupted transfer should have been purged so it is not returned as complete.
	}
	client.inMu.Lock()
	remaining := len(client.inChunks["up-1"])
	client.inMu.Unlock()
	if remaining != 0 {
		t.Fatalf("expected conflicting TotalChunks transfer to be discarded, got %d chunks", remaining)
	}

	wsURL := fmt.Sprintf("ws://%s/?code=%s", ln.Addr().String(), pairingCode)
	if err := client.Connect(wsURL, true); err != nil {
		t.Fatalf("Connect failed: %v", err)
	}
	defer client.Disconnect(true)

	select {
	case err := <-serverErrCh:
		t.Fatalf("server error: %v", err)
	case resp := <-cmdRespCh:
		if !resp.OK || resp.ID != "req-1" {
			t.Fatalf("unexpected cmd_response: %+v", resp)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("timed out waiting for cmd_response")
	}

	client.Disconnect(true)
	mu.Lock()
	hasConnected := false
	for _, st := range states {
		if st == StateConnected {
			hasConnected = true
		}
	}
	mu.Unlock()
	if !hasConnected {
		t.Fatalf("expected StateConnected in state trace %v", states)
	}
}
