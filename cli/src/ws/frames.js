import crypto from 'node:crypto';
import { MAX_WS_PAYLOAD_BYTES } from '../config.js';

export const OPCODES = Object.freeze({
  CONTINUATION: 0x0,
  TEXT: 0x1,
  BINARY: 0x2,
  CLOSE: 0x8,
  PING: 0x9,
  PONG: 0xa,
});

const utf8Decoder = new TextDecoder('utf-8', { fatal: true });

function decodeUtf8Strict(buffer, contextLabel = 'text frame') {
  try {
    return utf8Decoder.decode(buffer);
  } catch {
    throw new WsFrameError(1007, `Invalid UTF-8 in ${contextLabel}.`);
  }
}

function isValidWireCloseCode(code) {
  if (code < 1000 || code >= 5000) return false;
  if (code === 1004 || code === 1005 || code === 1006 || code === 1015) return false;
  return true;
}

function truncateUtf8Bytes(text, maxBytes) {
  let out = '';
  let byteCount = 0;
  for (const ch of String(text ?? '')) {
    const chBytes = Buffer.byteLength(ch, 'utf8');
    if (byteCount + chBytes > maxBytes) break;
    out += ch;
    byteCount += chBytes;
  }
  return Buffer.from(out, 'utf8');
}

function isControlOpcode(opcode) {
  return opcode >= 0x8;
}

function applyMask(buf, maskKey) {
  const out = Buffer.allocUnsafe(buf.length);
  for (let i = 0; i < buf.length; i++) {
    out[i] = buf[i] ^ maskKey[i & 3];
  }
  return out;
}

/**
 * Serializes a single RFC 6455 WebSocket frame.
 */
export function encodeFrame({
  opcode,
  payload = Buffer.alloc(0),
  fin = true,
  masked = false,
  maskKey = null,
}) {
  const body = Buffer.isBuffer(payload)
    ? payload
    : typeof payload === 'string'
      ? Buffer.from(payload, 'utf8')
      : Buffer.from(payload);
  const len = body.length;
  if (isControlOpcode(opcode) && len > 125) {
    throw new RangeError(`WebSocket control frame payload exceeds 125 bytes (${len}).`);
  }
  let headerLen = 2;

  if (len >= 126 && len <= 65_535) {
    headerLen += 2;
  } else if (len > 65_535) {
    headerLen += 8;
  }
  if (masked) {
    headerLen += 4;
  }

  const out = Buffer.allocUnsafe(headerLen + len);
  out[0] = (fin ? 0x80 : 0x00) | (opcode & 0x0f);

  const maskBit = masked ? 0x80 : 0x00;
  let offset = 2;
  if (len < 126) {
    out[1] = maskBit | len;
  } else if (len <= 65_535) {
    out[1] = maskBit | 126;
    out.writeUInt16BE(len, 2);
    offset = 4;
  } else {
    out[1] = maskBit | 127;
    out.writeBigUInt64BE(BigInt(len), 2);
    offset = 10;
  }

  if (masked) {
    const key = maskKey ? Buffer.from(maskKey) : crypto.randomBytes(4);
    if (key.length !== 4) {
      throw new RangeError('WebSocket mask key must be 4 bytes.');
    }
    key.copy(out, offset);
    offset += 4;
    applyMask(body, key).copy(out, offset);
  } else {
    body.copy(out, offset);
  }

  return out;
}

export function encodeTextFrame(text, opts = {}) {
  return encodeFrame({ ...opts, opcode: OPCODES.TEXT, payload: Buffer.from(text, 'utf8') });
}

export function encodeBinaryFrame(buffer, opts = {}) {
  return encodeFrame({ ...opts, opcode: OPCODES.BINARY, payload: buffer });
}

export function encodePingFrame(payload = Buffer.alloc(0), opts = {}) {
  return encodeFrame({ ...opts, opcode: OPCODES.PING, payload });
}

export function encodePongFrame(payload = Buffer.alloc(0), opts = {}) {
  return encodeFrame({ ...opts, opcode: OPCODES.PONG, payload });
}

export function encodeCloseFrame(code = 1000, reason = '', opts = {}) {
  const safeCode = isValidWireCloseCode(code) ? code : 1000;
  const reasonBuf = truncateUtf8Bytes(reason, 123);
  const payload = Buffer.allocUnsafe(2 + reasonBuf.length);
  payload.writeUInt16BE(safeCode, 0);
  reasonBuf.copy(payload, 2);
  return encodeFrame({ ...opts, opcode: OPCODES.CLOSE, payload });
}

export class WsFrameError extends Error {
  constructor(closeCode, message) {
    super(message);
    this.name = 'WsFrameError';
    this.closeCode = closeCode;
  }
}

/**
 * Stateful streaming RFC 6455 parser supporting fragmented data frames,
 * interleaved control frames, 7/16/64-bit payload lengths, and client unmasking.
 */
export class FrameParser {
  constructor({ requireMasked = true, maxPayloadBytes = MAX_WS_PAYLOAD_BYTES } = {}) {
    this.requireMasked = requireMasked;
    this.maxPayloadBytes = maxPayloadBytes;
    this.buffer = Buffer.alloc(0);
    this.fragmentOpcode = null;
    this.fragmentChunks = [];
    this.fragmentBytes = 0;
  }

  push(chunk) {
    if (!chunk || chunk.length === 0) return [];
    this.buffer = this.buffer.length === 0 ? chunk : Buffer.concat([this.buffer, chunk]);

    const messages = [];
    while (true) {
      const parsed = this.#tryParseOne();
      if (!parsed) break;
      const msg = this.#handleFrame(parsed);
      if (msg) messages.push(msg);
    }
    return messages;
  }

  #tryParseOne() {
    if (this.buffer.length < 2) return null;

    const b0 = this.buffer[0];
    const b1 = this.buffer[1];
    const fin = (b0 & 0x80) !== 0;
    const rsv = b0 & 0x70;
    const opcode = b0 & 0x0f;
    const masked = (b1 & 0x80) !== 0;
    let payloadLen = b1 & 0x7f;

    if (rsv !== 0) {
      throw new WsFrameError(1002, 'Non-zero RSV bits are not supported.');
    }
    if (this.requireMasked && !masked) {
      throw new WsFrameError(1002, 'Client frames must be masked.');
    }
    if (isControlOpcode(opcode)) {
      if (!fin) {
        throw new WsFrameError(1002, 'Control frames must not be fragmented.');
      }
      if (payloadLen > 125) {
        throw new WsFrameError(1002, 'Control frame payload exceeds 125 bytes.');
      }
    }

    let offset = 2;
    if (payloadLen === 126) {
      if (this.buffer.length < 4) return null;
      payloadLen = this.buffer.readUInt16BE(2);
      offset = 4;
    } else if (payloadLen === 127) {
      if (this.buffer.length < 10) return null;
      const bigLen = this.buffer.readBigUInt64BE(2);
      if (bigLen > BigInt(this.maxPayloadBytes)) {
        throw new WsFrameError(1009, 'Payload exceeds maximum allowed size.');
      }
      payloadLen = Number(bigLen);
      offset = 10;
    }

    if (payloadLen > this.maxPayloadBytes) {
      throw new WsFrameError(1009, 'Payload exceeds maximum allowed size.');
    }

    const maskLen = masked ? 4 : 0;
    const totalLen = offset + maskLen + payloadLen;
    if (this.buffer.length < totalLen) return null;

    let payload = this.buffer.subarray(offset + maskLen, totalLen);
    if (masked) {
      const maskKey = this.buffer.subarray(offset, offset + 4);
      payload = applyMask(payload, maskKey);
    } else {
      payload = Buffer.from(payload);
    }

    this.buffer = totalLen === this.buffer.length ? Buffer.alloc(0) : Buffer.from(this.buffer.subarray(totalLen));
    return { fin, opcode, payload };
  }

  #resetFragments() {
    this.fragmentOpcode = null;
    this.fragmentChunks = [];
    this.fragmentBytes = 0;
  }

  #handleFrame({ fin, opcode, payload }) {
    switch (opcode) {
      case OPCODES.PING:
        return { type: 'ping', data: payload };
      case OPCODES.PONG:
        return { type: 'pong', data: payload };
      case OPCODES.CLOSE: {
        let code = 1005;
        let reason = '';
        if (payload.length === 1) {
          throw new WsFrameError(1002, 'Close frame cannot have 1-byte payload.');
        }
        if (payload.length >= 2) {
          code = payload.readUInt16BE(0);
          if (!isValidWireCloseCode(code)) {
            throw new WsFrameError(1002, `Invalid WebSocket close code: ${code}`);
          }
          reason = decodeUtf8Strict(payload.subarray(2), 'close frame reason');
        }
        return { type: 'close', code, reason };
      }
      case OPCODES.TEXT:
      case OPCODES.BINARY: {
        if (this.fragmentOpcode !== null) {
          this.#resetFragments();
          throw new WsFrameError(1002, 'Unexpected new data frame before fragmented message completed.');
        }
        if (fin) {
          return this.#finalizeData(opcode, payload);
        }
        this.fragmentOpcode = opcode;
        this.fragmentChunks = [payload];
        this.fragmentBytes = payload.length;
        return null;
      }
      case OPCODES.CONTINUATION: {
        if (this.fragmentOpcode === null) {
          throw new WsFrameError(1002, 'Unexpected continuation frame with no active fragmented message.');
        }
        this.fragmentBytes += payload.length;
        if (this.fragmentBytes > this.maxPayloadBytes) {
          this.#resetFragments();
          throw new WsFrameError(1009, 'Fragmented payload exceeds maximum allowed size.');
        }
        this.fragmentChunks.push(payload);
        if (!fin) return null;

        const fullOpcode = this.fragmentOpcode;
        const fullPayload = Buffer.concat(this.fragmentChunks, this.fragmentBytes);
        this.#resetFragments();
        return this.#finalizeData(fullOpcode, fullPayload);
      }
      default:
        throw new WsFrameError(1002, `Unsupported WebSocket opcode: 0x${opcode.toString(16)}`);
    }
  }

  #finalizeData(opcode, payload) {
    if (opcode === OPCODES.TEXT) {
      return { type: 'text', data: decodeUtf8Strict(payload, 'text frame') };
    }
    return { type: 'binary', data: payload };
  }
}
