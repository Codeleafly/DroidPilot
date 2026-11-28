package protocol

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
)

const MaxBinaryMetaBytes = 1024 * 1024

func EncodeBinaryFrame(meta BinaryFrameMetadata, payload []byte) ([]byte, error) {
	if meta.ID == "" {
		return nil, errors.New("binary metadata missing non-empty id")
	}
	if meta.Kind == "" {
		return nil, errors.New("binary metadata missing non-empty kind")
	}
	if meta.Mime == "" {
		meta.Mime = "application/octet-stream"
	}
	if meta.TotalChunks <= 0 {
		meta.TotalChunks = 1
	}

	metaBytes, err := json.Marshal(meta)
	if err != nil {
		return nil, fmt.Errorf("marshal binary metadata: %w", err)
	}
	if len(metaBytes) == 0 || len(metaBytes) > MaxBinaryMetaBytes {
		return nil, fmt.Errorf("invalid binary metadata length: %d", len(metaBytes))
	}

	out := make([]byte, 4+len(metaBytes)+len(payload))
	binary.BigEndian.PutUint32(out[:4], uint32(len(metaBytes)))
	copy(out[4:4+len(metaBytes)], metaBytes)
	copy(out[4+len(metaBytes):], payload)
	return out, nil
}

func DecodeBinaryFrame(frame []byte) (BinaryFrameMetadata, []byte, error) {
	if len(frame) < 4 {
		return BinaryFrameMetadata{}, nil, errors.New("binary frame shorter than 4-byte header")
	}
	metaLen := int(binary.BigEndian.Uint32(frame[:4]))
	if metaLen <= 0 || metaLen > MaxBinaryMetaBytes || 4+metaLen > len(frame) {
		return BinaryFrameMetadata{}, nil, fmt.Errorf("invalid binary metadata length: %d", metaLen)
	}
	var meta BinaryFrameMetadata
	if err := json.Unmarshal(frame[4:4+metaLen], &meta); err != nil {
		return BinaryFrameMetadata{}, nil, fmt.Errorf("malformed binary metadata JSON: %w", err)
	}
	if meta.ID == "" {
		return BinaryFrameMetadata{}, nil, errors.New("binary metadata missing valid id")
	}
	payload := make([]byte, len(frame)-4-metaLen)
	copy(payload, frame[4+metaLen:])
	return meta, payload, nil
}
