package ws

import (
	"bytes"
	"crypto/rand"
	"encoding/binary"
	"errors"
	"fmt"
	"unicode/utf8"
)

const (
	OpcodeContinuation byte = 0x0
	OpcodeText         byte = 0x1
	OpcodeBinary       byte = 0x2
	OpcodeClose        byte = 0x8
	OpcodePing         byte = 0x9
	OpcodePong         byte = 0xA
)

const DefaultMaxPayload = 64 * 1024 * 1024

type FrameError struct {
	CloseCode int
	Message   string
}

func (e *FrameError) Error() string { return e.Message }

type Frame struct {
	Type   string // "text", "binary", "ping", "pong", "close"
	Data   []byte
	Text   string
	Code   int
	Reason string
}

func isValidWireCloseCode(code int) bool {
	if code < 1000 || code >= 5000 {
		return false
	}
	return code != 1004 && code != 1005 && code != 1006 && code != 1015
}

func EncodeFrame(opcode byte, payload []byte, fin bool, masked bool, maskKey *[4]byte) ([]byte, error) {
	if opcode >= 0x8 && len(payload) > 125 {
		return nil, fmt.Errorf("control frame payload exceeds 125 bytes: %d", len(payload))
	}
	headerLen := 2
	length := len(payload)
	if length >= 126 && length <= 65535 {
		headerLen += 2
	} else if length > 65535 {
		headerLen += 8
	}
	if masked {
		headerLen += 4
	}

	out := make([]byte, headerLen+length)
	b0 := opcode & 0x0F
	if fin {
		b0 |= 0x80
	}
	out[0] = b0

	maskBit := byte(0)
	if masked {
		maskBit = 0x80
	}
	offset := 2
	switch {
	case length < 126:
		out[1] = maskBit | byte(length)
	case length <= 65535:
		out[1] = maskBit | 126
		binary.BigEndian.PutUint16(out[2:4], uint16(length))
		offset = 4
	default:
		out[1] = maskBit | 127
		binary.BigEndian.PutUint64(out[2:10], uint64(length))
		offset = 10
	}

	if masked {
		var key [4]byte
		if maskKey != nil {
			key = *maskKey
		} else {
			if _, err := rand.Read(key[:]); err != nil {
				return nil, err
			}
		}
		copy(out[offset:offset+4], key[:])
		offset += 4
		for i, b := range payload {
			out[offset+i] = b ^ key[i&3]
		}
	} else {
		copy(out[offset:], payload)
	}
	return out, nil
}

func EncodeTextFrame(text string, masked bool) ([]byte, error) {
	return EncodeFrame(OpcodeText, []byte(text), true, masked, nil)
}

func EncodeBinaryFrame(data []byte, masked bool) ([]byte, error) {
	return EncodeFrame(OpcodeBinary, data, true, masked, nil)
}

func EncodePingFrame(data []byte, masked bool) ([]byte, error) {
	return EncodeFrame(OpcodePing, data, true, masked, nil)
}

func EncodePongFrame(data []byte, masked bool) ([]byte, error) {
	return EncodeFrame(OpcodePong, data, true, masked, nil)
}

func EncodeCloseFrame(code int, reason string, masked bool) ([]byte, error) {
	if !isValidWireCloseCode(code) {
		code = 1000
	}
	reasonBytes := []byte(reason)
	if len(reasonBytes) > 123 {
		reasonBytes = reasonBytes[:123]
		for len(reasonBytes) > 0 && !utf8.Valid(reasonBytes) {
			reasonBytes = reasonBytes[:len(reasonBytes)-1]
		}
	}
	payload := make([]byte, 2+len(reasonBytes))
	binary.BigEndian.PutUint16(payload[:2], uint16(code))
	copy(payload[2:], reasonBytes)
	return EncodeFrame(OpcodeClose, payload, true, masked, nil)
}

type FrameParser struct {
	RequireMasked   bool
	MaxPayloadBytes int
	buf             []byte
	fragActive      bool
	fragOpcode      byte
	fragBuf         bytes.Buffer
}

func NewFrameParser(requireMasked bool, maxPayload int) *FrameParser {
	if maxPayload <= 0 {
		maxPayload = DefaultMaxPayload
	}
	return &FrameParser{
		RequireMasked:   requireMasked,
		MaxPayloadBytes: maxPayload,
	}
}

func (p *FrameParser) Push(chunk []byte) ([]Frame, error) {
	if len(chunk) > 0 {
		p.buf = append(p.buf, chunk...)
	}
	var out []Frame
	for {
		fin, opcode, payload, ok, err := p.tryParseOne()
		if err != nil {
			return out, err
		}
		if !ok {
			break
		}
		f, emit, err := p.handleFrame(fin, opcode, payload)
		if err != nil {
			return out, err
		}
		if emit {
			out = append(out, f)
		}
	}
	return out, nil
}

func (p *FrameParser) tryParseOne() (bool, byte, []byte, bool, error) {
	if len(p.buf) < 2 {
		return false, 0, nil, false, nil
	}
	b0, b1 := p.buf[0], p.buf[1]
	fin := (b0 & 0x80) != 0
	rsv := b0 & 0x70
	opcode := b0 & 0x0F
	masked := (b1 & 0x80) != 0
	payloadLen := uint64(b1 & 0x7F)

	if rsv != 0 {
		return false, 0, nil, false, &FrameError{1002, "non-zero RSV bits are not supported"}
	}
	if p.RequireMasked && !masked {
		return false, 0, nil, false, &FrameError{1002, "unmasked frame rejected"}
	}
	if opcode >= 0x8 {
		if !fin {
			return false, 0, nil, false, &FrameError{1002, "control frames must not be fragmented"}
		}
		if payloadLen > 125 {
			return false, 0, nil, false, &FrameError{1002, "control frame payload exceeds 125 bytes"}
		}
	}

	offset := 2
	if payloadLen == 126 {
		if len(p.buf) < 4 {
			return false, 0, nil, false, nil
		}
		payloadLen = uint64(binary.BigEndian.Uint16(p.buf[2:4]))
		offset = 4
	} else if payloadLen == 127 {
		if len(p.buf) < 10 {
			return false, 0, nil, false, nil
		}
		payloadLen = binary.BigEndian.Uint64(p.buf[2:10])
		offset = 10
	}

	if payloadLen > uint64(p.MaxPayloadBytes) {
		return false, 0, nil, false, &FrameError{1009, "payload exceeds max size"}
	}

	maskLen := 0
	if masked {
		maskLen = 4
	}
	needed := uint64(offset+maskLen) + payloadLen
	if uint64(len(p.buf)) < needed {
		return false, 0, nil, false, nil
	}
	totalLen := int(needed)

	payload := make([]byte, int(payloadLen))
	raw := p.buf[offset+maskLen : totalLen]
	if masked {
		maskKey := p.buf[offset : offset+4]
		for i, b := range raw {
			payload[i] = b ^ maskKey[i&3]
		}
	} else {
		copy(payload, raw)
	}

	if totalLen == len(p.buf) {
		if cap(p.buf) > 1024*1024 {
			p.buf = nil
		} else {
			p.buf = p.buf[:0]
		}
	} else {
		rem := len(p.buf) - totalLen
		copy(p.buf, p.buf[totalLen:])
		if cap(p.buf) > 1024*1024 && rem <= 64*1024 {
			shrunk := make([]byte, rem)
			copy(shrunk, p.buf[:rem])
			p.buf = shrunk
		} else {
			p.buf = p.buf[:rem]
		}
	}
	return fin, opcode, payload, true, nil
}

func (p *FrameParser) handleFrame(fin bool, opcode byte, payload []byte) (Frame, bool, error) {
	switch opcode {
	case OpcodePing:
		return Frame{Type: "ping", Data: payload}, true, nil
	case OpcodePong:
		return Frame{Type: "pong", Data: payload}, true, nil
	case OpcodeClose:
		if len(payload) == 1 {
			return Frame{}, false, &FrameError{1002, "close frame cannot have 1-byte payload"}
		}
		code := 1005
		reason := ""
		if len(payload) >= 2 {
			code = int(binary.BigEndian.Uint16(payload[:2]))
			if !isValidWireCloseCode(code) {
				return Frame{}, false, &FrameError{1002, fmt.Sprintf("invalid close code: %d", code)}
			}
			if !utf8.Valid(payload[2:]) {
				return Frame{}, false, &FrameError{1007, "invalid UTF-8 in close reason"}
			}
			reason = string(payload[2:])
		}
		return Frame{Type: "close", Code: code, Reason: reason}, true, nil
	case OpcodeText, OpcodeBinary:
		if p.fragActive {
			p.fragActive = false
			p.fragBuf.Reset()
			return Frame{}, false, &FrameError{1002, "unexpected data frame before fragment completion"}
		}
		if fin {
			return p.finalizeData(opcode, payload)
		}
		p.fragActive = true
		p.fragOpcode = opcode
		p.fragBuf.Reset()
		p.fragBuf.Write(payload)
		return Frame{}, false, nil
	case OpcodeContinuation:
		if !p.fragActive {
			return Frame{}, false, &FrameError{1002, "unexpected continuation frame"}
		}
		if p.fragBuf.Len()+len(payload) > p.MaxPayloadBytes {
			p.fragActive = false
			p.fragBuf.Reset()
			return Frame{}, false, &FrameError{1009, "fragmented payload exceeds max size"}
		}
		p.fragBuf.Write(payload)
		if !fin {
			return Frame{}, false, nil
		}
		full := append([]byte(nil), p.fragBuf.Bytes()...)
		op := p.fragOpcode
		p.fragActive = false
		p.fragBuf.Reset()
		return p.finalizeData(op, full)
	default:
		return Frame{}, false, &FrameError{1002, fmt.Sprintf("unsupported opcode: 0x%x", opcode)}
	}
}

func (p *FrameParser) finalizeData(opcode byte, payload []byte) (Frame, bool, error) {
	if opcode == OpcodeText {
		if !utf8.Valid(payload) {
			return Frame{}, false, &FrameError{1007, errors.New("invalid UTF-8 in text frame").Error()}
		}
		return Frame{Type: "text", Text: string(payload), Data: payload}, true, nil
	}
	return Frame{Type: "binary", Data: payload}, true, nil
}
