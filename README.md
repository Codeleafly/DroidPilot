# DroidPilot

**Zero-ADB remote Android automation bridge for AI coding agents and developers.**

DroidPilot separates **eyes and hands** from agent reasoning:
- **`cli/` (`droidpilot` / `droidc`)**: Pure Node.js ESM CLI with **zero external npm dependencies**, implementing a custom RFC 6455 WebSocket server (`serve`), HMAC-SHA256 challenge-response authentication, local Unix socket IPC, and one-shot flag commands.
- **`android/`**: Kotlin + Jetpack Compose Material 3 companion app powered by Android `AccessibilityService` (exact UI hierarchy coordinates, multi-touch gestures, Android 11+ screenshots) and `MediaProjection` + `AudioPlaybackCapture` (fallback screenshots & internal WAV audio capture).

---

## Architecture

```text
AI Agent / Terminal ──(CLI flags)──► droidc (IPC client)
                                         │
                                  Unix domain socket
                                         │
Android Phone (APK) ◄──(ws:// or wss://)──► droidc serve (RFC 6455 WS + HMAC Auth)
```

---

## Quickstart

### 1. Install the CLI Globally (Node.js >= 20)

Works natively on Termux, Linux, macOS, and VPS hosts with zero external npm dependencies.

**From a cloned repository:**

```bash
npm install -g ./cli
```

**Or directly from a GitHub Release CLI archive** (`droidpilot-cli-v*.tar.gz`):

```bash
npm install -g ./droidpilot-cli-v0.1.0.tar.gz
```

*(Note: `npm link` inside `cli/` also works for local development. On Termux, `#!/usr/bin/env node` works out of the box via `termux-exec`; if running an older Termux environment without `termux-exec` after a tarball install, run `termux-fix-shebang "$(command -v droidpilot)"`.)*

Verify `droidpilot` and `droidc` work globally from any directory (e.g., `$HOME`):

```bash
cd ~
command -v droidpilot droidc
droidpilot --version
droidc --help
```

### 2. Start the Daemon (`serve`)

Local testing on the same device (Termux + Android app):

```bash
droidc serve
```

Example output:

```text
DroidPilot WebSocket server listening on 127.0.0.1:8765
Connect URL (paste into DroidPilot Android app):
  ws://127.0.0.1:8765/?code=K9M4-P2X7
```

Background daemon mode:

```bash
droidc serve --daemon --idle-timeout 3600
```

### 3. Connect from Android (or VPS over `wss://`)

Open **DroidPilot** on your Android device, paste the smart URL, tap **Connect**, and grant the permissions you need:
- **Accessibility Service** (required for UI trees, tapping, swiping, multi-touch pinch, and Android 11+ screenshots)
- **Screen & Internal Audio** (optional on Android 11+ unless using `--method projection` or recording internal playback audio)
- **File Access** (optional unless using `files` subcommands)

---

## VPS & Reverse Proxy Setup (`wss://`)

For remote control across networks, run `droidc serve` bound to localhost behind a TLS reverse proxy and pass `--public-url`:

```bash
droidc serve --host 127.0.0.1 --port 8765 --public-url wss://pilot.yourdomain.com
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

> **Direct IP `ws://` testing:** If testing over plain `ws://<VPS_IP>:8765`, run `droidc serve --host 0.0.0.0 --port 8765 --public-url ws://<VPS_IP>:8765` and explicitly check **"Allow insecure ws://"** inside the DroidPilot Android app. Always prefer `wss://` in production.

---

## CLI Command Reference

All action commands support `--json` for structured machine output and `--timeout <ms>` (default `15000`).

### Daemon & Status
- `droidc serve [--host 127.0.0.1] [--port 8765] [--public-url <url>] [--out-dir ./screenshots_droidC] [--daemon] [--idle-timeout <sec>] [--json]`
- `droidc status [--json]`
- `droidc stop [--json]`

### Capture & UI Inspection
- `droidc screenshot [--out-dir ./screenshots_droidC] [--name <prefix>] [--no-ui] [--method auto|accessibility|projection] [--json]`
- `droidc ui-tree [--out-dir ./screenshots_droidC] [--name <prefix>] [--stdout] [--include-all] [--json]`
- `droidc audio [--duration <1..60>] [--source internal|mic] [--out-dir ./audio_droidC] [--name <prefix>] [--json]`

### Touch, Gaming & Input
- `droidc tap --x <int> --y <int> [--duration 50] [--human] [--jitter <px>] [--json]`
- `droidc long-press --x <int> --y <int> [--duration 600] [--human] [--jitter <px>] [--json]`
- `droidc swipe --x1 <int> --y1 <int> --x2 <int> --y2 <int> [--duration 300] [--human] [--curve <int>] [--jitter <px>] [--json]`
- `droidc pinch --x <int> --y <int> --scale <float> [--spread 250] [--duration 350] [--json]`
- `droidc gesture (--strokes '<json>' | --segments '<json>') [--smooth] [--json]` (supports `smooth`, `willContinue`, and `continuesFrom` chaining on API 26+)
- `droidc multi-tap (--points '[[x1,y1],[x2,y2],...]' | --point x,y --point x,y ...) [--duration 50] [--stagger-ms 0] [--human] [--jitter <px>] [--json]`
- `droidc joystick --x <int> --y <int> (--angle <deg> --distance <px> | --dx <int> --dy <int> | --waypoints '[[x,y],...]') [--move-ms 120] [--hold-ms 500] [--buttons '[{"x":900,"y":1800,"atMs":150,"durationMs":60}]'] [--human] [--jitter <px>] [--json]` (`--angle`: `0`=right, `90`=up, `180`=left, `270`=down)
- `droidc two-finger-swipe --x1 <int> --y1 <int> --x2 <int> --y2 <int> [--spacing 140] [--duration 350] [--human] [--jitter <px>] [--json]`
- `droidc rotate --x <int> --y <int> --angle <deg> [--radius 200] [--start-angle 0] [--duration 400] [--human] [--json]`
- `droidc combo (--steps '<json>' | --x <int> --y <int> --count <1..50> [--interval-ms 40] [--duration-ms 30] [--jitter <px>] [--human]) [--json]` (on-device sequence of `tap`, `swipe`, `multi_tap`, `wait`, `key`, `joystick`; max 50 steps, 60s cap, instant pause/disconnect abort)
- `droidc rapid-tap --x <int> --y <int> [--count 5] [--interval-ms 40] [--duration-ms 30] [--jitter <px>] [--human] [--json]`
- `droidc type --text "<string>" [--clear] [--submit] [--mode auto|paste|step] [--delay-ms <ms>] [--json]`
- `droidc key --key HOME|BACK|RECENTS|NOTIFICATIONS|QUICK_SETTINGS|POWER_DIALOG|ENTER|LOCK_SCREEN|TAKE_SCREENSHOT|DPAD_UP|DPAD_DOWN|DPAD_LEFT|DPAD_RIGHT|DPAD_CENTER|TAB|ESCAPE [--json]`

### Apps, Device & Files
- `droidc launch (--package <pkg> | --component <pkg/activity>) [--json]`
- `droidc open-url --url "<https://...>" [--json]`
- `droidc clipboard get [--json]`
- `droidc clipboard set --text "<string>" [--json]`
- `droidc device-info [--json]`
- `droidc files ls [--path "<dir>"] [--json]`
- `droidc files read --path "<remote_file>" [--out <local_path>] [--out-dir ./files_droidC] [--json]`
- `droidc files write --in <local_file> --path "<remote_file>" [--json]`
- `droidc files mkdir --path "<dir>" [--json]`

---

## Paired Screenshot Output Format (`./screenshots_droidC/`)

Running `droidc screenshot --json` writes two paired files in `./screenshots_droidC/` (relative to the caller's current working directory):

1. `shot_<timestamp>.png` — Full-resolution device screenshot
2. `shot_<timestamp>.json` — Paired Accessibility UI map:

```json
{
  "timestamp": "2026-11-27T18:05:01.420Z",
  "screen": { "width": 1080, "height": 2400, "densityDpi": 420, "rotation": 0 },
  "activePackage": "com.android.settings",
  "screenshotFile": "shot_20261127_180501_001.png",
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

When sideloading the APK on Android 13 or newer, the OS disables Accessibility switches for sideloaded apps by default. DroidPilot includes an inline helper sheet, or follow these three steps:

1. Open Android **Settings → Apps → DroidPilot** (or tap **Open App Info** inside DroidPilot's Accessibility sheet).
2. Tap the **3-dot menu (`⋮`)** in the top-right corner → **"Allow restricted settings"**.
3. Return to DroidPilot → tap **Accessibility** → enable **DroidPilot Automation Bridge**.

---

## Build Flavors (`github` vs `play`)

| Flavor | Artifact | File Access Permission | Implementation |
| :--- | :--- | :--- | :--- |
| **`github`** | `.apk` | `MANAGE_EXTERNAL_STORAGE` (All Files `/sdcard/`) | `android/app/src/github/` |
| **`play`** | `.aab` | **None** — Scoped Storage / SAF (`ACTION_OPEN_DOCUMENT_TREE`) | `android/app/src/play/` |

Prebuilt release artifacts (`app-github-release.apk`, `app-play-release.aab`, `droidpilot-cli-v*.tar.gz`, and `SHA256SUMS.txt`) are published on GitHub Releases for every `v*` tag.

---

## Security Model

- **Default Localhost Bind:** `droidc serve` binds to `127.0.0.1` by default.
- **Zero-Plaintext-Reuse Auth:** The APK strips `?code=` from the HTTP upgrade URL before connecting, signs an ephemeral server nonce with HMAC-SHA256, and rotates to a 256-bit `sessionToken` (`SHA256(sessionToken)` used for reconnects). The pairing code is invalidated after first use.
- **Local IPC Token:** One-shot CLI commands authenticate to the local daemon via a per-run random token over a `0600` Unix domain socket.
- **On-Device Kill-Switch:** Persistent Android foreground notification offers instant **Pause/Resume** and **Disconnect** actions at all times, alongside optional approval prompts for file writes.

---

## Development & Testing

### CLI (Local)

```bash
find cli -name "*.js" -print0 | xargs -0 -n1 node --check
node --test cli/test/*.test.js
```

### Android (GitHub Actions CI)

Android lint, unit tests, debug APK, and release APK/AAB builds run automatically via `.github/workflows/ci.yml` and `.github/workflows/release.yml`.
