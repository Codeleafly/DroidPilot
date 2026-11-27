import assert from 'node:assert/strict';
import test from 'node:test';
import {
  ERROR_CODES,
  ProtocolError,
  decodeBinaryFrame,
  encodeBinaryFrame,
  validateCommandParams,
  validateIpcRequest,
  validateWsMessage,
} from '../src/protocol/schema.js';

test('encodes and decodes binary protocol frame header + payload', () => {
  const rawBytes = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  const meta = {
    id: 'req-123',
    kind: 'screenshot',
    mime: 'image/png',
    sha256: 'a'.repeat(64),
  };

  const frame = encodeBinaryFrame(meta, rawBytes);
  const declaredLen = frame.readUInt32BE(0);
  assert.ok(declaredLen > 10);

  const decoded = decodeBinaryFrame(frame);
  assert.equal(decoded.metadata.id, 'req-123');
  assert.equal(decoded.metadata.kind, 'screenshot');
  assert.equal(decoded.metadata.chunkIndex, 0);
  assert.equal(decoded.metadata.totalChunks, 1);
  assert.equal(Buffer.compare(decoded.payload, rawBytes), 0);
});

test('decodeBinaryFrame rejects truncated or malformed metadata frames', () => {
  assert.throws(() => decodeBinaryFrame(Buffer.from([0, 0])), ProtocolError);

  const badLen = Buffer.alloc(8);
  badLen.writeUInt32BE(999, 0);
  assert.throws(() => decodeBinaryFrame(badLen), (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD);

  const badJson = Buffer.alloc(8);
  badJson.writeUInt32BE(4, 0);
  badJson.write('{no}', 4, 'utf8');
  assert.throws(() => decodeBinaryFrame(badJson), (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD);
});

test('validateCommandParams validates valid commands and rejects invalid parameters', () => {
  assert.doesNotThrow(() => validateCommandParams('tap', { x: 100, y: 200 }));
  assert.doesNotThrow(() => validateCommandParams('pinch', { x: 540, y: 1200, scale: 1.5, spread: 250, durationMs: 350 }));
  assert.doesNotThrow(() => validateCommandParams('gesture', { strokes: [{ points: [[10, 20], [30, 40]], startMs: 0, durationMs: 250 }] }));
  assert.doesNotThrow(() => validateCommandParams('key', { key: 'home' }));
  assert.doesNotThrow(() => validateCommandParams('clipboard', { action: 'set', text: 'hello' }));

  assert.throws(() => validateCommandParams('bogus', {}), (err) => err.code === ERROR_CODES.ERR_UNKNOWN_COMMAND);
  assert.throws(() => validateCommandParams('tap', { x: -5, y: 10 }), (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD);
  assert.throws(() => validateCommandParams('key', { key: 'ALT_F4' }), (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD);
  assert.throws(() => validateCommandParams('audio', { durationSec: 99 }), (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD);
  assert.throws(() => validateCommandParams('clipboard', { action: 'set' }), (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD);
  assert.throws(() => validateCommandParams('gesture', { strokes: [{ points: [[-1, 10]] }] }), (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD);
  assert.throws(
    () => validateCommandParams('gesture', { strokes: [{ points: [[10, 10]], startMs: 40_000, durationMs: 30_000 }] }),
    (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD,
  );
  assert.throws(() => validateCommandParams('launch', { component: 'no.slash' }), (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD);
  assert.throws(() => validateCommandParams('open_url', { url: 'example.com' }), (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD);
  assert.throws(() => validateCommandParams('files.read', { path: 'bad\0file.txt' }), (err) => err.code === ERROR_CODES.ERR_INVALID_PAYLOAD);
});

test('validateWsMessage and validateIpcRequest validate shapes cleanly', () => {
  assert.doesNotThrow(() => validateWsMessage({ type: 'cmd_response', id: '1', ok: true, data: {} }));
  assert.throws(() => validateWsMessage({ type: 'unknown' }), ProtocolError);
  assert.doesNotThrow(() => validateIpcRequest({ token: 'tok', action: 'daemon.status' }));
  assert.throws(() => validateIpcRequest({ token: '', action: 'daemon.status' }), ProtocolError);
});
