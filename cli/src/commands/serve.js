import { spawn } from 'node:child_process';
import fsSync from 'node:fs';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  DEFAULT_HOST,
  DEFAULT_PORT,
  DEFAULT_SCREENSHOT_DIR,
  getStateDir,
} from '../config.js';
import { AuthManager } from '../auth/hmac.js';
import { readDaemonState } from '../ipc/client.js';
import { IpcServer } from '../ipc/server.js';
import { ERROR_CODES, ProtocolError } from '../protocol/schema.js';
import { PilotWsServer } from '../ws/server.js';
import { buildSmartConnectUrl, parseCommandArgs, parseIntOpt } from './helpers.js';

export const SERVE_HELP = `Usage: omnipilot serve [options]

Start the OmniPilot WebSocket & local IPC multi-device daemon.

Options:
  --host <ip>            Bind host (default: 127.0.0.1)
  --port <num>           WebSocket listen port (default: 8765)
  --public-url <url>     Public ws:// or wss:// URL printed with pairing code
  --out-dir <path>       Capture directory recorded in daemon state (default: ./screenshots_omniC)
  --daemon               Run server detached in background
  --idle-timeout <sec>   Auto-shutdown after N idle seconds (0 = disabled)
  --json                 Output startup info as JSON (best with --daemon)
  -h, --help             Show this help message
`;

/**
 * Starts the WebSocket + IPC daemon in-process (used directly or by tests).
 */
export async function startDaemonInstance({
  host = DEFAULT_HOST,
  port = DEFAULT_PORT,
  publicUrl = null,
  outDir = DEFAULT_SCREENSHOT_DIR,
  idleTimeoutSec = 0,
  stateDir = getStateDir(),
  authManager = new AuthManager(),
  heartbeatIntervalMs,
  heartbeatTimeoutMs,
  authTimeoutMs,
} = {}) {
  let stopFn = null;
  let idleTimer = null;

  const resetIdleTimer = () => {
    if (idleTimeoutSec <= 0) return;
    if (idleTimer) clearTimeout(idleTimer);
    idleTimer = setTimeout(() => {
      stopFn?.('idle_timeout');
    }, idleTimeoutSec * 1000);
    idleTimer.unref?.();
  };

  const wsServer = new PilotWsServer({
    host,
    port,
    authManager,
    heartbeatIntervalMs,
    heartbeatTimeoutMs,
    authTimeoutMs,
    onActivity: resetIdleTimer,
  });

  await wsServer.start();
  const wsAddress = wsServer.address();
  const smartUrl = buildSmartConnectUrl({
    host,
    port: wsAddress.port,
    publicUrl,
    pairingCode: authManager.getPairingCode(),
  });

  const ipcServer = new IpcServer({
    wsServer,
    stateDir,
    publicUrl: smartUrl,
    baseUrl: publicUrl,
    outDir,
    onActivity: resetIdleTimer,
    onStopRequested: () => stopFn?.('ipc_stop'),
  });

  try {
    await ipcServer.start();
  } catch (err) {
    await wsServer.close().catch(() => {});
    throw err;
  }

  const syncState = () => {
    ipcServer.writeStateFile().catch(() => {});
  };
  wsServer.on('device_connected', syncState);
  wsServer.on('device_disconnected', syncState);
  wsServer.on('device_status', syncState);

  let closed = false;
  let resolveStopped;
  const stoppedPromise = new Promise((resolve) => {
    resolveStopped = resolve;
  });

  stopFn = async (reason = 'manual') => {
    if (closed) return;
    closed = true;
    if (idleTimer) {
      clearTimeout(idleTimer);
      idleTimer = null;
    }
    await ipcServer.close().catch(() => {});
    await wsServer.close().catch(() => {});
    resolveStopped(reason);
  };

  resetIdleTimer();

  return {
    wsServer,
    ipcServer,
    authManager,
    wsAddress,
    smartUrl,
    stop: stopFn,
    waitUntilStopped: () => stoppedPromise,
  };
}

async function spawnDetachedDaemon(rawArgs, { stateDir, json }) {
  const binPath = fileURLToPath(new URL('../../bin/omnipilot.js', import.meta.url));
  const valueFlags = new Set(['--host', '--port', '--public-url', '--out-dir', '--idle-timeout', '--timeout', '--target']);
  const filteredArgs = [];
  for (let i = 0; i < rawArgs.length; i++) {
    const a = rawArgs[i];
    if (a === '--daemon') continue;
    filteredArgs.push(a);
    if (valueFlags.has(a) && i + 1 < rawArgs.length) {
      i += 1;
      filteredArgs.push(rawArgs[i]);
    }
  }
  await fs.mkdir(stateDir, { recursive: true, mode: 0o700 });
  const logPath = path.join(stateDir, 'daemon.log');
  const logFd = fsSync.openSync(logPath, 'a');

  const child = spawn(process.execPath, [binPath, 'serve', ...filteredArgs], {
    detached: true,
    stdio: ['ignore', logFd, logFd],
    env: { ...process.env, OMNIPILOT_DAEMON_CHILD: '1' },
  });
  let earlyExit = null;
  const onEarlyExit = (code, signal) => {
    earlyExit = { code, signal };
  };
  child.once('exit', onEarlyExit);
  child.unref();
  fsSync.closeSync(logFd);

  const deadline = Date.now() + 5000;
  let state = null;
  while (Date.now() < deadline) {
    if (earlyExit) {
      break;
    }
    const candidate = await readDaemonState(stateDir).catch(() => null);
    if (candidate && candidate.pid === child.pid) {
      state = candidate;
      break;
    }
    await new Promise((r) => setTimeout(r, 80));
  }
  child.off('exit', onEarlyExit);

  if (!state) {
    const logTail = await fs.readFile(logPath, 'utf8').then((txt) => txt.trim().split('\n').slice(-5).join(' | ')).catch(() => '');
    const detail = earlyExit
      ? `Daemon exited prematurely (code=${earlyExit.code}, signal=${earlyExit.signal}).`
      : 'Daemon failed to become ready within 5s.';
    throw new ProtocolError(
      ERROR_CODES.ERR_INTERNAL,
      `${detail}${logTail ? ` Log: ${logTail}` : ''} Check ${logPath}`,
    );
  }

  if (json) {
    process.stdout.write(
      `${JSON.stringify({
        ok: true,
        daemon: true,
        pid: state.pid,
        wsHost: state.wsHost,
        wsPort: state.wsPort,
        connectUrl: state.publicUrl,
        logPath,
      }, null, 2)}\n`,
    );
  } else {
    process.stdout.write(`OmniPilot daemon started (PID ${state.pid})\n`);
    process.stdout.write(`Connect URL: ${state.publicUrl}\n`);
    process.stdout.write(`Log file:    ${logPath}\n`);
  }
}

export async function runServeCommand(args) {
  const { values } = parseCommandArgs(args, {
    host: { type: 'string', default: DEFAULT_HOST },
    port: { type: 'string', default: String(DEFAULT_PORT) },
    'public-url': { type: 'string' },
    'out-dir': { type: 'string', default: DEFAULT_SCREENSHOT_DIR },
    daemon: { type: 'boolean', default: false },
    'idle-timeout': { type: 'string', default: '0' },
  });

  if (values.help) {
    process.stdout.write(SERVE_HELP);
    return;
  }

  const port = parseIntOpt(values.port, 'port', { min: 0, max: 65535 });
  const idleTimeoutSec = parseIntOpt(values['idle-timeout'], 'idle-timeout', { min: 0, max: 86_400 });
  if (values['public-url']) {
    let parsed;
    try {
      parsed = new URL(values['public-url']);
    } catch {
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, `Invalid --public-url: ${values['public-url']}`);
    }
    if (parsed.protocol !== 'ws:' && parsed.protocol !== 'wss:') {
      throw new ProtocolError(ERROR_CODES.ERR_INVALID_PAYLOAD, '--public-url must start with ws:// or wss://');
    }
  }

  const stateDir = getStateDir();
  if (values.daemon && process.env.OMNIPILOT_DAEMON_CHILD !== '1') {
    await spawnDetachedDaemon(args, { stateDir, json: values.json });
    return;
  }

  const instance = await startDaemonInstance({
    host: values.host,
    port,
    publicUrl: values['public-url'] || null,
    outDir: values['out-dir'],
    idleTimeoutSec,
    stateDir,
  });

  if (values.json) {
    process.stdout.write(
      `${JSON.stringify({
        ok: true,
        pid: process.pid,
        wsHost: instance.wsAddress.address,
        wsPort: instance.wsAddress.port,
        connectUrl: instance.smartUrl,
        pairingCode: instance.authManager.getPairingCode(),
      }, null, 2)}\n`,
    );
  } else {
    process.stdout.write(`OmniPilot WebSocket server listening on ${instance.wsAddress.address}:${instance.wsAddress.port}\n`);
    process.stdout.write(`Connect URL (paste into OmniPilot Android/Desktop/Browser agent):\n`);
    process.stdout.write(`  ${instance.smartUrl}\n`);
    process.stdout.write(`Run "omnipilot pair" to issue additional single-use device pairing URLs.\n`);
    process.stdout.write(`Press Ctrl+C or run "omnipilot stop" to shut down.\n`);
  }

  instance.wsServer.on('device_connected', (dev) => {
    if (!values.json) {
      const plat = dev.sdkInt != null ? `${dev.platform} SDK ${dev.sdkInt}` : dev.platform;
      process.stdout.write(`[connected] ${dev.deviceName} (${dev.deviceId}, ${plat})\n`);
    }
  });
  instance.wsServer.on('device_disconnected', (dev) => {
    if (!values.json) {
      process.stdout.write(`[disconnected] ${dev.deviceId || 'device'} (${dev.platform || '?'})\n`);
    }
  });

  const onSignal = () => {
    instance.stop('signal');
  };
  process.once('SIGINT', onSignal);
  process.once('SIGTERM', onSignal);

  await instance.waitUntilStopped();
  process.off('SIGINT', onSignal);
  process.off('SIGTERM', onSignal);
}
