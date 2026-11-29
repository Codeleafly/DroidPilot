# OmniPilot

**Zero-dependency cross-platform remote automation bridge for AI coding agents and developers across Android, Windows, Linux, and macOS.**

OmniPilot separates **eyes and hands** from agent reasoning:
- **`cli/` (`omnipilot` / `omnic`)**: Pure Node.js ESM CLI (`v1.0.0`) with **zero external npm dependencies**, hosting a multi-device RFC 6455 WebSocket server (`serve`), single-use pairing URL generation (`pair`), HMAC-SHA256 challenge-response authentication, local IPC (`~/.omnipilot`), and one-shot flag commands.
- **`desktop/` (`omnipilot-agent`)**: Zero-dependency Go (`1.24`) companion agent for **Windows**, **Linux**, and **macOS** sharing a pure-stdlib WebSocket/HMAC/binary core with native screen capture, UI tree inspection, mouse/keyboard/touch automation, audio recording, root-jailed file transfer, window management, native approval dialogs, and gated shell execution.
- **`android/` (`dev.omnipilot.app`)**: Kotlin + Jetpack Compose Material 3 companion app powered by Android `AccessibilityService` (UI hierarchy coordinates, multi-touch gestures, Android 11+ screenshots), optional `OmniPilotImeService` (`InputMethodService` for full hardware-equivalent `CTRL+W` / `ALT+TAB` / `F1..F24` combos & reliable text input), `MediaProjection` + `AudioPlaybackCapture` (fallback screenshots & internal WAV audio capture), and flavor-isolated file access (`github` vs `play`).

---

## Architecture

```text
AI Agent / Terminal ──(CLI flags + --target)──► omnic (IPC client)
                                                     │
                                              Unix domain socket
                                             (~/.omnipilot/ipc.sock)
                                                     │
   ┌─────────────────────────────────────────────────▼────────────────────────────────────────────────┐
   │  omnic serve (Multi-Device RFC 6455 WS Server + HMAC Auth + Router, up to 32 connected devices)   │
   └───────────┬─────────────────────────────────────┬────────────────────────────────────┬───────────┘
               │ (ws:// or wss://)                   │ (ws:// or wss://)                  │ (ws:// or wss://)
               ▼                                     ▼                                    ▼
      Android App (APK/AAB)             Windows / Linux Agent (Go)               macOS Agent (Go + CGo)
  - AccessibilityService + IME       - Win32 SendInput/UIA/WASAPI/GDI          - CGEvent / AXUIElement
  - MediaProjection + Audio          - X11/Wayland xdotool/ydotool/AT-SPI2     - screencapture / AudioQueue
  - github (All Files) / play (SAF)  - Root-jailed files + gated shell         - Root-jailed files + gated shell
```

---

## Quickstart

### 1. Install the CLI Globally (Node.js >= 20)

Works natively on Termux, Linux, macOS, Windows, and VPS hosts with zero external npm dependencies.

**From a cloned repository:**

```bash
npm install -g ./cli
```

**Or directly from a GitHub Release CLI archive** (`omnipilot-cli-v*.tar.gz`):

```bash
npm install -g ./omnipilot-cli-v1.0.0.tar.gz
```

*(Note: `npm link` inside `cli/` also works for local development. On Termux, `#!/usr/bin/env node` works out of the box via `termux-exec`; if running an older Termux environment without `termux-exec` after a tarball install, run `termux-fix-shebang "$(command -v omnipilot)"`.)*

Verify `omnipilot` and `omnic` work globally from any directory (e.g., `$HOME`):

```bash
cd ~
command -v omnipilot omnic
omnipilot --version
omnic --help
```

### 2. Start the Multi-Device Daemon (`serve`)

Local testing on the same host (or Termux + Android app):

```bash
omnic serve
```

Example output:

```text
OmniPilot WebSocket server listening on 127.0.0.1:8765
Connect URL (paste into OmniPilot Android/Desktop agent):
  ws://127.0.0.1:8765/?code=K9M4-P2X7
Run "omnipilot pair" to issue additional single-use device pairing URLs.
Press Ctrl+C or run "omnipilot stop" to shut down.
```

Background daemon mode:

```bash
omnic serve --daemon --idle-timeout 3600
```

To pair additional devices while `serve` is running:

```bash
omnic pair
omnic devices
```

When more than one device is connected, target commands with `--target <deviceId|platform|name>` (e.g., `--target android`, `--target windows`, `--target linux`, `--target macos`, or a device ID / name substring).

### 3. Connect Companion Agents

#### Android (`dev.omnipilot.app`)
Open **OmniPilot** on your Android device, paste the smart URL, tap **Connect**, and grant the permissions you need:
- **Accessibility Service** (*OmniPilot Automation Bridge*, required for UI trees, tapping, swiping, multi-touch pinch, and Android 11+ screenshots)
- **Screen & Internal Audio** (`MediaProjection`, optional on Android 11+ unless using `--method projection` or recording internal playback audio)
- **File Access** (optional unless using `files` subcommands; All Files in `github` flavor or SAF folder picker in `play` flavor)
- **Persistent Notification** (on-device Pause/Resume & Disconnect kill-switch)
- **OmniPilot Keyboard (Optional IME)** — enable & select *OmniPilot Keyboard* for full modifier combos (`CTRL+W`, `CTRL+SHIFT+T`, `ALT+TAB`, `F1..F24`, `down`/`up` key holds) and direct `InputConnection` typing across WhatsApp, Chrome, WebViews, Compose fields, and games. Without the IME selected, `key` falls back to Accessibility global actions, media keys, `ENTER`/`ESCAPE`/`TAB`/`DPAD_*`/arrow keys, and `CTRL+A`/`CTRL+C`/`CTRL+V`/`CTRL+X` (press only).

#### Desktop (`omnipilot-agent` on Windows, Linux, and macOS)
Download a prebuilt binary from GitHub Releases (`omnipilot-agent-<os>-<arch>`) or build from `desktop/`:

```bash
# Windows / Linux (pure Go, CGO_ENABLED=0)
cd desktop && go build -o omnipilot-agent ./cmd/omnipilot-agent

# macOS (requires CGo + Apple ApplicationServices/CoreGraphics/CoreFoundation/AudioToolbox)
cd desktop && CGO_ENABLED=1 go build -o omnipilot-agent ./cmd/omnipilot-agent
```

Connect to the daemon:

```bash
# Over TLS wss:// (recommended)
omnipilot-agent --url "wss://pilot.yourdomain.com/?code=K9M4-P2X7"

# Local or direct ws:// testing (requires explicit --allow-insecure-ws)
omnipilot-agent --url "ws://127.0.0.1:8765/?code=K9M4-P2X7" --allow-insecure-ws

# Opt-in to remote shell execution (protected by native OS approval prompt unless --confirm-sensitive=false)
omnipilot-agent --url "wss://pilot.yourdomain.com/?code=K9M4-P2X7" --allow-shell
```

**Desktop Agent Flags:**
- `--url <url>` (or positional first argument): Smart connect URL from `omnipilot serve` or `omnipilot pair`
- `--allow-insecure-ws`: Allow cleartext `ws://` connections (default `false`)
- `--allow-shell`: Enable remote `shell` command execution (default `false`)
- `--confirm-sensitive`: Require native OS approval dialog (`MessageBoxW` on Windows, `zenity`/`kdialog`/`yad` on Linux, `osascript` on macOS) before `files.write` and `shell` (default `true`)
- `--include-all`: Include non-interactive container nodes in UI tree dumps (default `false`)
- `--root-dir <path>`: Root directory accessible to `files` commands (default: user home directory)
- `--name <name>`: Custom device display name (default: system hostname)
- `--state-dir <path>`: Directory to persist `agent_device_id` (default: `~/.omnipilot`)
- `--version`: Print agent version (`omnipilot-agent v1.0.0 (<platform>)`) and exit

**Desktop Safety Controls:**
- Interactive terminal kill-switch (all desktop platforms): type `p` + Enter to Pause/Resume, `q` + Enter (or `Ctrl+C` / `SIGTERM`) to Disconnect.
- Global OS hotkeys (Windows `RegisterHotKey` and macOS `CGEventTap`): `Ctrl+Alt+P` to Pause/Resume, `Ctrl+Alt+Q` to Disconnect.

**Desktop OS Prerequisites & Permissions:**
- **Windows**: Works out of the box via built-in Win32/COM DLLs (Per-Monitor DPI v2 aware, GDI PNG capture, UI Automation + `EnumChildWindows` fallback, `SendInput`, `InjectTouchInput` with `Ctrl+Wheel` pinch fallback, WASAPI loopback & `waveIn` mic audio).
- **Linux (X11 & Wayland)**: Uses external standard desktop utilities when installed — X11 input/windows/clipboard (`xdotool`, `wmctrl`, `xwininfo`, `xprop`, `xclip`/`xsel`), Wayland input/compositors (`ydotool`/`wtype`, `swaymsg`/`hyprctl`, `wl-copy`/`wl-paste`), screenshots (`grim`, `scrot`, `import`, `maim`, `gnome-screenshot`, `spectacle`), AT-SPI2 UI tree via `gdbus`, audio (`parec`+`pactl`, `pw-record`, `arecord`, `ffmpeg`), and dialogs (`zenity`, `kdialog`, `yad`).
- **macOS**: Grant **Accessibility** (for `CGEvent` input, `AXUIElement` UI trees/window focus, and `CGEventTap` hotkeys), **Screen Recording** (for `/usr/sbin/screencapture`), and **Microphone** (for CoreAudio `AudioQueue` mic capture). Internal playback audio (`--source internal`) on macOS requires a virtual loopback audio device (such as BlackHole, Soundflower, or Loopback) alongside `ffmpeg`.

---

## VPS & Reverse Proxy Setup (`wss://`)

For remote control across networks, run `omnic serve` bound to localhost behind a TLS reverse proxy and pass `--public-url`:

```bash
omnic serve --host 127.0.0.1 --port 8765 --public-url wss://pilot.yourdomain.com
```

### Caddy Example (`Caddyfile`)

```caddyfile
pilot.yourdomain.com {
    reverse_proxy 127.0.0.1:8765
}
```

### Nginx Example

```nginx
server {
    listen 443 ssl http2;
    server_name pilot.yourdomain.com;

    ssl_certificate     /etc/letsencrypt/live/pilot.yourdomain.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/pilot.yourdomain.com/privkey.pem;

    location / {
        proxy_pass http://127.0.0.1:8765;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_set_header Host $host;
        proxy_read_timeout 3600s;
    }
}
```

> **Direct IP `ws://` testing:** If testing over plain `ws://<VPS_IP>:8765`, run `omnic serve --host 0.0.0.0 --port 8765 --public-url ws://<VPS_IP>:8765` and explicitly enable **"Allow insecure ws://"** in the OmniPilot Android app or pass `--allow-insecure-ws` to `omnipilot-agent`. Always prefer `wss://` in production.

---

## CLI Command Reference

All action commands accept `--target <id|platform|name>` (for multi-device routing), `--json` for structured machine output, and `--timeout <ms>` (default `15000`; `30000` for `files read`, `files write`, and `shell`; `audio` and long gestures auto-scale above `15000`).

### Daemon & Multi-Device
- `omnic serve [--host 127.0.0.1] [--port 8765] [--public-url <url>] [--out-dir ./screenshots_omniC] [--daemon] [--idle-timeout <sec>] [--json]`
- `omnic pair [--timeout <ms>] [--json]`
- `omnic devices [--timeout <ms>] [--json]`
- `omnic status [--timeout <ms>] [--json]`
- `omnic stop [--timeout <ms>] [--json]`

### Capture & UI Inspection
- `omnic screenshot [--target <dev>] [--out-dir ./screenshots_omniC] [--name <prefix>] [--no-ui] [--method auto|accessibility|projection|desktop] [--json]`
- `omnic ui-tree [--target <dev>] [--out-dir ./screenshots_omniC] [--name <prefix>] [--stdout] [--include-all] [--json]`
- `omnic audio [--target <dev>] [--duration <1..60>] [--source internal|mic] [--out-dir ./audio_omniC] [--name <prefix>] [--json]`

### Pointer, Touch, Mouse & Gaming Input
- `omnic tap --x <int> --y <int> [--duration 50] [--human] [--jitter <0..200>] [--target <dev>] [--json]`
- `omnic click --x <int> --y <int> [--button left|right|middle] [--clicks <1..5>] [--duration 50] [--human] [--jitter <0..200>] [--target <dev>] [--json]`
- `omnic move (--x <int> --y <int> | --waypoints '[[x,y],...]') [--duration 250] [--curve <-2000..2000>] [--human] [--jitter <0..200>] [--target <dev>] [--json]`
- `omnic scroll [--x <int> --y <int>] (--direction up|down|left|right [--amount <1..100>] | --dx <-100..100> --dy <-100..100>) [--duration 200] [--human] [--target <dev>] [--json]`
- `omnic long-press --x <int> --y <int> [--duration 600] [--human] [--jitter <0..200>] [--target <dev>] [--json]`
- `omnic swipe --x1 <int> --y1 <int> --x2 <int> --y2 <int> [--duration 300] [--hold-start-ms 0] [--hold-end-ms 0] [--human] [--curve <-2000..2000>] [--jitter <0..200>] [--target <dev>] [--json]`
- `omnic drag --x1 <int> --y1 <int> --x2 <int> --y2 <int> [--duration 300] [--hold-start-ms 150] [--hold-end-ms 100] [--human] [--curve <-2000..2000>] [--jitter <0..200>] [--target <dev>] [--json]` *(drag & drop alias for `swipe` with precision start/end holds)*
- `omnic pinch --x <int> --y <int> --scale <0.05..20> [--spread 250] [--duration 350] [--human] [--target <dev>] [--json]`
- `omnic gesture (--strokes '<json>' | --segments '<json>') [--smooth] [--target <dev>] [--json]` (Android supports up to 10 concurrent strokes, 20 chained segments with `willContinue`/`continuesFrom` on API 26+, and `--smooth`; Desktop executes the primary stroke path as a mouse drag)
- `omnic multi-tap (--points '[[x1,y1],[x2,y2],...]' | --point x,y --point x,y ...) [--duration 50] [--stagger-ms 0] [--human] [--jitter <0..200>] [--target <dev>] [--json]`
- `omnic joystick --x <int> --y <int> (--angle <deg> --distance <px> | --dx <int> --dy <int> | --waypoints '[[x,y],...]') [--move-ms 120] [--hold-ms 500] [--buttons '[{"x":900,"y":1800,"atMs":150,"durationMs":60}]'] [--human] [--jitter <0..200>] [--target <dev>] [--json]` (`--angle`: `0`=right, `90`=up, `180`=left, `270`=down)
- `omnic two-finger-swipe --x1 <int> --y1 <int> --x2 <int> --y2 <int> [--spacing 140] [--duration 350] [--human] [--jitter <0..200>] [--target <dev>] [--json]`
- `omnic rotate --x <int> --y <int> --angle <-720..720> [--radius 200] [--start-angle 0] [--duration 400] [--human] [--target <dev>] [--json]`
- `omnic combo (--steps '<json>' | --x <int> --y <int> --count <1..50> [--interval-ms 40] [--duration-ms 30] [--jitter <0..200>] [--human]) [--repeat <1..20>] [--target <dev>] [--json]` (sequence of `tap`, `click`, `move`, `scroll`, `swipe`, `multi_tap`, `wait`, `key`, `type`, `joystick`; max 50 steps, `--repeat 1..20`, 60s total duration cap, instant pause/disconnect abort)
- `omnic rapid-tap --x <int> --y <int> [--count 5] [--interval-ms 40] [--duration-ms 30] [--jitter <0..200>] [--human] [--target <dev>] [--json]`
- `omnic type --text "<string>" [--clear] [--submit] [--mode auto|paste|step] [--delay-ms <0..2000>] [--human] [--target <dev>] [--json]`
- `omnic key --key <KEY|MOD+KEY> [--action press|down|up] [--repeat <1..50>] [--human] [--target <dev>] [--json]`
- `omnic hotkey --keys <MOD+KEY> [--action press|down|up] [--repeat <1..50>] [--human] [--target <dev>] [--json]`

Supported `key` / `hotkey` tokens (up to 5 keys, modifiers `CTRL`/`LCTRL`/`RCTRL`, `ALT`/`LALT`/`RALT`, `SHIFT`/`LSHIFT`/`RSHIFT`, `META`/`LWIN`/`RWIN` plus aliases `CONTROL`, `OPTION`, `WIN`, `SUPER`, `CMD`, `COMMAND`, `ESC`, `RETURN`, `DEL`, `INS`, `PGUP`, `PGDN`, `PRTSC`):
- **Navigation & System**: `HOME`, `BACK`, `RECENTS`, `NOTIFICATIONS`, `QUICK_SETTINGS`, `POWER_DIALOG`, `ENTER`, `LOCK_SCREEN`, `TAKE_SCREENSHOT`, `DPAD_UP`, `DPAD_DOWN`, `DPAD_LEFT`, `DPAD_RIGHT`, `DPAD_CENTER`, `TAB`, `ESCAPE`, `UP`, `DOWN`, `LEFT`, `RIGHT`, `SPACE`, `BACKSPACE`, `DELETE`, `INSERT`, `END`, `PAGE_UP`, `PAGE_DOWN`, `CAPS_LOCK`, `NUM_LOCK`, `SCROLL_LOCK`, `PRINT_SCREEN`, `PAUSE`, `MENU`, `APPS`
- **Alphanumeric, Numpad & Function Keys**: `A`..`Z`, `0`..`9`, `F1`..`F24` (`F1`..`F20` mapped on macOS), `NUMPAD_0`..`NUMPAD_9`, `NUMPAD_ADD`, `NUMPAD_SUB`, `NUMPAD_MUL`, `NUMPAD_DIV`, `NUMPAD_DECIMAL`, `NUMPAD_ENTER`
- **Punctuation & Media**: `MINUS` (`-`), `EQUALS` (`=`), `PLUS`, `LEFT_BRACKET` (`[`), `RIGHT_BRACKET` (`]`), `BACKSLASH` (`\`), `SEMICOLON` (`;`), `APOSTROPHE` (`'`), `GRAVE` (`` ` ``), `COMMA` (`,`), `PERIOD` (`.`), `SLASH` (`/`), `VOLUME_UP`, `VOLUME_DOWN`, `VOLUME_MUTE`, `MEDIA_PLAY_PAUSE`, `MEDIA_NEXT`, `MEDIA_PREV`, `MEDIA_STOP`

### Apps, Windows, Shell & Files
- `omnic launch (--package <pkg> | --component <pkg/activity> | --app <name_or_path>) [--args '["..."]'] [--target <dev>] [--json]`
- `omnic open-url --url "<https://...>" [--target <dev>] [--json]`
- `omnic windows list [--target <dev>] [--json]` *(Desktop only; returns `ERR_UNSUPPORTED` on Android)*
- `omnic windows focus (--id <id> | --title "<substr>" | --pid <int>) [--target <dev>] [--json]` *(Desktop only; returns `ERR_UNSUPPORTED` on Android)*
- `omnic shell --cmd "<command>" [--cwd "<dir>"] [--shell <name>] [--target <dev>] [--timeout 30000] [--json]` *(Desktop only and requires `--allow-shell` on `omnipilot-agent`; returns `ERR_UNSUPPORTED` on Android and `ERR_USER_DENIED` if `--allow-shell` is off or denied)*
- `omnic clipboard <get|set> [--text "<string>"] [--target <dev>] [--json]`
- `omnic device-info [--target <dev>] [--json]`
- `omnic files ls [--path "<dir>"] [--target <dev>] [--json]`
- `omnic files read --path "<remote_file>" [--out <local_path>] [--out-dir ./files_omniC] [--target <dev>] [--json]`
- `omnic files write --in <local_file> --path "<remote_file>" [--target <dev>] [--json]`
- `omnic files mkdir --path "<dir>" [--target <dev>] [--json]`

### Platform Behavior Notes
- **`move`, `swipe` & `drag`**: On Windows/Linux/macOS, moves or drags the OS cursor along a straight, quadratic Bezier (`--curve`), or Catmull-Rom (`--waypoints`) path. With `--human`, Desktop trajectories apply `EaseInOutCubic` pacing, bell-shaped non-uniform step timing, tapered micro-tremor, gentle curved bow, and subtle overshoot+settle on `>= 180px` moves (`desktop/internal/human/motion.go`). `swipe --hold-start-ms` / `--hold-end-ms` (`0..30000`ms, defaulted to `150`/`100`ms by `drag`) hold the press at start/end before/after dragging — via native button down/up on Desktop or chained `drag_start`/`drag_move` Accessibility segments on Android (with `NonCancellable` continuation release if aborted or paused). On Android (which has no OS-wide Accessibility mouse cursor), `move` resolves `(x, y)` (or the final waypoint) and focuses the deepest visible UI node there via `ACTION_ACCESSIBILITY_FOCUS`.
- **`scroll`**: On Desktop, moves the cursor to `(x, y)` if specified and emits mouse wheel / horizontal wheel events; `--human` applies wheel-inertia deceleration and pointer jitter. On Android, maps `direction`/`amount` or `dx`/`dy` into a touchscreen swipe around `(x, y)` (or screen center).
- **`click`**: On Desktop, sends real `left`/`right`/`middle` mouse clicks (`1..5`). On Android, dispatches Accessibility taps (`button=right` defaults to a `>= 600ms` long-press).
- **`pinch`**: On Android, executes a true 2-finger pinch gesture (`--human` adds center jitter, spread variance, slight quadratic finger bow, contact stagger, and duration variance). On Windows, uses Win32 touch injection (`InjectTouchInput`, with `--human` `EaseInOutCubic`, bow drift, and spread variance) when supported and falls back to `Ctrl + MouseWheel` on non-touch desktops (`Ctrl + ScrollWheel` on Linux and macOS, passing `--human` scroll pacing).
- **`type`**: On Android (IME & Accessibility fallback) and Desktop, `--human` adds natural inter-keystroke cadence (auto-defaulting base delay to `42ms` unless `--mode paste` is set), pausing slightly longer after spaces/tabs/punctuation and before uppercase/digits while slightly accelerating repeated identical characters.
- **Multi-touch gaming inputs (`multi-tap`, `two-finger-swipe`, `rotate`, `gesture`, `joystick`)**: On Android, all execute as native multi-stroke / chained Accessibility gestures (with up to 9 concurrent buttons on `joystick`). On Desktop, Windows uses `InjectTouchInput` for `multi-tap` and `joystick` (concurrent stick + up to 9 scheduled buttons via `joystick_scheduler.go`) when touch injection is available, while Linux/macOS/non-touch Windows execute sequential clicks (`multi-tap`), primary-stroke left-button drags (`gesture`, `two-finger-swipe`), a single circular drag (`rotate`), or concurrent stick drag + synchronized button clicks (`joystick`).
- **`screenshot --method`**: On Android, `auto` uses `AccessibilityService.takeScreenshot()` on API 30+ and falls back to `MediaProjection` on `< API 30` (Android rejects `--method desktop` with `ERR_INVALID_PAYLOAD`). Desktop agents always capture via their native desktop backend and report `captureMethod: "desktop"`.

---

## Paired Screenshot Output Format (`./screenshots_omniC/`)

Running `omnic screenshot --json` writes two paired files in `./screenshots_omniC/` (relative to the caller's current working directory):

1. `shot_<timestamp>.png` — Full-resolution device screenshot
2. `shot_<timestamp>.json` — Paired UI coordinate map:

```json
{
  "timestamp": "2026-11-28T18:05:01.420Z",
  "screen": { "width": 1080, "height": 2400, "densityDpi": 420, "rotation": 0 },
  "activePackage": "com.android.settings",
  "activeWindow": null,
  "screenshotFile": "shot_20261128_180501_001.png",
  "captureMethod": "accessibility",
  "elementCount": 1,
  "elements": [
    {
      "index": 0,
      "text": "Network & internet",
      "contentDesc": "",
      "resourceId": "android:id/title",
      "className": "android.widget.TextView",
      "bounds": { "left": 180, "top": 420, "right": 920, "bottom": 510 },
      "center": { "x": 550, "y": 465 },
      "clickable": true,
      "longClickable": false,
      "editable": false,
      "scrollable": false,
      "checkable": false,
      "checked": false,
      "focused": false,
      "enabled": true
    }
  ]
}
```

---

## Android 13+ "Allow Restricted Settings" Guide

When sideloading the APK on Android 13 or newer, the OS disables Accessibility switches for sideloaded apps by default. OmniPilot includes an inline helper sheet, or follow these three steps:

1. Open Android **Settings -> Apps -> OmniPilot** (or tap **Open App Info** inside OmniPilot's Accessibility sheet).
2. Tap the **3-dot menu (`⋮`)** in the top-right corner -> **"Allow restricted settings"**.
3. Return to OmniPilot -> tap **Accessibility** -> enable **OmniPilot Automation Bridge**.

---

## Build Flavors (`github` vs `play`) & Release Artifacts

| Flavor | Artifact | File Access Permission | Implementation |
| :--- | :--- | :--- | :--- |
| **`github`** | `.apk` | `MANAGE_EXTERNAL_STORAGE` (All Files `/sdcard/`) | `android/app/src/github/` |
| **`play`** | `.aab` | **None** — Scoped Storage / SAF (`ACTION_OPEN_DOCUMENT_TREE`) | `android/app/src/play/` |

GitHub Releases (`v*` tags via `.github/workflows/release.yml`) publish:
- `app-github-release.apk` and `app-play-release.aab`
- `omnipilot-cli-v*.tar.gz`
- `omnipilot-agent-windows-amd64.exe`
- `omnipilot-agent-linux-amd64` and `omnipilot-agent-linux-arm64`
- `omnipilot-agent-darwin-arm64` and `omnipilot-agent-darwin-amd64`
- `SHA256SUMS.txt`

---

## Security Model

- **Default Localhost Bind:** `omnic serve` binds to `127.0.0.1` by default.
- **Zero-Plaintext-Reuse Auth:** Both the Android app and `omnipilot-agent` strip `?code=` from the HTTP upgrade URL before connecting, sign an ephemeral server nonce (`nonce:deviceId:serverTs`) with HMAC-SHA256, and rotate to a per-device 256-bit `sessionToken` (`SHA256(sessionToken)` used on reconnects). Each pairing code is invalidated immediately after first use; `omnic pair` mints additional single-use codes on demand.
- **Local IPC Token:** One-shot CLI commands authenticate to the local daemon via a per-run random token over a `0600` Unix domain socket (with `127.0.0.1` TCP fallback).
- **Gated Desktop Shell & Root-Jailed Storage:** `omnipilot-agent` disables `shell` by default (`--allow-shell` required), jails all `files` access inside `--root-dir` (blocking `..` traversal and escaping/dangling symlinks), and prompts for native OS approval before `files.write` and `shell` when `--confirm-sensitive` is active (`true` by default).
- **On-Device Kill-Switches:** Persistent Android foreground notification offers instant **Pause/Resume** and **Disconnect** actions at all times; Desktop agents provide interactive terminal `p`/`q` controls plus `Ctrl+Alt+P`/`Ctrl+Alt+Q` global hotkeys on Windows and macOS. Triggering Pause aborts in-flight commands immediately (`ERR_PAUSED_BY_USER` via `Gate.PauseChan()` context cancellation on Desktop and `SafetyGate` + `NonCancellable` continuation release on Android).

---

## Development & Testing

### CLI (Local, Offline)

```bash
find cli -name "*.js" -print0 | xargs -0 -n1 node --check
node --test cli/test/*.test.js
node cli/bin/omnipilot.js --help
```

### Desktop Go Agent (Local, Offline & Cross-Compile)

```bash
cd desktop && go vet ./... && go test ./...
cd desktop && GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build ./cmd/omnipilot-agent
cd desktop && GOOS=linux GOARCH=amd64 CGO_ENABLED=0 go build ./cmd/omnipilot-agent
```

### Android & Multi-OS Native Builds (GitHub Actions CI)

CLI tests, Windows/Linux/macOS Go builds, and Android lint/unit tests/APK/AAB builds run automatically via `.github/workflows/ci.yml` and `.github/workflows/release.yml`.
