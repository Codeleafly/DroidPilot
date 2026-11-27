import assert from 'node:assert/strict';
import test from 'node:test';
import {
  FrameParser,
  OPCODES,
  WsFrameError,
  encodeBinaryFrame,
  encodeCloseFrame,
  encodeFrame,
  encodePingFrame,
  encodePongFrame,
  encodeTextFrame,
} from '../src/ws/frames.js';

test('encodes and parses 7-bit masked text frame', () => {
  const frame = encodeTextFrame('hello droidpilot', { masked: true });
  const parser = new FrameParser({ requireMasked: true });
  const messages = parser.push(frame);
  assert.equal(messages.length, 1);
  assert.deepEqual(messages[0], { type: 'text', data: 'hello droidpilot' });
});

test('encodes and parses 16-bit (126..65535) binary frame', () => {
  const payload = Buffer.alloc(1024, 0xab);
  const frame = encodeBinaryFrame(payload, { masked: true });
  const parser = new FrameParser({ requireMasked: true });
  const messages = parser.push(frame);
  assert.equal(messages.length, 1);
  assert.equal(messages[0].type, 'binary');
  assert.equal(Buffer.compare(messages[0].data, payload), 0);
});

test('encodes and parses 64-bit (>65535) binary frame across split TCP chunks', () => {
  const payload = Buffer.alloc(70_000);
  for (let i = 0; i < payload.length; i++) payload[i] = i & 0xff;

  const frame = encodeBinaryFrame(payload, { masked: true });
  const parser = new FrameParser({ requireMasked: true });

  const out = [];
  // Feed in tiny uneven chunks to exercise partial header & payload buffering
  for (let offset = 0; offset < frame.length; offset += 137) {
    out.push(...parser.push(frame.subarray(offset, offset + 137)));
  }

  assert.equal(out.length, 1);
  assert.equal(out[0].type, 'binary');
  assert.equal(Buffer.compare(out[0].data, payload), 0);
});

test('reassembles fragmented frames with interleaved ping/pong control frames', () => {
  const part1 = encodeFrame({ opcode: OPCODES.TEXT, payload: 'hello ', fin: false, masked: true });
  const ping = encodePingFrame(Buffer.from('hb'), { masked: true });
  const part2 = encodeFrame({ opcode: OPCODES.CONTINUATION, payload: 'world', fin: true, masked: true });
  const pong = encodePongFrame(Buffer.from('ok'), { masked: true });

  const parser = new FrameParser({ requireMasked: true });
  const messages = parser.push(Buffer.concat([part1, ping, part2, pong]));

  assert.equal(messages.length, 3);
  assert.deepEqual(messages[0], { type: 'ping', data: Buffer.from('hb') });
  assert.deepEqual(messages[1], { type: 'text', data: 'hello world' });
  assert.deepEqual(messages[2], { type: 'pong', data: Buffer.from('ok') });
});

test('parses close frame with code and UTF-8 reason', () => {
  const frame = encodeCloseFrame(4001, 'auth failed', { masked: true });
  const parser = new FrameParser({ requireMasked: true });
  const messages = parser.push(frame);
  assert.deepEqual(messages, [{ type: 'close', code: 4001, reason: 'auth failed' }]);
});

test('rejects unmasked client frames when requireMasked is true', () => {
  const unmasked = encodeTextFrame('oops', { masked: false });
  const parser = new FrameParser({ requireMasked: true });
  assert.throws(() => parser.push(unmasked), (err) => err instanceof WsFrameError && err.closeCode === 1002);
});

test('rejects frames with non-zero RSV bits and oversized payloads', () => {
  const parser = new FrameParser({ requireMasked: false, maxPayloadBytes: 100 });
  const badRsv = Buffer.from([0xc1, 0x02, 0x68, 0x69]);
  assert.throws(() => parser.push(badRsv), (err) => err instanceof WsFrameError && err.closeCode === 1002);

  const parser2 = new FrameParser({ requireMasked: false, maxPayloadBytes: 50 });
  const big = encodeBinaryFrame(Buffer.alloc(60), { masked: false });
  assert.throws(() => parser2.push(big), (err) => err instanceof WsFrameError && err.closeCode === 1009);
});

test('handles multi-byte UTF-8 split across fragmented frames and rejects invalid UTF-8 with 1007', () => {
  const emojiBytes = Buffer.from('hi 🚀!', 'utf8');
  // Split right inside the 4-byte 🚀 UTF-8 sequence
  const part1 = encodeFrame({ opcode: OPCODES.TEXT, payload: emojiBytes.subarray(0, 5), fin: false, masked: true });
  const part2 = encodeFrame({ opcode: OPCODES.CONTINUATION, payload: emojiBytes.subarray(5), fin: true, masked: true });

  const parser = new FrameParser({ requireMasked: true });
  assert.deepEqual(parser.push(Buffer.concat([part1, part2])), [{ type: 'text', data: 'hi 🚀!' }]);

  const badUtf8 = encodeFrame({ opcode: OPCODES.TEXT, payload: Buffer.from([0xff, 0xfe]), fin: true, masked: true });
  assert.throws(() => parser.push(badUtf8), (err) => err instanceof WsFrameError && err.closeCode === 1007);

  const badCloseUtf8 = encodeFrame({
    opcode: OPCODES.CLOSE,
    payload: Buffer.concat([Buffer.from([0x03, 0xe8]), Buffer.from([0xc3, 0x28])]),
    fin: true,
    masked: true,
  });
  assert.throws(() => parser.push(badCloseUtf8), (err) => err instanceof WsFrameError && err.closeCode === 1007);
});

test('validates close codes and truncates long close reasons cleanly', () => {
  const parser = new FrameParser({ requireMasked: false });
  const badCodeFrame = encodeFrame({
    opcode: OPCODES.CLOSE,
    payload: Buffer.from([0x03, 0xed]), // 1005 forbidden on wire
    fin: true,
    masked: false,
  });
  assert.throws(() => parser.push(badCodeFrame), (err) => err instanceof WsFrameError && err.closeCode === 1002);

  const longReason = '🚀'.repeat(40); // 160 bytes UTF-8
  const encoded = encodeCloseFrame(1005, longReason, { masked: false });
  const parsed = parser.push(encoded);
  assert.equal(parsed.length, 1);
  assert.equal(parsed[0].code, 1000);
  assert.ok(Buffer.byteLength(parsed[0].reason, 'utf8') <= 123);
});
