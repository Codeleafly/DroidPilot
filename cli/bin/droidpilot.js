#!/usr/bin/env node

import { VERSION } from '../src/config.js';
import { runAudioCommand, runScreenshotCommand, runUiTreeCommand } from '../src/commands/capture.js';
import {
  runClipboardCommand,
  runDeviceInfoCommand,
  runLaunchCommand,
  runOpenUrlCommand,
  runStatusCommand,
  runStopCommand,
} from '../src/commands/device.js';
import { runFilesCommand } from '../src/commands/files.js';
import {
  runGestureCommand,
  runKeyCommand,
  runPinchCommand,
  runSwipeCommand,
  runTapCommand,
  runTypeCommand,
} from '../src/commands/input.js';
import { runServeCommand } from '../src/commands/serve.js';
import { ERROR_CODES, ProtocolError } from '../src/protocol/schema.js';

const MAIN_HELP = `DroidPilot CLI v${VERSION} (droidpilot / droidc)
Zero-dependency remote Android automation bridge for AI agents and developers.

Usage: droidpilot <command> [options]

Daemon & Session:
  serve         Start WebSocket + local IPC daemon and print pairing URL
  status        Show daemon status, connected device, and latency
  stop          Gracefully shut down running daemon

Capture & Inspection:
  screenshot    Save screen PNG + paired UI coordinate map to ./screenshots_droidC/
  ui-tree       Dump Accessibility UI tree with bounds and centers
  audio         Record internal playback audio (or mic) to ./audio_droidC/

Gestures & Input:
  tap           Tap exact (x, y) coordinates
  long-press    Long-press at (x, y)
  swipe         Swipe between (x1, y1) and (x2, y2)
  pinch         2-finger pinch/zoom centered at (x, y)
  gesture       Multi-stroke custom gesture JSON
  type          Type text into focused input field
  key           Trigger global Android action (HOME, BACK, RECENTS, ENTER, ...)

Device & Files:
  launch        Launch app by package or component
  open-url      Open URL via Android ACTION_VIEW
  clipboard     Get or set device clipboard
  device-info   Show device hardware, SDK, battery, and permissions
  files         List, read, write, or mkdir on granted device storage

Global Flags:
  --json        Structured JSON output
  --timeout     Request timeout in milliseconds (default: 15000)
  -v, --version Print CLI version
  -h, --help    Show help (works per command, e.g. "droidc screenshot --help")
`;

const COMMANDS = {
  serve: (args) => runServeCommand(args),
  status: (args) => runStatusCommand(args),
  stop: (args) => runStopCommand(args),
  screenshot: (args) => runScreenshotCommand(args),
  'ui-tree': (args) => runUiTreeCommand(args),
  audio: (args) => runAudioCommand(args),
  tap: (args) => runTapCommand(args, { isLongPress: false }),
  'long-press': (args) => runTapCommand(args, { isLongPress: true }),
  swipe: (args) => runSwipeCommand(args),
  pinch: (args) => runPinchCommand(args),
  gesture: (args) => runGestureCommand(args),
  type: (args) => runTypeCommand(args),
  key: (args) => runKeyCommand(args),
  launch: (args) => runLaunchCommand(args),
  'open-url': (args) => runOpenUrlCommand(args),
  clipboard: (args) => runClipboardCommand(args),
  'device-info': (args) => runDeviceInfoCommand(args),
  files: (args) => runFilesCommand(args),
};

async function main() {
  const argv = process.argv.slice(2);
  if (argv.length === 0 || argv[0] === '--help' || argv[0] === '-h') {
    process.stdout.write(MAIN_HELP);
    return;
  }
  if (argv[0] === '--version' || argv[0] === '-v') {
    process.stdout.write(`${VERSION}\n`);
    return;
  }

  const [cmd, ...rest] = argv;
  const handler = COMMANDS[cmd];
  if (!handler) {
    throw new ProtocolError(ERROR_CODES.ERR_UNKNOWN_COMMAND, `Unknown command "${cmd}". Run "droidpilot --help" for usage.`);
  }

  await handler(rest);
}

function wantsJsonFlag(argv) {
  const valueFlags = new Set([
    '--host', '--port', '--public-url', '--out-dir', '--idle-timeout', '--timeout',
    '--name', '--method', '--duration', '--source', '--x', '--y', '--x1', '--y1',
    '--x2', '--y2', '--scale', '--spread', '--strokes', '--text', '--key',
    '--package', '--component', '--url', '--path', '--out', '--in',
  ]);
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--json') return true;
    if (valueFlags.has(arg)) {
      i += 1;
    }
  }
  return false;
}

main().catch((err) => {
  const wantJson = wantsJsonFlag(process.argv.slice(2));
  const code = err instanceof ProtocolError ? err.code : ERROR_CODES.ERR_INTERNAL;
  const message = err?.message || String(err);

  if (wantJson) {
    process.stdout.write(`${JSON.stringify({ ok: false, error: { code, message } }, null, 2)}\n`);
  } else {
    process.stderr.write(`Error [${code}]: ${message}\n`);
  }
  process.exitCode = code === ERROR_CODES.ERR_INVALID_PAYLOAD || code === ERROR_CODES.ERR_UNKNOWN_COMMAND ? 2 : 1;
});
