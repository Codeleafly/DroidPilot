export const ERROR_CODES = Object.freeze({
  ERR_AUTH_FAILED: 'ERR_AUTH_FAILED',
  ERR_DEVICE_OFFLINE: 'ERR_DEVICE_OFFLINE',
  ERR_DEVICE_BUSY: 'ERR_DEVICE_BUSY',
  ERR_PAUSED_BY_USER: 'ERR_PAUSED_BY_USER',
  ERR_USER_DENIED: 'ERR_USER_DENIED',
  ERR_ACCESSIBILITY_DISABLED: 'ERR_ACCESSIBILITY_DISABLED',
  ERR_MEDIA_PROJECTION_REQUIRED: 'ERR_MEDIA_PROJECTION_REQUIRED',
  ERR_AUDIO_BLOCKED_BY_APP: 'ERR_AUDIO_BLOCKED_BY_APP',
  ERR_STORAGE_PERMISSION: 'ERR_STORAGE_PERMISSION',
  ERR_INVALID_PAYLOAD: 'ERR_INVALID_PAYLOAD',
  ERR_UNKNOWN_COMMAND: 'ERR_UNKNOWN_COMMAND',
  ERR_TIMEOUT: 'ERR_TIMEOUT',
  ERR_DAEMON_NOT_RUNNING: 'ERR_DAEMON_NOT_RUNNING',
  ERR_INTERNAL: 'ERR_INTERNAL',
});

export const WS_MESSAGE_TYPES = Object.freeze({
  AUTH_CHALLENGE: 'auth_challenge',
  AUTH_RESPONSE: 'auth_response',
  AUTH_OK: 'auth_ok',
  AUTH_ERROR: 'auth_error',
  CMD_REQUEST: 'cmd_request',
  CMD_RESPONSE: 'cmd_response',
  DEVICE_STATUS: 'device_status',
  PING: 'ping',
  PONG: 'pong',
});

export const DEVICE_COMMANDS = new Set([
  'screenshot',
  'ui_tree',
  'tap',
  'long_press',
  'swipe',
  'pinch',
  'gesture',
  'type',
  'key',
  'launch',
  'open_url',
  'audio',
  'files.ls',
  'files.read',
  'files.write',
  'files.mkdir',
  'clipboard',
  'device_info',
]);

export const ALLOWED_KEYS = new Set([
  'HOME',
  'BACK',
  'RECENTS',
  'NOTIFICATIONS',
  'QUICK_SETTINGS',
  'POWER_DIALOG',
  'ENTER',
]);

export const SCREENSHOT_METHODS = new Set(['auto', 'accessibility', 'projection']);
export const AUDIO_SOURCES = new Set(['internal', 'mic']);
export const MAX_BINARY_META_BYTES = 1024 * 1024;

export class ProtocolError extends Error {
  constructor(code, message, details = undefined) {
    super(message);
    this.name = 'ProtocolError';
    this.code = code;
    this.details = details;
  }
}

export function isPlainObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

/**
 * Encodes a binary protocol frame:
 * [4-byte uint32 BE metadataLength][UTF-8 JSON metadata][raw payload bytes]
 */
export function encodeBinaryFrame(metadata, payload = Buffer.alloc(0)) {
  if (!isPlainObject(metadata)) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Binary metadata must be a plain object.');
  }
  if (typeof metadata.id !== 'string' || metadata.id.length === 0) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Binary metadata requires non-empty "id".');
  }
  if (typeof metadata.kind !== 'string' || metadata.kind.length === 0) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Binary metadata requires non-empty "kind".');
  }

  const normalizedMeta = {
    chunkIndex: 0,
    totalChunks: 1,
    mime: 'application/octet-stream',
    ...metadata,
  };
  const metaBuf = Buffer.from(JSON.stringify(normalizedMeta), 'utf8');
  if (metaBuf.length > MAX_BINARY_META_BYTES) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Binary metadata exceeds maximum size.');
  }

  const bodyBuf = Buffer.isBuffer(payload) ? payload : Buffer.from(payload);
  const frame = Buffer.allocUnsafe(4 + metaBuf.length + bodyBuf.length);
  frame.writeUInt32BE(metaBuf.length, 0);
  metaBuf.copy(frame, 4);
  bodyBuf.copy(frame, 4 + metaBuf.length);
  return frame;
}

/**
 * Decodes a binary protocol frame into { metadata, payload }.
 */
export function decodeBinaryFrame(buffer) {
  if (!Buffer.isBuffer(buffer) || buffer.length < 4) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Binary frame shorter than 4-byte header.');
  }
  const metaLen = buffer.readUInt32BE(0);
  if (metaLen === 0 || metaLen > MAX_BINARY_META_BYTES || 4 + metaLen > buffer.length) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Invalid binary metadata length: ${metaLen}.`);
  }

  let metadata;
  try {
    metadata = JSON.parse(buffer.subarray(4, 4 + metaLen).toString('utf8'));
  } catch (err) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Malformed binary metadata JSON: ${err.message}`);
  }

  if (!isPlainObject(metadata) || typeof metadata.id !== 'string' || !metadata.id) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Binary frame metadata missing valid "id".');
  }

  const payload = buffer.subarray(4 + metaLen);
  return { metadata, payload };
}

function assertInt(val, name, min = -1_000_000, max = 1_000_000) {
  if (!Number.isInteger(val) || val < min || val > max) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Parameter "${name}" must be an integer in [${min}, ${max}].`);
  }
}

function assertNumber(val, name, min = 0, max = 1_000_000) {
  if (typeof val !== 'number' || !Number.isFinite(val) || val < min || val > max) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Parameter "${name}" must be a finite number in [${min}, ${max}].`);
  }
}

/**
 * Validates command name and parameters before sending over WebSocket or IPC.
 */
export function validateCommandParams(command, params = {}) {
  if (typeof command !== 'string' || !DEVICE_COMMANDS.has(command)) {
    throw new ProtocolError(ERROR_CODES.ERR_UNKNOWN_COMMAND, `Unknown device command: ${String(command)}`);
  }
  if (!isPlainObject(params)) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Command params must be an object.');
  }

  switch (command) {
    case 'screenshot': {
      const method = params.method ?? 'auto';
      if (!SCREENSHOT_METHODS.has(method)) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Invalid screenshot method: ${method}`);
      }
      if (params.includeUi !== undefined && typeof params.includeUi !== 'boolean') {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '"includeUi" must be boolean.');
      }
      break;
    }
    case 'ui_tree': {
      if (params.includeAll !== undefined && typeof params.includeAll !== 'boolean') {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '"includeAll" must be boolean.');
      }
      break;
    }
    case 'tap':
    case 'long_press': {
      assertInt(params.x, 'x', 0, 100_000);
      assertInt(params.y, 'y', 0, 100_000);
      if (params.durationMs !== undefined) assertInt(params.durationMs, 'durationMs', 1, 60_000);
      break;
    }
    case 'swipe': {
      assertInt(params.x1, 'x1', 0, 100_000);
      assertInt(params.y1, 'y1', 0, 100_000);
      assertInt(params.x2, 'x2', 0, 100_000);
      assertInt(params.y2, 'y2', 0, 100_000);
      if (params.durationMs !== undefined) assertInt(params.durationMs, 'durationMs', 1, 60_000);
      break;
    }
    case 'pinch': {
      assertInt(params.x, 'x', 0, 100_000);
      assertInt(params.y, 'y', 0, 100_000);
      assertNumber(params.scale, 'scale', 0.05, 20);
      if (params.spread !== undefined) assertInt(params.spread, 'spread', 10, 10_000);
      if (params.durationMs !== undefined) assertInt(params.durationMs, 'durationMs', 10, 60_000);
      break;
    }
    case 'gesture': {
      if (!Array.isArray(params.strokes) || params.strokes.length === 0 || params.strokes.length > 10) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '"strokes" must be an array of 1..10 strokes.');
      }
      for (const [idx, stroke] of params.strokes.entries()) {
        if (!isPlainObject(stroke) || !Array.isArray(stroke.points) || stroke.points.length === 0) {
          throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Stroke[${idx}] requires non-empty "points" array.`);
        }
        for (const pt of stroke.points) {
          if (
            !Array.isArray(pt) ||
            pt.length !== 2 ||
            !Number.isFinite(pt[0]) ||
            !Number.isFinite(pt[1]) ||
            pt[0] < 0 ||
            pt[0] > 100_000 ||
            pt[1] < 0 ||
            pt[1] > 100_000
          ) {
            throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Stroke[${idx}] contains invalid [x, y] point.`);
          }
        }
        const startMs = stroke.startMs ?? 0;
        const durationMs = stroke.durationMs ?? 300;
        if (stroke.startMs !== undefined) assertInt(stroke.startMs, `strokes[${idx}].startMs`, 0, 59_999);
        if (stroke.durationMs !== undefined) assertInt(stroke.durationMs, `strokes[${idx}].durationMs`, 1, 60_000);
        if (startMs + durationMs > 60_000) {
          throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Stroke[${idx}] startMs + durationMs exceeds 60000ms.`);
        }
      }
      break;
    }
    case 'type': {
      if (typeof params.text !== 'string') {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '"text" must be a string.');
      }
      break;
    }
    case 'key': {
      if (typeof params.key !== 'string' || !ALLOWED_KEYS.has(params.key.toUpperCase())) {
        throw new ProtocolError(
          ERROR_CODES.ERR_INVALID_PAYLOAD,
          `Invalid key "${params.key}". Allowed: ${Array.from(ALLOWED_KEYS).join(', ')}`,
        );
      }
      break;
    }
    case 'launch': {
      const hasPkg = typeof params.packageName === 'string' && params.packageName.trim().length > 0;
      const hasComp = typeof params.component === 'string' && params.component.trim().length > 0;
      if (!hasPkg && !hasComp) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'launch requires non-empty "packageName" or "component".');
      }
      if (params.packageName != null && typeof params.packageName !== 'string') {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '"packageName" must be a string.');
      }
      if (params.component != null && (typeof params.component !== 'string' || !params.component.includes('/'))) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '"component" must be in "<package>/<activity>" format.');
      }
      break;
    }
    case 'open_url': {
      if (typeof params.url !== 'string' || params.url.trim().length === 0) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'open_url requires non-empty "url".');
      }
      try {
        const parsed = new URL(params.url.trim());
        if (!parsed.protocol) {
          throw new Error('missing scheme');
        }
      } catch {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Invalid URL "${params.url}". Include a scheme such as https://`);
      }
      break;
    }
    case 'audio': {
      assertInt(params.durationSec, 'durationSec', 1, 60);
      const source = params.source ?? 'internal';
      if (!AUDIO_SOURCES.has(source)) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Invalid audio source: ${source}`);
      }
      break;
    }
    case 'files.ls':
    case 'files.read':
    case 'files.mkdir': {
      if (typeof params.path !== 'string' || params.path.includes('\0')) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '"path" must be a valid string.');
      }
      if (command !== 'files.ls' && params.path.trim().length === 0) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '"path" must not be empty.');
      }
      break;
    }
    case 'files.write': {
      if (typeof params.path !== 'string' || params.path.includes('\0') || params.path.trim().length === 0) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'files.write requires non-empty valid "path".');
      }
      break;
    }
    case 'clipboard': {
      if (params.action !== 'get' && params.action !== 'set') {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'clipboard action must be "get" or "set".');
      }
      if (params.action === 'set' && typeof params.text !== 'string') {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'clipboard set requires string "text".');
      }
      break;
    }
    case 'device_info':
      break;
  }
}

/**
 * Validates an incoming WebSocket JSON control message.
 */
export function validateWsMessage(msg) {
  if (!isPlainObject(msg) || typeof msg.type !== 'string') {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'WS message must be a JSON object with string "type".');
  }

  switch (msg.type) {
    case WS_MESSAGE_TYPES.AUTH_RESPONSE:
      if (typeof msg.deviceId !== 'string' || !msg.deviceId || typeof msg.hmac !== 'string' || !msg.hmac) {
        throw new ProtocolError(ERROR_CODES.ERR_AUTH_FAILED, 'auth_response requires "deviceId" and "hmac".');
      }
      break;
    case WS_MESSAGE_TYPES.CMD_RESPONSE:
      if (typeof msg.id !== 'string' || !msg.id || typeof msg.ok !== 'boolean') {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'cmd_response requires "id" and boolean "ok".');
      }
      break;
    case WS_MESSAGE_TYPES.DEVICE_STATUS:
    case WS_MESSAGE_TYPES.PING:
    case WS_MESSAGE_TYPES.PONG:
      break;
    default:
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Unsupported WS message type: ${msg.type}`);
  }
  return msg;
}

/**
 * Validates an incoming local IPC request from the CLI client.
 */
export function validateIpcRequest(req) {
  if (!isPlainObject(req)) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'IPC request must be a JSON object.');
  }
  if (typeof req.token !== 'string' || !req.token) {
    throw new ProtocolError(ERROR_CODES.ERR_AUTH_FAILED, 'IPC request missing token.');
  }
  if (typeof req.action !== 'string' || !req.action) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'IPC request missing action.');
  }
  if (req.action !== 'daemon.status' && req.action !== 'daemon.stop') {
    validateCommandParams(req.action, req.params ?? {});
  }
  return req;
}
