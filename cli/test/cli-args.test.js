import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { promisify } from 'node:util';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { VERSION } from '../src/config.js';
import { buildSmartConnectUrl } from '../src/commands/helpers.js';
import { ERROR_CODES } from '../src/protocol/schema.js';

const execFileAsync = promisify(execFile);
const CLI_BIN = fileURLToPath(new URL('../bin/droidpilot.js', import.meta.url));

async function runCli(args, env = {}) {
  try {
    const res = await execFileAsync(process.execPath, [CLI_BIN, ...args], {
      env: { ...process.env, ...env },
    });
    return { code: 0, stdout: res.stdout, stderr: res.stderr };
  } catch (err) {
    return { code: err.code ?? 1, stdout: err.stdout ?? '', stderr: err.stderr ?? '' };
  }
}

test('prints --help and --version cleanly', async () => {
  const help = await runCli(['--help']);
  assert.equal(help.code, 0);
  assert.match(help.stdout, /DroidPilot CLI/);
  assert.match(help.stdout, /screenshot/);
  assert.match(help.stdout, /pinch/);

  const ver = await runCli(['--version']);
  assert.equal(ver.code, 0);
  assert.equal(ver.stdout.trim(), VERSION);

  const shotHelp = await runCli(['screenshot', '--help']);
  assert.equal(shotHelp.code, 0);
  assert.match(shotHelp.stdout, /--out-dir/);
});

test('buildSmartConnectUrl formats localhost, 0.0.0.0, and wss:// public-url correctly', () => {
  assert.equal(
    buildSmartConnectUrl({ host: '127.0.0.1', port: 8765, pairingCode: 'K9M4-P2X7' }),
    'ws://127.0.0.1:8765/?code=K9M4-P2X7',
  );
  assert.equal(
    buildSmartConnectUrl({ host: '0.0.0.0', port: 8765, pairingCode: 'K9M4-P2X7' }),
    'ws://127.0.0.1:8765/?code=K9M4-P2X7',
  );
  assert.equal(
    buildSmartConnectUrl({ host: '127.0.0.1', port: 8765, publicUrl: 'wss://pilot.example.com', pairingCode: 'K9M4-P2X7' }),
    'wss://pilot.example.com/?code=K9M4-P2X7',
  );
});

test('validates CLI arguments and emits structured --json errors', async () => {
  const missingX = await runCli(['tap', '--y', '100', '--json']);
  assert.equal(missingX.code, 2);
  const parsed1 = JSON.parse(missingX.stdout);
  assert.equal(parsed1.ok, false);
  assert.equal(parsed1.error.code, ERROR_CODES.ERR_INVALID_PAYLOAD);

  const badScale = await runCli(['pinch', '--x', '500', '--y', '500', '--scale', '-1', '--json']);
  assert.equal(badScale.code, 2);
  assert.equal(JSON.parse(badScale.stdout).error.code, ERROR_CODES.ERR_INVALID_PAYLOAD);

  const badKey = await runCli(['key', '--key', 'BOGUS', '--json']);
  assert.equal(badKey.code, 2);
  assert.equal(JSON.parse(badKey.stdout).error.code, ERROR_CODES.ERR_INVALID_PAYLOAD);

  const unknownCmd = await runCli(['not-a-cmd', '--json']);
  assert.equal(unknownCmd.code, 2);
  assert.equal(JSON.parse(unknownCmd.stdout).error.code, ERROR_CODES.ERR_UNKNOWN_COMMAND);

  const emptyHome = await fs.mkdtemp(path.join(os.tmpdir(), 'dp-args-'));
  try {
    const noDaemon = await runCli(['status', '--json'], { DROIDPILOT_HOME: emptyHome });
    assert.equal(noDaemon.code, 1);
    assert.equal(JSON.parse(noDaemon.stdout).error.code, ERROR_CODES.ERR_DAEMON_NOT_RUNNING);
  } finally {
    await fs.rm(emptyHome, { recursive: true, force: true });
  }
});
