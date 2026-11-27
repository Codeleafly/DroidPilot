import { ALLOWED_KEYS, ERROR_CODES, ProtocolError } from '../protocol/schema.js';
import {
  dispatchDeviceCommand,
  parseCommandArgs,
  parseFloatOpt,
  parseIntOpt,
  parseTimeoutMs,
  printResult,
} from './helpers.js';

export const INPUT_HELP = {
  tap: `Usage: droidpilot tap --x <int> --y <int> [--duration <ms>] [--json]\n`,
  'long-press': `Usage: droidpilot long-press --x <int> --y <int> [--duration 600] [--json]\n`,
  swipe: `Usage: droidpilot swipe --x1 <int> --y1 <int> --x2 <int> --y2 <int> [--duration 300] [--json]\n`,
  pinch: `Usage: droidpilot pinch --x <int> --y <int> --scale <float> [--spread 250] [--duration 350] [--json]\n`,
  gesture: `Usage: droidpilot gesture --strokes '<json>' [--json]\n`,
  type: `Usage: droidpilot type --text "<string>" [--clear] [--submit] [--json]\n`,
  key: `Usage: droidpilot key --key <${Array.from(ALLOWED_KEYS).join('|')}> [--json]\n`,
};

async function sendInputAction({ action, params, json, timeoutMs, message }) {
  const res = await dispatchDeviceCommand({ action, params, timeoutMs });
  printResult({
    json,
    data: { action, ...(res.data || {}) },
    lines: [message],
  });
}

export async function runTapCommand(args, { isLongPress = false } = {}) {
  const { values } = parseCommandArgs(args, {
    x: { type: 'string' },
    y: { type: 'string' },
    duration: { type: 'string' },
  });
  if (values.help) {
    process.stdout.write(isLongPress ? INPUT_HELP['long-press'] : INPUT_HELP.tap);
    return;
  }

  const x = parseIntOpt(values.x, 'x', { min: 0, max: 100_000, required: true });
  const y = parseIntOpt(values.y, 'y', { min: 0, max: 100_000, required: true });
  const durationMs = parseIntOpt(values.duration, 'duration', {
    min: 1,
    max: 60_000,
    defaultValue: isLongPress ? 600 : 50,
  });

  const action = isLongPress ? 'long_press' : 'tap';
  await sendInputAction({
    action,
    params: { x, y, durationMs },
    json: values.json,
    timeoutMs: parseTimeoutMs(values.timeout),
    message: `${isLongPress ? 'Long-pressed' : 'Tapped'} (${x}, ${y}) for ${durationMs}ms`,
  });
}

export async function runSwipeCommand(args) {
  const { values } = parseCommandArgs(args, {
    x1: { type: 'string' },
    y1: { type: 'string' },
    x2: { type: 'string' },
    y2: { type: 'string' },
    duration: { type: 'string', default: '300' },
  });
  if (values.help) {
    process.stdout.write(INPUT_HELP.swipe);
    return;
  }

  const x1 = parseIntOpt(values.x1, 'x1', { min: 0, max: 100_000, required: true });
  const y1 = parseIntOpt(values.y1, 'y1', { min: 0, max: 100_000, required: true });
  const x2 = parseIntOpt(values.x2, 'x2', { min: 0, max: 100_000, required: true });
  const y2 = parseIntOpt(values.y2, 'y2', { min: 0, max: 100_000, required: true });
  const durationMs = parseIntOpt(values.duration, 'duration', { min: 1, max: 60_000 });

  await sendInputAction({
    action: 'swipe',
    params: { x1, y1, x2, y2, durationMs },
    json: values.json,
    timeoutMs: parseTimeoutMs(values.timeout),
    message: `Swiped (${x1}, ${y1}) -> (${x2}, ${y2}) in ${durationMs}ms`,
  });
}

export async function runPinchCommand(args) {
  const { values } = parseCommandArgs(args, {
    x: { type: 'string' },
    y: { type: 'string' },
    scale: { type: 'string' },
    spread: { type: 'string', default: '250' },
    duration: { type: 'string', default: '350' },
  });
  if (values.help) {
    process.stdout.write(INPUT_HELP.pinch);
    return;
  }

  const x = parseIntOpt(values.x, 'x', { min: 0, max: 100_000, required: true });
  const y = parseIntOpt(values.y, 'y', { min: 0, max: 100_000, required: true });
  const scale = parseFloatOpt(values.scale, 'scale', { min: 0.05, max: 20, required: true });
  const spread = parseIntOpt(values.spread, 'spread', { min: 10, max: 10_000 });
  const durationMs = parseIntOpt(values.duration, 'duration', { min: 10, max: 60_000 });

  await sendInputAction({
    action: 'pinch',
    params: { x, y, scale, spread, durationMs },
    json: values.json,
    timeoutMs: parseTimeoutMs(values.timeout),
    message: `Pinched at (${x}, ${y}) scale=${scale} spread=${spread} in ${durationMs}ms`,
  });
}

export async function runGestureCommand(args) {
  const { values } = parseCommandArgs(args, {
    strokes: { type: 'string' },
  });
  if (values.help) {
    process.stdout.write(INPUT_HELP.gesture);
    return;
  }
  if (!values.strokes) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Missing required flag --strokes.');
  }

  let strokes;
  try {
    strokes = JSON.parse(values.strokes);
  } catch (err) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Invalid JSON for --strokes: ${err.message}`);
  }

  await sendInputAction({
    action: 'gesture',
    params: { strokes },
    json: values.json,
    timeoutMs: parseTimeoutMs(values.timeout),
    message: `Dispatched multi-stroke gesture (${Array.isArray(strokes) ? strokes.length : 0} strokes)`,
  });
}

export async function runTypeCommand(args) {
  const { values } = parseCommandArgs(args, {
    text: { type: 'string' },
    clear: { type: 'boolean', default: false },
    submit: { type: 'boolean', default: false },
  });
  if (values.help) {
    process.stdout.write(INPUT_HELP.type);
    return;
  }
  if (values.text === undefined) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Missing required flag --text.');
  }

  await sendInputAction({
    action: 'type',
    params: {
      text: values.text,
      clear: values.clear,
      submit: values.submit,
    },
    json: values.json,
    timeoutMs: parseTimeoutMs(values.timeout),
    message: `Typed ${values.text.length} character(s)${values.submit ? ' and submitted' : ''}`,
  });
}

export async function runKeyCommand(args) {
  const { values } = parseCommandArgs(args, {
    key: { type: 'string' },
  });
  if (values.help) {
    process.stdout.write(INPUT_HELP.key);
    return;
  }
  if (!values.key) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, 'Missing required flag --key.');
  }
  const normalized = values.key.toUpperCase();
  if (!ALLOWED_KEYS.has(normalized)) {
    throw new ProtocolError(
      ERROR_CODES.ERR_INVALID_PAYLOAD,
      `Invalid key "${values.key}". Allowed: ${Array.from(ALLOWED_KEYS).join(', ')}`,
    );
  }

  await sendInputAction({
    action: 'key',
    params: { key: normalized },
    json: values.json,
    timeoutMs: parseTimeoutMs(values.timeout),
    message: `Sent key action: ${normalized}`,
  });
}
