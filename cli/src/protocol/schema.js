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
  'multi_tap',
  'joystick',
  'two_finger_swipe',
  'rotate',
  'combo',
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
  'LOCK_SCREEN',
  'TAKE_SCREENSHOT',
  'DPAD_UP',
  'DPAD_DOWN',
  'DPAD_LEFT',
  'DPAD_RIGHT',
  'DPAD_CENTER',
  'TAB',
  'ESCAPE',
]);

export const TYPE_MODES = new Set(['auto', 'paste', 'step']);
export const COMBO_STEP_TYPES = new Set(['tap', 'swipe', 'multi_tap', 'wait', 'key', 'joystick']);
export const SCREENSHOT_METHODS = new Set(['auto', 'accessibility', 'projection']);
export const AUDIO_SOURCES = new Set(['internal', 'mic']);
export const MAX_BINARY_META_BYTES = 1024 * 1024;
export const MAX_COMBO_STEPS = 50;
export const MAX_GESTURE_SEGMENTS = 20;
export const MAX_GESTURE_DURATION_MS = 60_000;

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

function assertOptionalBoolean(val, name) {
  if (val !== undefined && typeof val !== 'boolean') {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `"${name}" must be boolean.`);
  }
}

function assertPointList(points, name, { minPoints = 1, maxPoints = 500 } = {}) {
  if (!Array.isArray(points) || points.length < minPoints || points.length > maxPoints) {
    throw new ProtocolError(
      ERROR_CODES.ERR_INVALID_PAYLOAD,
      `"${name}" must be an array of ${minPoints}..${maxPoints} [x, y] points.`,
    );
  }
  for (const pt of points) {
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
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `"${name}" contains invalid [x, y] point.`);
    }
  }
}

function assertHumanJitter(params, prefix = '') {
  assertOptionalBoolean(params.human, `${prefix}human`);
  if (params.jitter !== undefined) {
    assertInt(params.jitter, `${prefix}jitter`, 0, 200);
  }
}

function validateStrokeSpec(stroke, label, { allowContinuations = false, prevContinuedIds = null, usedContinuations = null } = {}) {
  if (!isPlainObject(stroke)) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${label} must be an object.`);
  }
  assertPointList(stroke.points, `${label}.points`, { minPoints: 1, maxPoints: 500 });

  const startMs = stroke.startMs ?? 0;
  const durationMs = stroke.durationMs ?? 300;
  if (stroke.startMs !== undefined) assertInt(stroke.startMs, `${label}.startMs`, 0, MAX_GESTURE_DURATION_MS - 1);
  if (stroke.durationMs !== undefined) assertInt(stroke.durationMs, `${label}.durationMs`, 1, MAX_GESTURE_DURATION_MS);
  if (startMs + durationMs > MAX_GESTURE_DURATION_MS) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${label} startMs + durationMs exceeds ${MAX_GESTURE_DURATION_MS}ms.`);
  }

  assertOptionalBoolean(stroke.smooth, `${label}.smooth`);
  assertOptionalBoolean(stroke.willContinue, `${label}.willContinue`);

  if (stroke.id !== undefined && (typeof stroke.id !== 'string' || stroke.id.trim().length === 0 || stroke.id.length > 64 || stroke.id === '__anonymous__')) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${label}.id must be a non-empty string (<= 64 chars).`);
  }
  if (
    stroke.continuesFrom !== undefined &&
    (typeof stroke.continuesFrom !== 'string' || stroke.continuesFrom.trim().length === 0 || stroke.continuesFrom.length > 64 || stroke.continuesFrom === '__anonymous__')
  ) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${label}.continuesFrom must be a non-empty string.`);
  }

  if (!allowContinuations) {
    if (stroke.willContinue === true || stroke.continuesFrom !== undefined) {
      throw new ProtocolError(
        ERROR_CODES.ERR_INVALID_PAYLOAD,
        `${label} cannot use willContinue or continuesFrom outside multi-segment "segments".`,
      );
    }
  } else if (stroke.continuesFrom !== undefined) {
    if (!prevContinuedIds || !prevContinuedIds.has(stroke.continuesFrom)) {
      throw new ProtocolError(
        ERROR_CODES.ERR_INVALID_PAYLOAD,
        `${label}.continuesFrom ("${stroke.continuesFrom}") does not match a willContinue stroke id from the previous segment.`,
      );
    }
    if (usedContinuations?.has(stroke.continuesFrom)) {
      throw new ProtocolError(
        ERROR_CODES.ERR_INVALID_PAYLOAD,
        `${label}.continuesFrom ("${stroke.continuesFrom}") cannot be continued by multiple strokes.`,
      );
    }
    usedContinuations?.add(stroke.continuesFrom);
    if (stroke.startMs !== undefined && stroke.startMs !== 0) {
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${label}.startMs must be 0 when continuing a previous stroke.`);
    }
  }

  return startMs + durationMs;
}

function validateTapParams(params, prefix = '') {
  assertInt(params.x, `${prefix}x`, 0, 100_000);
  assertInt(params.y, `${prefix}y`, 0, 100_000);
  if (params.durationMs !== undefined) assertInt(params.durationMs, `${prefix}durationMs`, 1, MAX_GESTURE_DURATION_MS);
  assertHumanJitter(params, prefix);
}

function validateSwipeParams(params, prefix = '') {
  assertInt(params.x1, `${prefix}x1`, 0, 100_000);
  assertInt(params.y1, `${prefix}y1`, 0, 100_000);
  assertInt(params.x2, `${prefix}x2`, 0, 100_000);
  assertInt(params.y2, `${prefix}y2`, 0, 100_000);
  if (params.durationMs !== undefined) assertInt(params.durationMs, `${prefix}durationMs`, 1, MAX_GESTURE_DURATION_MS);
  if (params.curve !== undefined) assertInt(params.curve, `${prefix}curve`, -2_000, 2_000);
  assertHumanJitter(params, prefix);
}

function validateMultiTapParams(params, prefix = '') {
  assertPointList(params.points, `${prefix}points`, { minPoints: 2, maxPoints: 10 });
  const durationMs = params.durationMs ?? 50;
  const staggerMs = params.staggerMs ?? 0;
  if (params.durationMs !== undefined) assertInt(params.durationMs, `${prefix}durationMs`, 1, MAX_GESTURE_DURATION_MS);
  if (params.staggerMs !== undefined) assertInt(params.staggerMs, `${prefix}staggerMs`, 0, 5_000);
  assertHumanJitter(params, prefix);
  const totalSpan = (params.points.length - 1) * staggerMs + durationMs;
  if (totalSpan > MAX_GESTURE_DURATION_MS) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${prefix}multi_tap total span exceeds ${MAX_GESTURE_DURATION_MS}ms.`);
  }
  return totalSpan;
}

function validateJoystickParams(params, prefix = '') {
  assertInt(params.x, `${prefix}x`, 0, 100_000);
  assertInt(params.y, `${prefix}y`, 0, 100_000);

  const hasAngle = params.angle !== undefined;
  const hasDistance = params.distance !== undefined;
  const hasDx = params.dx !== undefined;
  const hasDy = params.dy !== undefined;
  const hasWaypoints = params.waypoints !== undefined;

  const modeCount = Number(hasAngle || hasDistance) + Number(hasDx || hasDy) + Number(hasWaypoints);
  if (modeCount !== 1) {
    throw new ProtocolError(
      ERROR_CODES.ERR_INVALID_PAYLOAD,
      `${prefix}joystick requires exactly one target mode: (angle + distance), (dx + dy), or waypoints.`,
    );
  }

  if (hasAngle || hasDistance) {
    if (!hasAngle || !hasDistance) {
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${prefix}joystick polar mode requires both "angle" and "distance".`);
    }
    assertNumber(params.angle, `${prefix}angle`, -3_600, 3_600);
    assertInt(params.distance, `${prefix}distance`, 1, 5_000);
  } else if (hasDx || hasDy) {
    if (!hasDx || !hasDy) {
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${prefix}joystick delta mode requires both "dx" and "dy".`);
    }
    assertInt(params.dx, `${prefix}dx`, -5_000, 5_000);
    assertInt(params.dy, `${prefix}dy`, -5_000, 5_000);
  } else {
    assertPointList(params.waypoints, `${prefix}waypoints`, { minPoints: 1, maxPoints: 20 });
  }

  const defaultMoveMs = hasWaypoints ? Math.max(120, params.waypoints.length * 80) : 120;
  const moveMs = params.moveMs ?? defaultMoveMs;
  const holdMs = params.holdMs ?? 500;
  if (params.moveMs !== undefined) assertInt(params.moveMs, `${prefix}moveMs`, 1, 30_000);
  if (params.holdMs !== undefined) assertInt(params.holdMs, `${prefix}holdMs`, 0, 55_000);

  const totalMs = moveMs + holdMs;
  if (totalMs > MAX_GESTURE_DURATION_MS) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${prefix}joystick moveMs + holdMs exceeds ${MAX_GESTURE_DURATION_MS}ms.`);
  }

  assertHumanJitter(params, prefix);

  if (params.buttons !== undefined) {
    if (!Array.isArray(params.buttons) || params.buttons.length > 9) {
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${prefix}buttons must be an array of at most 9 action buttons.`);
    }
    for (const [bIdx, btn] of params.buttons.entries()) {
      if (!isPlainObject(btn)) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${prefix}buttons[${bIdx}] must be an object.`);
      }
      assertInt(btn.x, `${prefix}buttons[${bIdx}].x`, 0, 100_000);
      assertInt(btn.y, `${prefix}buttons[${bIdx}].y`, 0, 100_000);
      const atMs = btn.atMs ?? 0;
      const btnDur = btn.durationMs ?? 50;
      if (btn.atMs !== undefined) assertInt(btn.atMs, `${prefix}buttons[${bIdx}].atMs`, 0, MAX_GESTURE_DURATION_MS - 1);
      if (btn.durationMs !== undefined) assertInt(btn.durationMs, `${prefix}buttons[${bIdx}].durationMs`, 1, 10_000);
      if (atMs + btnDur > totalMs) {
        throw new ProtocolError(
          ERROR_CODES.ERR_INVALID_PAYLOAD,
          `${prefix}buttons[${bIdx}] atMs + durationMs (${atMs + btnDur}ms) exceeds joystick duration (${totalMs}ms).`,
        );
      }
    }
  }

  return totalMs;
}

function validateKeyParams(params, prefix = '') {
  if (typeof params.key !== 'string' || !ALLOWED_KEYS.has(params.key.toUpperCase())) {
    throw new ProtocolError(
      ERROR_CODES.ERR_INVALID_PAYLOAD,
      `Invalid ${prefix}key "${params.key}". Allowed: ${Array.from(ALLOWED_KEYS).join(', ')}`,
    );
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
      assertOptionalBoolean(params.includeUi, 'includeUi');
      break;
    }
    case 'ui_tree': {
      assertOptionalBoolean(params.includeAll, 'includeAll');
      break;
    }
    case 'tap':
    case 'long_press': {
      validateTapParams(params);
      break;
    }
    case 'swipe': {
      validateSwipeParams(params);
      break;
    }
    case 'pinch': {
      assertInt(params.x, 'x', 0, 100_000);
      assertInt(params.y, 'y', 0, 100_000);
      assertNumber(params.scale, 'scale', 0.05, 20);
      if (params.spread !== undefined) assertInt(params.spread, 'spread', 10, 10_000);
      if (params.durationMs !== undefined) assertInt(params.durationMs, 'durationMs', 10, MAX_GESTURE_DURATION_MS);
      break;
    }
    case 'gesture': {
      const hasStrokes = params.strokes !== undefined;
      const hasSegments = params.segments !== undefined;
      if (hasStrokes === hasSegments) {
        throw new ProtocolError(
          ERROR_CODES.ERR_INVALID_PAYLOAD,
          'gesture requires either "strokes" or "segments" (and not both).',
        );
      }
      if (hasStrokes) {
        if (!Array.isArray(params.strokes) || params.strokes.length === 0 || params.strokes.length > 10) {
          throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '"strokes" must be an array of 1..10 strokes.');
        }
        for (const [idx, stroke] of params.strokes.entries()) {
          validateStrokeSpec(stroke, `Stroke[${idx}]`, { allowContinuations: false });
        }
      } else {
        if (!Array.isArray(params.segments) || params.segments.length === 0 || params.segments.length > MAX_GESTURE_SEGMENTS) {
          throw new ProtocolError(
            ERROR_CODES.ERR_INVALID_PAYLOAD,
            `"segments" must be an array of 1..${MAX_GESTURE_SEGMENTS} segments.`,
          );
        }
        let prevContinuedIds = new Set();
        let totalDurationMs = 0;
        for (const [sIdx, seg] of params.segments.entries()) {
          if (!isPlainObject(seg) || !Array.isArray(seg.strokes) || seg.strokes.length === 0 || seg.strokes.length > 10) {
            throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Segment[${sIdx}].strokes must be an array of 1..10 strokes.`);
          }
          const segmentIds = new Set();
          const nextContinuedIds = new Set();
          const usedContinuations = new Set();
          let segmentMaxEnd = 0;
          const isLast = sIdx === params.segments.length - 1;

          for (const [idx, stroke] of seg.strokes.entries()) {
            const label = `Segment[${sIdx}].strokes[${idx}]`;
            const strokeEnd = validateStrokeSpec(stroke, label, {
              allowContinuations: true,
              prevContinuedIds,
              usedContinuations,
            });
            segmentMaxEnd = Math.max(segmentMaxEnd, strokeEnd);

            if (
              sIdx > 0 &&
              prevContinuedIds.has('__anonymous__') &&
              stroke.continuesFrom === undefined &&
              seg.strokes.length === 1 &&
              (stroke.startMs ?? 0) === 0
            ) {
              usedContinuations.add('__anonymous__');
            }

            if (stroke.id !== undefined) {
              if (segmentIds.has(stroke.id)) {
                throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Segment[${sIdx}] has duplicate stroke id "${stroke.id}".`);
              }
              segmentIds.add(stroke.id);
            }
            if (stroke.willContinue === true) {
              if (isLast) {
                throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `${label} cannot set willContinue=true on the final segment.`);
              }
              if (stroke.id !== undefined) {
                nextContinuedIds.add(stroke.id);
              } else {
                // Allow single anonymous continuation only if segment has 1 willContinue stroke
                if (nextContinuedIds.has('__anonymous__')) {
                  throw new ProtocolError(
                    ERROR_CODES.ERR_INVALID_PAYLOAD,
                    `Segment[${sIdx}] has multiple willContinue strokes; assign unique "id" values.`,
                  );
                }
                nextContinuedIds.add('__anonymous__');
              }
            }
          }
          if (sIdx > 0 && usedContinuations.size !== prevContinuedIds.size) {
            const missing = Array.from(prevContinuedIds).filter((id) => !usedContinuations.has(id));
            throw new ProtocolError(
              ERROR_CODES.ERR_INVALID_PAYLOAD,
              `Segment[${sIdx}] must continue all willContinue strokes from Segment[${sIdx - 1}] (missing: ${missing.join(', ')}).`,
            );
          }
          totalDurationMs += segmentMaxEnd;
          if (totalDurationMs > MAX_GESTURE_DURATION_MS) {
            throw new ProtocolError(
              ERROR_CODES.ERR_INVALID_PAYLOAD,
              `gesture total duration across segments exceeds ${MAX_GESTURE_DURATION_MS}ms.`,
            );
          }
          prevContinuedIds = nextContinuedIds;
        }
      }
      break;
    }
    case 'multi_tap': {
      validateMultiTapParams(params);
      break;
    }
    case 'joystick': {
      validateJoystickParams(params);
      break;
    }
    case 'two_finger_swipe': {
      assertInt(params.x1, 'x1', 0, 100_000);
      assertInt(params.y1, 'y1', 0, 100_000);
      assertInt(params.x2, 'x2', 0, 100_000);
      assertInt(params.y2, 'y2', 0, 100_000);
      if (params.spacing !== undefined) assertInt(params.spacing, 'spacing', 10, 2_000);
      if (params.durationMs !== undefined) assertInt(params.durationMs, 'durationMs', 1, MAX_GESTURE_DURATION_MS);
      assertHumanJitter(params);
      break;
    }
    case 'rotate': {
      assertInt(params.x, 'x', 0, 100_000);
      assertInt(params.y, 'y', 0, 100_000);
      assertNumber(params.angle, 'angle', -720, 720);
      if (params.angle === 0) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Parameter "angle" for rotate must be non-zero.');
      }
      if (params.radius !== undefined) assertInt(params.radius, 'radius', 10, 5_000);
      if (params.startAngle !== undefined) assertNumber(params.startAngle, 'startAngle', -3_600, 3_600);
      if (params.durationMs !== undefined) assertInt(params.durationMs, 'durationMs', 10, MAX_GESTURE_DURATION_MS);
      assertOptionalBoolean(params.human, 'human');
      break;
    }
    case 'combo': {
      const hasSteps = params.steps !== undefined;
      const hasBurst = params.x !== undefined || params.y !== undefined || params.count !== undefined;
      if (hasSteps && hasBurst) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'combo accepts either "steps" or burst shorthand (x, y, count), not both.');
      }
      if (!hasSteps && !hasBurst) {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'combo requires either "steps" or burst shorthand (x, y, count).');
      }

      if (hasSteps) {
        if (!Array.isArray(params.steps) || params.steps.length === 0 || params.steps.length > MAX_COMBO_STEPS) {
          throw new ProtocolError(
            ERROR_CODES.ERR_INVALID_PAYLOAD,
            `combo "steps" must be an array of 1..${MAX_COMBO_STEPS} steps.`,
          );
        }
        let totalDurationMs = 0;
        for (const [idx, step] of params.steps.entries()) {
          if (!isPlainObject(step) || typeof step.type !== 'string' || !COMBO_STEP_TYPES.has(step.type)) {
            throw new ProtocolError(
              ERROR_CODES.ERR_INVALID_PAYLOAD,
              `steps[${idx}].type must be one of: ${Array.from(COMBO_STEP_TYPES).join(', ')}`,
            );
          }
          const prefix = `steps[${idx}].`;
          switch (step.type) {
            case 'tap':
              validateTapParams(step, prefix);
              totalDurationMs += step.durationMs ?? 50;
              break;
            case 'swipe':
              validateSwipeParams(step, prefix);
              totalDurationMs += step.durationMs ?? 300;
              break;
            case 'multi_tap':
              totalDurationMs += validateMultiTapParams(step, prefix);
              break;
            case 'wait':
              assertInt(step.durationMs, `${prefix}durationMs`, 1, 30_000);
              totalDurationMs += step.durationMs;
              break;
            case 'key':
              validateKeyParams(step, prefix);
              break;
            case 'joystick':
              totalDurationMs += validateJoystickParams(step, prefix);
              break;
          }
          if (totalDurationMs > MAX_GESTURE_DURATION_MS) {
            throw new ProtocolError(
              ERROR_CODES.ERR_INVALID_PAYLOAD,
              `combo total estimated duration exceeds ${MAX_GESTURE_DURATION_MS}ms.`,
            );
          }
        }
      } else {
        assertInt(params.x, 'x', 0, 100_000);
        assertInt(params.y, 'y', 0, 100_000);
        assertInt(params.count, 'count', 1, MAX_COMBO_STEPS);
        const intervalMs = params.intervalMs ?? 40;
        const durationMs = params.durationMs ?? 30;
        if (params.intervalMs !== undefined) assertInt(params.intervalMs, 'intervalMs', 0, 10_000);
        if (params.durationMs !== undefined) assertInt(params.durationMs, 'durationMs', 1, 5_000);
        assertHumanJitter(params);
        const totalBurstMs = params.count * durationMs + (params.count - 1) * intervalMs;
        if (totalBurstMs > MAX_GESTURE_DURATION_MS) {
          throw new ProtocolError(
            ERROR_CODES.ERR_INVALID_PAYLOAD,
            `combo burst total duration (${totalBurstMs}ms) exceeds ${MAX_GESTURE_DURATION_MS}ms.`,
          );
        }
      }
      break;
    }
    case 'type': {
      if (typeof params.text !== 'string') {
        throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '"text" must be a string.');
      }
      assertOptionalBoolean(params.clear, 'clear');
      assertOptionalBoolean(params.submit, 'submit');
      if (params.mode !== undefined && (typeof params.mode !== 'string' || !TYPE_MODES.has(params.mode))) {
        throw new ProtocolError(
          ERROR_CODES.ERR_INVALID_PAYLOAD,
          `Invalid type mode "${params.mode}". Allowed: ${Array.from(TYPE_MODES).join(', ')}`,
        );
      }
      if (params.delayMs !== undefined) assertInt(params.delayMs, 'delayMs', 0, 2_000);
      break;
    }
    case 'key': {
      validateKeyParams(params);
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
