#!/usr/bin/env node

import { VERSION } from '../src/config.js';
import { runAudioCommand, runScreenshotCommand, runUiTreeCommand } from '../src/commands/capture.js';
import {
  runBrowserCommand,
  runClipboardCommand,
  runDeviceInfoCommand,
  runDevicesCommand,
  runLaunchCommand,
  runOpenUrlCommand,
  runPairCommand,
  runShellCommand,
  runStatusCommand,
  runStopCommand,
  runWindowsCommand,
} from '../src/commands/device.js';
import { runFilesCommand } from '../src/commands/files.js';
import {
  runClickCommand,
  runComboCommand,
  runGestureCommand,
  runJoystickCommand,
  runKeyCommand,
  runMoveCommand,
  runMultiTapCommand,
  runPinchCommand,
  runRotateCommand,
  runScrollCommand,
  runSwipeCommand,
  runTapCommand,
  runTwoFingerSwipeCommand,
  runTypeCommand,
} from '../src/commands/input.js';
import { runServeCommand } from '../src/commands/serve.js';
import { ERROR_CODES, ProtocolError } from '../src/protocol/schema.js';

const MAIN_HELP = `OmniPilot CLI v${VERSION} (omnipilot / omnic)
Zero-dependency cross-platform remote automation bridge (Android, Windows, Linux, macOS, Browser).

Usage: omnipilot <command> [options]

Daemon & Multi-Device:
  serve              Start WebSocket + local IPC multi-device daemon
  pair               Issue a new single-use pairing URL for another device
  devices            List all connected Android/Windows/Linux/macOS/Browser targets
  status             Show daemon status, connected devices, and latency
  stop               Gracefully shut down running daemon

Capture & Inspection:
  screenshot         Save screen PNG + paired UI coordinate map to ./screenshots_omniC/
  ui-tree            Dump Accessibility / UI Automation tree with bounds and centers
  audio              Record internal system playback audio (or mic) to ./audio_omniC/

Pointer, Touch & Gaming Input:
  tap                Tap/left-click at (x, y) (supports --human, --jitter)
  click              Mouse/pointer click (--button left|right|middle, --clicks 1..5)
  move               Smooth Bezier pointer movement (--x --y | --waypoints)
  scroll             Scroll wheel / viewport (--direction up|down|left|right | --dx --dy)
  long-press         Long-press at (x, y) (supports --human, --jitter)
  swipe              Swipe/drag between (x1, y1) and (x2, y2) (--human, --curve, --hold-start-ms, --hold-end-ms)
  drag               Drag & drop alias for swipe with precision start/end holds
  pinch              2-finger pinch/zoom centered at (x, y) (--human)
  gesture            Multi-stroke / chained multi-segment gesture JSON (--strokes | --segments)
  multi-tap          Simultaneous 2..10 finger taps (--points | --point)
  joystick           Virtual thumbstick move + hold with concurrent action buttons
  two-finger-swipe   Parallel 2-finger swipe for camera/map/system gestures
  rotate             2-finger simultaneous rotational arc around (x, y)
  combo              Choreographed input sequence or burst (--steps | --x --y --count, --repeat 1..20)
  rapid-tap          High-speed burst tap/click shorthand
  type               Type text into focused input (--mode auto|paste|step, --delay-ms, --human)
  key                Send keyboard key or combo (HOME, BACK, UP, F5, CTRL+W, ALT+TAB, ...)
  hotkey             Send keyboard combination shorthand (--keys CTRL+SHIFT+T)

Apps, Windows, Browser, Shell & Files:
  launch             Launch app by package, component, or desktop app name/path
  open-url           Open URL via OS default handler
  windows            List or focus desktop windows or browser tabs (list | focus)
  browser            Control browser tabs, navigation, and gated page eval
  clipboard          Get or set device clipboard
  device-info        Show device hardware, OS, battery, and capabilities
  files              List, read, write, or mkdir on granted device storage
  shell              Execute command on desktop agent (requires --allow-shell on agent)

Global Flags:
  --target <dev>     Target device ID, platform (android|windows|linux|macos|browser), or name
  --json             Structured JSON output
  --timeout <ms>     Request timeout in milliseconds (default: 15000)
  -v, --version      Print CLI version
  -h, --help         Show help (works per command, e.g. "omnic joystick --help")
`;

const COMMANDS = {
  serve: (args) => runServeCommand(args),
  pair: (args) => runPairCommand(args),
  devices: (args) => runDevicesCommand(args),
  status: (args) => runStatusCommand(args),
  stop: (args) => runStopCommand(args),
  screenshot: (args) => runScreenshotCommand(args),
  'ui-tree': (args) => runUiTreeCommand(args),
  audio: (args) => runAudioCommand(args),
  tap: (args) => runTapCommand(args, { isLongPress: false }),
  click: (args) => runClickCommand(args),
  move: (args) => runMoveCommand(args),
  scroll: (args) => runScrollCommand(args),
  'long-press': (args) => runTapCommand(args, { isLongPress: true }),
  swipe: (args) => runSwipeCommand(args, { isDrag: false }),
  drag: (args) => runSwipeCommand(args, { isDrag: true }),
  pinch: (args) => runPinchCommand(args),
  gesture: (args) => runGestureCommand(args),
  'multi-tap': (args) => runMultiTapCommand(args),
  joystick: (args) => runJoystickCommand(args),
  'two-finger-swipe': (args) => runTwoFingerSwipeCommand(args),
  rotate: (args) => runRotateCommand(args),
  combo: (args) => runComboCommand(args, { isRapidTap: false }),
  'rapid-tap': (args) => runComboCommand(args, { isRapidTap: true }),
  type: (args) => runTypeCommand(args),
  key: (args) => runKeyCommand(args, { isHotkey: false }),
  hotkey: (args) => runKeyCommand(args, { isHotkey: true }),
  launch: (args) => runLaunchCommand(args),
  'open-url': (args) => runOpenUrlCommand(args),
  windows: (args) => runWindowsCommand(args),
  browser: (args) => runBrowserCommand(args),
  clipboard: (args) => runClipboardCommand(args),
  'device-info': (args) => runDeviceInfoCommand(args),
  files: (args) => runFilesCommand(args),
  shell: (args) => runShellCommand(args),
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
    throw new ProtocolError(ERROR_CODES.ERR_UNKNOWN_COMMAND, `Unknown command "${cmd}". Run "omnipilot --help" for usage.`);
  }

  await handler(rest);
}

function wantsJsonFlag(argv) {
  const valueFlags = new Set([
    '--host', '--port', '--public-url', '--out-dir', '--idle-timeout', '--timeout', '--target',
    '--name', '--method', '--duration', '--source', '--x', '--y', '--x1', '--y1',
    '--x2', '--y2', '--scale', '--spread', '--strokes', '--segments', '--text', '--key', '--keys',
    '--action', '--repeat', '--button', '--clicks', '--direction', '--amount',
    '--package', '--component', '--app', '--args', '--url', '--path', '--out', '--in',
    '--id', '--title', '--pid', '--cmd', '--cwd', '--shell',
    '--jitter', '--curve', '--points', '--point', '--stagger-ms', '--hold-start-ms', '--hold-end-ms',
    '--angle', '--distance', '--dx', '--dy', '--waypoints', '--move-ms', '--hold-ms', '--buttons',
    '--spacing', '--radius', '--start-angle', '--count', '--interval-ms', '--duration-ms',
    '--steps', '--mode', '--delay-ms', '--tab-id', '--script',
  ]);
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--') break;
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
