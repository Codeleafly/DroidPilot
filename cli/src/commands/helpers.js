import { parseArgs } from 'node:util';
import { DEFAULT_TIMEOUT_MS } from '../config.js';
import { sendIpcCommand } from '../ipc/client.js';
import { ERROR_CODES, ProtocolError } from '../protocol/schema.js';

export function parseCommandArgs(args, options = {}, allowPositionals = false) {
  try {
    return parseArgs({
      args,
      options: {
        help: { type: 'boolean', short: 'h', default: false },
        json: { type: 'boolean', default: false },
        timeout: { type: 'string' },
        ...options,
      },
      allowPositionals,
      strict: true,
    });
  } catch (err) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, err.message);
  }
}

export function parseIntOpt(value, name, { min = -Infinity, max = Infinity, required = false, defaultValue = undefined } = {}) {
  if (value === undefined) {
    if (required) {
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Missing required flag --${name}.`);
    }
    return defaultValue;
  }
  if (!/^-?\d+$/.test(String(value).trim())) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Flag --${name} must be an integer, got "${value}".`);
  }
  const num = Number.parseInt(value, 10);
  if (!Number.isSafeInteger(num) || num < min || num > max) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Flag --${name} must be between ${min} and ${max}.`);
  }
  return num;
}

export function parseFloatOpt(value, name, { min = -Infinity, max = Infinity, required = false, defaultValue = undefined } = {}) {
  if (value === undefined) {
    if (required) {
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Missing required flag --${name}.`);
    }
    return defaultValue;
  }
  const num = Number(value);
  if (!Number.isFinite(num) || String(value).trim() === '') {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Flag --${name} must be a finite number, got "${value}".`);
  }
  if (num < min || num > max) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Flag --${name} must be between ${min} and ${max}.`);
  }
  return num;
}

export function parseTimeoutMs(rawTimeout, fallback = DEFAULT_TIMEOUT_MS) {
  return parseIntOpt(rawTimeout, 'timeout', { min: 100, max: 300_000, defaultValue: fallback });
}

export function formatTimestampSlug(date = new Date()) {
  const pad = (n, width = 2) => String(n).padStart(width, '0');
  const y = date.getUTCFullYear();
  const m = pad(date.getUTCMonth() + 1);
  const d = pad(date.getUTCDate());
  const hh = pad(date.getUTCHours());
  const mm = pad(date.getUTCMinutes());
  const ss = pad(date.getUTCSeconds());
  const ms = pad(date.getUTCMilliseconds(), 3);
  return `${y}${m}${d}_${hh}${mm}${ss}_${ms}`;
}

export function sanitizeBaseName(name) {
  const cleaned = String(name)
    .replace(/\.(png|json|wav)$/i, '')
    .replace(/[^a-zA-Z0-9._-]/g, '_')
    .replace(/^\.+/, '');
  if (!cleaned) {
    throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Invalid output --name "${name}".`);
  }
  return cleaned;
}

export function buildSmartConnectUrl({ host, port, publicUrl, pairingCode }) {
  let base;
  if (publicUrl) {
    const u = new URL(publicUrl);
    u.searchParams.set('code', pairingCode);
    return u.toString();
  }
  const rawHost = host === '0.0.0.0' || host === '::' ? '127.0.0.1' : host;
  const connectHost = rawHost.includes(':') && !rawHost.startsWith('[') ? `[${rawHost}]` : rawHost;
  base = new URL(`ws://${connectHost}:${port}`);
  base.searchParams.set('code', pairingCode);
  return base.toString();
}

export async function dispatchDeviceCommand({ action, params = {}, timeoutMs = DEFAULT_TIMEOUT_MS, binaryBuffer = null, binaryKind, binaryMime }) {
  const res = await sendIpcCommand({
    action,
    params,
    timeoutMs,
    binaryBuffer,
    binaryKind,
    binaryMime,
  });
  if (!res.ok) {
    const err = res.error || { code: ERROR_CODES.ERR_INTERNAL, message: 'Unknown command error.' };
    throw new ProtocolError(err.code || ERROR_CODES.ERR_INTERNAL, err.message || 'Command failed.', err.details);
  }
  return res;
}

export function printResult({ json = false, data, lines = [] }, io = { stdout: process.stdout }) {
  if (json) {
    io.stdout.write(`${JSON.stringify({ ok: true, ...data }, null, 2)}\n`);
    return;
  }
  for (const line of lines) {
    io.stdout.write(`${line}\n`);
  }
}
