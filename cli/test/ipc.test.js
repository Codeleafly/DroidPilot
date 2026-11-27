import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { promisify } from 'node:util';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { computeAuthHmac, deriveSessionSecret } from '../src/auth/hmac.js';
import { startDaemonInstance } from '../src/commands/serve.js';
import { sendIpcCommand } from '../src/ipc/client.js';
import { ERROR_CODES, decodeBinaryFrame, encodeBinaryFrame } from '../src/protocol/schema.js';
import {
  FrameParser,
  encodeBinaryFrame as wsEncodeBinaryFrame,
  encodeCloseFrame,
  encodePongFrame,
  encodeTextFrame,
} from '../src/ws/frames.js';

const execFileAsync = promisify(execFile);
const CLI_BIN = fileURLToPath(new URL('../bin/droidpilot.js', import.meta.url));

/**
 * Minimal pure-Node RFC 6455 test client acting as the Android companion app.
 */
async function connectMockAndroidClient(connectUrl, { deviceId = 'mock-pixel-9', deviceName = 'Pixel 9 Pro', sdkInt = 35, sessionTokenOverride = null, handler } = {}) {
  const parsed = new URL(connectUrl);
  const code = parsed.searchParams.get('code');
  const secret = sessionTokenOverride ? deriveSessionSecret(sessionTokenOverride) : code;

  const wsKey = crypto.randomBytes(16).toString('base64');
  const req = http.request({
    host: parsed.hostname,
    port: Number(parsed.port),
    path: '/ws',
    headers: {
      Connection: 'Upgrade',
      Upgrade: 'websocket',
      'Sec-WebSocket-Version': '13',
      'Sec-WebSocket-Key': wsKey,
    },
  });

  const socket = await new Promise((resolve, reject) => {
    req.on('upgrade', (res, sock, head) => {
      sock.setNoDelay?.(true);
      resolve({ sock, head });
    });
    req.on('error', reject);
    req.end();
  });

  const parser = new FrameParser({ requireMasked: false });
  const pendingUploads = new Map();
  let authResolve;
  let authReject;
  const authPromise = new Promise((resolve, reject) => {
    authResolve = resolve;
    authReject = reject;
  });

  const sendText = (obj) => socket.sock.write(encodeTextFrame(JSON.stringify(obj), { masked: true }));
  const sendBinary = (meta, payload) => {
    const proto = encodeBinaryFrame(meta, payload);
    socket.sock.write(wsEncodeBinaryFrame(proto, { masked: true }));
  };

  const processChunk = async (chunk) => {
    const frames = parser.push(chunk);
    for (const f of frames) {
      if (f.type === 'ping') {
        socket.sock.write(encodePongFrame(f.data, { masked: true }));
        continue;
      }
      if (f.type === 'close') {
        authReject(new Error(`Closed by server: ${f.code} ${f.reason}`));
        continue;
      }
      if (f.type === 'binary') {
        const { metadata, payload } = decodeBinaryFrame(f.data);
        const existing = pendingUploads.get(metadata.id) || [];
        existing[metadata.chunkIndex ?? 0] = payload;
        pendingUploads.set(metadata.id, existing);
        continue;
      }
      if (f.type !== 'text') continue;

      const msg = JSON.parse(f.data);
      if (msg.type === 'auth_challenge') {
        const hmac = computeAuthHmac(secret, msg.nonce, deviceId, msg.serverTs);
        sendText({
          type: 'auth_response',
          deviceId,
          deviceName,
          sdkInt,
          appVersion: '0.1.0',
          hmac,
        });
      } else if (msg.type === 'auth_ok') {
        authResolve({ sessionToken: msg.sessionToken });
      } else if (msg.type === 'auth_error') {
        authReject(new Error(`${msg.code}: ${msg.message}`));
      } else if (msg.type === 'cmd_request') {
        const uploadChunks = pendingUploads.get(msg.id);
        const uploadedBuffer = uploadChunks ? Buffer.concat(uploadChunks) : null;
        pendingUploads.delete(msg.id);
        await handler({ msg, uploadedBuffer, sendText, sendBinary });
      }
    }
  };

  socket.sock.on('data', (chunk) => {
    processChunk(chunk).catch((err) => {
      authReject(err);
      throw err;
    });
  });
  if (socket.head?.length) {
    await processChunk(socket.head);
  }

  const authResult = await authPromise;
  return {
    sessionToken: authResult.sessionToken,
    destroy: () => socket.sock.destroy(),
    close: () => {
      if (!socket.sock.destroyed) {
        socket.sock.write(encodeCloseFrame(1000, 'bye', { masked: true }));
        socket.sock.end();
      }
    },
  };
}

test('E2E daemon + HMAC auth + reconnect + CLI screenshot into ./screenshots_droidC/ + files + audio + stop', async (t) => {
  const workDir = await fs.mkdtemp(path.join(os.tmpdir(), 'droidpilot-e2e-'));
  const stateDir = path.join(workDir, '.state');
  const recordedCommands = [];
  const uploadedFiles = new Map();

  t.after(async () => {
    await fs.rm(workDir, { recursive: true, force: true });
  });

  const daemon = await startDaemonInstance({
    host: '127.0.0.1',
    port: 0,
    stateDir,
    heartbeatIntervalMs: 0,
  });

  t.after(async () => {
    await daemon.stop('test_cleanup');
  });

  // 1. Before device connects, commands return ERR_DEVICE_OFFLINE
  const offlineRes = await sendIpcCommand({ action: 'device_info', stateDir });
  assert.equal(offlineRes.ok, false);
  assert.equal(offlineRes.error.code, ERROR_CODES.ERR_DEVICE_OFFLINE);

  // Minimal valid 1x1 PNG bytes
  const fakePng = Buffer.from(
    '89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c4890000000d49444154789c6360606060000000050001a5f645400000000049454e44ae426082',
    'hex',
  );
  const fakeWavHeader = Buffer.from('524946462400000057415645666d7420100000000100010044ac000088580100020010006461746100000000', 'hex');

  const deviceHandler = async ({ msg, uploadedBuffer, sendText, sendBinary }) => {
    recordedCommands.push({ command: msg.command, params: msg.params });

    if (msg.command === 'screenshot') {
      const sha256 = crypto.createHash('sha256').update(fakePng).digest('hex');
      sendBinary(
        { id: msg.id, kind: 'screenshot', mime: 'image/png', chunkIndex: 0, totalChunks: 1, sha256 },
        fakePng,
      );
      sendText({
        type: 'cmd_response',
        id: msg.id,
        ok: true,
        data: {
          timestamp: '2026-11-27T18:05:01.420Z',
          screen: { width: 1080, height: 2400, densityDpi: 420, rotation: 0 },
          activePackage: 'com.android.settings',
          captureMethod: 'accessibility',
          hasBinary: true,
          totalChunks: 1,
          sha256,
          elements: [
            {
              index: 0,
              text: 'Network & internet',
              contentDesc: '',
              resourceId: 'android:id/title',
              className: 'android.widget.TextView',
              bounds: { left: 180, top: 420, right: 920, bottom: 510 },
              center: { x: 550, y: 465 },
              clickable: true,
              longClickable: false,
              editable: false,
              scrollable: false,
              checkable: false,
              checked: false,
              focused: false,
              enabled: true,
            },
          ],
        },
      });
      return;
    }

    if (msg.command === 'audio') {
      const sha256 = crypto.createHash('sha256').update(fakeWavHeader).digest('hex');
      sendBinary(
        { id: msg.id, kind: 'audio', mime: 'audio/wav', chunkIndex: 0, totalChunks: 1, sha256 },
        fakeWavHeader,
      );
      sendText({
        type: 'cmd_response',
        id: msg.id,
        ok: true,
        data: {
          durationSec: msg.params.durationSec,
          source: msg.params.source,
          sampleRate: 44100,
          drmOrOptOutWarning: false,
          hasBinary: true,
          totalChunks: 1,
          sha256,
        },
      });
      return;
    }

    if (msg.command === 'files.write') {
      uploadedFiles.set(msg.params.path, uploadedBuffer);
      sendText({
        type: 'cmd_response',
        id: msg.id,
        ok: true,
        data: { path: msg.params.path, bytesWritten: uploadedBuffer.length },
      });
      return;
    }

    if (msg.command === 'files.read') {
      const buf = uploadedFiles.get(msg.params.path) || Buffer.from('missing');
      const sha256 = crypto.createHash('sha256').update(buf).digest('hex');
      sendBinary(
        { id: msg.id, kind: 'file_download', mime: 'application/octet-stream', chunkIndex: 0, totalChunks: 1, sha256 },
        buf,
      );
      sendText({
        type: 'cmd_response',
        id: msg.id,
        ok: true,
        data: { path: msg.params.path, byteLength: buf.length, hasBinary: true, totalChunks: 1, sha256 },
      });
      return;
    }

    sendText({
      type: 'cmd_response',
      id: msg.id,
      ok: true,
      data: { executed: msg.command, params: msg.params },
    });
  };

  // 2. Pair mock Android client using smart connect URL
  const client1 = await connectMockAndroidClient(daemon.smartUrl, { handler: deviceHandler });
  assert.match(client1.sessionToken, /^[0-9a-f]{64}$/);

  // 3. Verify another device cannot reuse the consumed pairing code
  await assert.rejects(
    () => connectMockAndroidClient(daemon.smartUrl, { deviceId: 'rogue-device', handler: deviceHandler }),
    /ERR_AUTH_FAILED|Closed by server/,
  );

  // 4. Verify single-active-device lock rejects second device even if disconnected vs connected:
  // Reconnect the SAME device using sessionToken (simulating network drop & reconnect)
  client1.close();
  await new Promise((r) => setTimeout(r, 40));
  const client2 = await connectMockAndroidClient(daemon.smartUrl, {
    sessionTokenOverride: client1.sessionToken,
    handler: deviceHandler,
  });
  t.after(() => client2.close());

  const runCli = (args) =>
    execFileAsync(process.execPath, [CLI_BIN, ...args], {
      cwd: workDir,
      env: { ...process.env, DROIDPILOT_HOME: stateDir },
    });

  // 5. Run real CLI `screenshot --json` and verify default ./screenshots_droidC/ output
  const shotRun = await runCli(['screenshot', '--json']);
  const shotJson = JSON.parse(shotRun.stdout);
  assert.equal(shotJson.ok, true);
  assert.equal(shotJson.element_count, 1);
  assert.ok(shotJson.screenshot_path.startsWith(path.join(workDir, 'screenshots_droidC')));
  assert.ok(shotJson.ui_json_path.startsWith(path.join(workDir, 'screenshots_droidC')));

  const savedPng = await fs.readFile(shotJson.screenshot_path);
  assert.equal(Buffer.compare(savedPng, fakePng), 0);
  const savedUi = JSON.parse(await fs.readFile(shotJson.ui_json_path, 'utf8'));
  assert.equal(savedUi.activePackage, 'com.android.settings');
  assert.deepEqual(savedUi.elements[0].center, { x: 550, y: 465 });

  // ui-tree without --include-all omits includeAll so device safety toggle applies; --include-all forces true; --stdout skips file write
  const uiDefaultRun = await runCli(['ui-tree', '--stdout', '--json']);
  const uiDefaultJson = JSON.parse(uiDefaultRun.stdout);
  assert.equal(uiDefaultJson.ok, true);
  assert.equal(uiDefaultJson.ui_json_path, null);

  const uiAllRun = await runCli(['ui-tree', '--include-all', '--name', 'custom_ui', '--json']);
  const uiAllJson = JSON.parse(uiAllRun.stdout);
  assert.equal(uiAllJson.ok, true);
  assert.ok(uiAllJson.ui_json_path.endsWith(path.join('screenshots_droidC', 'custom_ui.json')));
  await fs.access(uiAllJson.ui_json_path);

  // 6. Run tap, pinch, gaming & advanced input commands, audio, files write/read, status
  const tapRun = await runCli(['tap', '--x', '550', '--y', '465', '--human', '--jitter', '4', '--json']);
  assert.equal(JSON.parse(tapRun.stdout).ok, true);

  const swipeRun = await runCli(['swipe', '--x1', '540', '--y1', '1500', '--x2', '540', '--y2', '600', '--human', '--curve', '-45', '--jitter', '5', '--json']);
  assert.equal(JSON.parse(swipeRun.stdout).ok, true);

  const pinchRun = await runCli(['pinch', '--x', '540', '--y', '1200', '--scale', '1.8', '--json']);
  assert.equal(JSON.parse(pinchRun.stdout).ok, true);

  const multiTapRun = await runCli(['multi-tap', '--point', '250,1700', '--point', '950,1800', '--stagger-ms', '15', '--human', '--json']);
  assert.equal(JSON.parse(multiTapRun.stdout).ok, true);

  const joystickRun = await runCli([
    'joystick',
    '--x', '240',
    '--y', '1800',
    '--angle', '90',
    '--distance', '150',
    '--move-ms', '120',
    '--hold-ms', '500',
    '--buttons', '[{"x":920,"y":1750,"atMs":150,"durationMs":60}]',
    '--json',
  ]);
  assert.equal(JSON.parse(joystickRun.stdout).ok, true);

  const twoFingerRun = await runCli(['two-finger-swipe', '--x1', '540', '--y1', '1400', '--x2', '540', '--y2', '700', '--spacing', '160', '--human', '--json']);
  assert.equal(JSON.parse(twoFingerRun.stdout).ok, true);

  const rotateRun = await runCli(['rotate', '--x', '540', '--y', '1200', '--angle', '-90', '--radius', '220', '--json']);
  assert.equal(JSON.parse(rotateRun.stdout).ok, true);

  const rapidTapRun = await runCli(['rapid-tap', '--x', '920', '--y', '1750', '--count', '4', '--interval-ms', '30', '--duration-ms', '25', '--jitter', '3', '--json']);
  assert.equal(JSON.parse(rapidTapRun.stdout).ok, true);

  const comboRun = await runCli([
    'combo',
    '--steps',
    '[{"type":"tap","x":200,"y":400},{"type":"wait","durationMs":50},{"type":"key","key":"DPAD_DOWN"}]',
    '--json',
  ]);
  assert.equal(JSON.parse(comboRun.stdout).ok, true);

  const segGestureRun = await runCli([
    'gesture',
    '--segments',
    '[{"strokes":[{"id":"s1","points":[[200,800],[400,800]],"durationMs":150,"smooth":true,"willContinue":true}]},{"strokes":[{"continuesFrom":"s1","points":[[400,800],[600,600]],"durationMs":150}]}]',
    '--json',
  ]);
  assert.equal(JSON.parse(segGestureRun.stdout).ok, true);

  const typeRun = await runCli(['type', '--text', 'gg wp', '--mode', 'step', '--delay-ms', '10', '--clear', '--submit', '--json']);
  assert.equal(JSON.parse(typeRun.stdout).ok, true);

  const dashTextRun = await runCli(['type', '--text', '-foo', '--json']);
  assert.equal(JSON.parse(dashTextRun.stdout).ok, true);

  const negJoyRun = await runCli(['joystick', '--x', '240', '--y', '1800', '--dx', '-120', '--dy', '-40', '--json']);
  assert.equal(JSON.parse(negJoyRun.stdout).ok, true);

  const keyRun = await runCli(['key', '--key', 'LOCK_SCREEN', '--json']);
  assert.equal(JSON.parse(keyRun.stdout).ok, true);

  const launchRun = await runCli(['launch', '--package', 'com.android.settings', '--json']);
  assert.equal(JSON.parse(launchRun.stdout).ok, true);

  const openUrlRun = await runCli(['open-url', '--url', 'https://example.com', '--json']);
  assert.equal(JSON.parse(openUrlRun.stdout).ok, true);

  const clipSetRun = await runCli(['clipboard', 'set', '--text', 'copied', '--json']);
  assert.equal(JSON.parse(clipSetRun.stdout).ok, true);

  const clipGetRun = await runCli(['clipboard', 'get', '--json']);
  assert.equal(JSON.parse(clipGetRun.stdout).ok, true);

  const devInfoRun = await runCli(['device-info', '--json']);
  assert.equal(JSON.parse(devInfoRun.stdout).ok, true);

  const filesLsRun = await runCli(['files', 'ls', '--json']);
  assert.equal(JSON.parse(filesLsRun.stdout).ok, true);

  const filesMkdirRun = await runCli(['files', 'mkdir', '--path', 'Docs/Sub', '--json']);
  assert.equal(JSON.parse(filesMkdirRun.stdout).ok, true);

  const audioRun = await runCli(['audio', '--duration', '2', '--json']);
  const audioJson = JSON.parse(audioRun.stdout);
  assert.equal(audioJson.ok, true);
  assert.ok(audioJson.audio_path.startsWith(path.join(workDir, 'audio_droidC')));
  assert.equal(Buffer.compare(await fs.readFile(audioJson.audio_path), fakeWavHeader), 0);

  const localUpload = path.join(workDir, 'sample.txt');
  await fs.writeFile(localUpload, 'hello from agent', 'utf8');
  const writeRun = await runCli(['files', 'write', '--in', localUpload, '--path', 'Docs/sample.txt', '--json']);
  assert.equal(JSON.parse(writeRun.stdout).ok, true);

  const readRun = await runCli(['files', 'read', '--path', 'Docs/sample.txt', '--json']);
  const readJson = JSON.parse(readRun.stdout);
  assert.equal(readJson.ok, true);
  assert.equal(await fs.readFile(readJson.local_path, 'utf8'), 'hello from agent');

  // Verify 0-byte files write and files read roundtrip
  const emptyLocal = path.join(workDir, 'empty.txt');
  await fs.writeFile(emptyLocal, Buffer.alloc(0));
  const emptyWrite = await runCli(['files', 'write', '--in', emptyLocal, '--path', 'Docs/empty.txt', '--json']);
  assert.equal(JSON.parse(emptyWrite.stdout).bytesWritten, 0);
  const emptyRead = await runCli(['files', 'read', '--path', 'Docs/empty.txt', '--json']);
  const emptyReadJson = JSON.parse(emptyRead.stdout);
  assert.equal(emptyReadJson.bytes, 0);
  assert.equal((await fs.readFile(emptyReadJson.local_path)).length, 0);

  // Verify unsafe remote path without --out is rejected
  await assert.rejects(
    () => runCli(['files', 'read', '--path', '..', '--json']),
    (err) => err.code === 2 && JSON.parse(err.stdout).error.code === ERROR_CODES.ERR_INVALID_PAYLOAD,
  );

  // Verify duplicate daemon startup in same stateDir is rejected while alive
  await assert.rejects(
    () => startDaemonInstance({ host: '127.0.0.1', port: 0, stateDir, heartbeatIntervalMs: 0 }),
    /already running/i,
  );

  // Verify HTTP /health with keep-alive does not stall daemon shutdown
  const healthUrl = `http://127.0.0.1:${daemon.wsAddress.port}/health`;
  const healthRes = await fetch(healthUrl);
  assert.equal(healthRes.status, 200);
  const healthJson = await healthRes.json();
  assert.equal(healthJson.connected, true);

  const statusRun = await runCli(['status', '--json']);
  const statusJson = JSON.parse(statusRun.stdout);
  assert.equal(statusJson.ok, true);
  assert.equal(statusJson.connectedDevice.deviceId, 'mock-pixel-9');

  // Verify commands received on device
  assert.equal(recordedCommands.some((c) => c.command === 'pinch' && c.params.scale === 1.8), true);
  assert.equal(recordedCommands.some((c) => c.command === 'swipe' && c.params.curve === -45 && c.params.human === true), true);
  assert.equal(recordedCommands.some((c) => c.command === 'multi_tap' && c.params.points.length === 2 && c.params.staggerMs === 15), true);
  assert.equal(recordedCommands.some((c) => c.command === 'joystick' && c.params.angle === 90 && c.params.buttons.length === 1), true);
  assert.equal(recordedCommands.some((c) => c.command === 'two_finger_swipe' && c.params.spacing === 160), true);
  assert.equal(recordedCommands.some((c) => c.command === 'rotate' && c.params.angle === -90), true);
  assert.equal(recordedCommands.some((c) => c.command === 'combo' && c.params.count === 4), true);
  assert.equal(recordedCommands.some((c) => c.command === 'combo' && Array.isArray(c.params.steps) && c.params.steps.length === 3), true);
  assert.equal(recordedCommands.some((c) => c.command === 'gesture' && Array.isArray(c.params.segments) && c.params.segments.length === 2), true);
  assert.equal(recordedCommands.some((c) => c.command === 'type' && c.params.mode === 'step' && c.params.delayMs === 10), true);
  assert.equal(recordedCommands.some((c) => c.command === 'type' && c.params.text === '-foo'), true);
  assert.equal(recordedCommands.some((c) => c.command === 'joystick' && c.params.dx === -120 && c.params.dy === -40), true);
  assert.equal(recordedCommands.some((c) => c.command === 'ui_tree' && c.params.includeAll === undefined), true);
  assert.equal(recordedCommands.some((c) => c.command === 'ui_tree' && c.params.includeAll === true), true);
  assert.equal(recordedCommands.some((c) => c.command === 'key' && c.params.key === 'LOCK_SCREEN'), true);
  assert.equal(recordedCommands.some((c) => c.command === 'launch' && c.params.packageName === 'com.android.settings'), true);
  assert.equal(recordedCommands.some((c) => c.command === 'open_url' && c.params.url === 'https://example.com'), true);
  assert.equal(recordedCommands.some((c) => c.command === 'clipboard' && c.params.action === 'set' && c.params.text === 'copied'), true);
  assert.equal(recordedCommands.some((c) => c.command === 'clipboard' && c.params.action === 'get'), true);
  assert.equal(recordedCommands.some((c) => c.command === 'device_info'), true);
  assert.equal(recordedCommands.some((c) => c.command === 'files.ls' && c.params.path === ''), true);
  assert.equal(recordedCommands.some((c) => c.command === 'files.mkdir' && c.params.path === 'Docs/Sub'), true);

  // 7. Stop daemon via CLI
  const stopRun = await runCli(['stop', '--json']);
  assert.equal(JSON.parse(stopRun.stdout).stopping, true);
  await daemon.waitUntilStopped();
});

test('returns ERR_DAEMON_NOT_RUNNING and cleans stale daemon.json when PID is dead', async () => {
  const staleState = await fs.mkdtemp(path.join(os.tmpdir(), 'droidpilot-stale-'));
  try {
    const stateFile = path.join(staleState, 'daemon.json');
    await fs.writeFile(
      stateFile,
      JSON.stringify({ pid: 999999, ipcTcpPort: 59999, ipcToken: 'dead' }),
    );
    const res = await sendIpcCommand({ action: 'daemon.status', stateDir: staleState });
    assert.equal(res.ok, false);
    assert.equal(res.error.code, ERROR_CODES.ERR_DAEMON_NOT_RUNNING);
    await assert.rejects(() => fs.access(stateFile));
  } finally {
    await fs.rm(staleState, { recursive: true, force: true });
  }
});

test('returns ERR_DAEMON_NOT_RUNNING when daemon is absent', async () => {
  const emptyState = await fs.mkdtemp(path.join(os.tmpdir(), 'droidpilot-nod-'));
  try {
    const res = await sendIpcCommand({ action: 'daemon.status', stateDir: emptyState });
    assert.equal(res.ok, false);
    assert.equal(res.error.code, ERROR_CODES.ERR_DAEMON_NOT_RUNNING);
  } finally {
    await fs.rm(emptyState, { recursive: true, force: true });
  }
});

test('fails pending commands immediately on abrupt disconnect and ignores out-of-range binary chunks', async (t) => {
  const workDir = await fs.mkdtemp(path.join(os.tmpdir(), 'droidpilot-abrupt-'));
  const stateDir = path.join(workDir, '.state');
  t.after(async () => {
    await fs.rm(workDir, { recursive: true, force: true });
  });

  const daemon = await startDaemonInstance({
    host: '127.0.0.1',
    port: 0,
    stateDir,
    heartbeatIntervalMs: 0,
  });
  t.after(async () => {
    await daemon.stop('test_cleanup');
  });

  let clientRef;
  clientRef = await connectMockAndroidClient(daemon.smartUrl, {
    handler: async ({ msg, sendBinary }) => {
      if (msg.command === 'screenshot') {
        // Send invalid out-of-range chunkIndex (99 of 1) then abruptly destroy socket
        sendBinary({ id: msg.id, kind: 'screenshot', mime: 'image/png', chunkIndex: 99, totalChunks: 1 }, Buffer.from('bad'));
        setTimeout(() => clientRef.destroy(), 20);
      }
    },
  });

  const res = await daemon.wsServer.sendCommand('screenshot', { includeUi: false, method: 'auto' }, { timeoutMs: 5000 });
  assert.equal(res.ok, false);
  assert.equal(res.error.code, ERROR_CODES.ERR_DEVICE_OFFLINE);
});

test('auto-scales IPC timeout for long joystick/combo/step-type durations and serializes state file writes', async (t) => {
  const workDir = await fs.mkdtemp(path.join(os.tmpdir(), 'droidpilot-timeout-'));
  const stateDir = path.join(workDir, '.state');
  t.after(async () => {
    await fs.rm(workDir, { recursive: true, force: true });
  });

  const daemon = await startDaemonInstance({
    host: '127.0.0.1',
    port: 0,
    stateDir,
    heartbeatIntervalMs: 0,
  });
  t.after(async () => {
    await daemon.stop('test_cleanup');
  });

  // Trigger rapid concurrent writeStateFile() calls and verify state file stays valid JSON
  await Promise.all([
    daemon.ipcServer.writeStateFile(),
    daemon.ipcServer.writeStateFile(),
    daemon.ipcServer.writeStateFile(),
  ]);
  const stateRaw = JSON.parse(await fs.readFile(path.join(stateDir, 'daemon.json'), 'utf8'));
  assert.equal(stateRaw.pid, process.pid);

  // Spy on wsServer.sendCommand to verify auto-calculated timeoutMs exceeds long command durations
  const observedTimeouts = [];
  const origSend = daemon.wsServer.sendCommand.bind(daemon.wsServer);
  daemon.wsServer.sendCommand = async (command, params, options) => {
    observedTimeouts.push({ command, timeoutMs: options?.timeoutMs });
    return { ok: true, data: { mocked: true } };
  };
  t.after(() => {
    daemon.wsServer.sendCommand = origSend;
  });

  const runCli = (args) =>
    execFileAsync(process.execPath, [CLI_BIN, ...args], {
      cwd: workDir,
      env: { ...process.env, DROIDPILOT_HOME: stateDir },
    });

  // 55s hold + 5s move = 60,000ms -> timeoutMs must be >= 70,000ms
  await runCli(['joystick', '--x', '240', '--y', '1800', '--dx', '100', '--dy', '0', '--move-ms', '5000', '--hold-ms', '55000', '--json']);
  // 20 chars * (1000ms + 25ms) = 20,500ms -> timeoutMs must be >= 30,500ms
  await runCli(['type', '--text', 'abcdefghijklmnopqrst', '--mode', 'step', '--delay-ms', '1000', '--json']);
  // 500ms * 50 taps + 49 * 500ms = 49,500ms -> timeoutMs must be >= 59,500ms
  await runCli(['rapid-tap', '--x', '500', '--y', '500', '--count', '50', '--duration-ms', '500', '--interval-ms', '500', '--json']);

  assert.equal(observedTimeouts[0].command, 'joystick');
  assert.ok(observedTimeouts[0].timeoutMs >= 70_000, `Expected >=70000ms, got ${observedTimeouts[0].timeoutMs}`);
  assert.equal(observedTimeouts[1].command, 'type');
  assert.ok(observedTimeouts[1].timeoutMs >= 30_500, `Expected >=30500ms, got ${observedTimeouts[1].timeoutMs}`);
  assert.equal(observedTimeouts[2].command, 'combo');
  assert.ok(observedTimeouts[2].timeoutMs >= 59_500, `Expected >=59500ms, got ${observedTimeouts[2].timeoutMs}`);
});
