# PLAN.md — DroidPilot Architecture & Implementation Blueprint

> **Goal:** Build **DroidPilot**, an open-source, zero-ADB remote Android control platform consisting of a **zero-dependency Node.js ESM CLI (`droidpilot` / `droidc`)** and a **Kotlin Android companion APK/AAB**, engineered specifically so shell-capable AI agents (e.g., Antigravity, Claude Code, Codex) and developers can inspect screens, extract exact UI coordinates, dispatch multi-touch gestures, capture internal audio, and access files over `ws://` or VPS `wss://`.

---

## 1. System Topology & Workflow

Unlike traditional phone agents that embed an LLM loop inside the tool itself, DroidPilot acts as the **Eyes & Hands** controlled by an external AI agent (or human script) via CLI flags:

```text
+-----------------------+        one-shot CLI flags        +------------------------------+
| AI Agent / Shell User |  ----------------------------->  | droidpilot / droidc CLI      |
| (Termux or VPS)       |  <-- ./screenshots_droidC/*.png  | (Pure Node.js ESM, zero dep) |
|                       |      ./screenshots_droidC/*.json +--------------+---------------+
+-----------------------+                                                 |
                                                                Local IPC Unix Socket
                                                                 (.droidpilot/ipc.sock)
                                                                          |
+-----------------------+       ws://127.0.0.1:8765        +--------------v---------------+
| Android Phone (APK)   |  <============================>  | droidpilot serve Daemon      |
| - AccessibilityService|     OR wss://vps.domain.com      | - Custom RFC 6455 WS Server  |
| - MediaProjection     |     (HMAC-SHA256 Auth + Binary)  | - Pairing & Session Manager  |
| - AudioPlaybackCapture|                                  | - Request/Response Router    |
| - Storage Bridge      |                                  +------------------------------+
+-----------------------+
```

### Typical AI Agent Loop
1. Human starts daemon on Termux or VPS: `droidc serve` (prints smart connection URL).
2. Human opens **DroidPilot APK** on phone -> pastes URL -> taps **Connect**.
3. AI agent executes `droidc screenshot --json` -> CLI sends capture request over WebSocket -> APK captures PNG + dumps Accessibility UI tree -> CLI writes:
   - `./screenshots_droidC/shot_<ts>.png`
   - `./screenshots_droidC/shot_<ts>.json` (every visible UI node with exact bounds & center `(x, y)`)
4. AI agent reads the PNG image (visual understanding) and JSON (exact pixel coordinates) using its file-read tool.
5. AI agent issues `droidc tap --x 540 --y 1180` or `droidc pinch --x 540 --y 1200 --scale 1.8` -> APK executes real multi-touch gesture via `AccessibilityService.dispatchGesture()`.

---

## 2. Repository Structure & Naming

- **Repository / Project Name:** `DroidPilot`
- **CLI Binary Names:** `droidpilot` and short alias `droidc`
- **Default Output Directories (relative to CWD, overridable via `--out-dir`):**
  - Screenshots + UI JSONs: `./screenshots_droidC/`
  - Internal Audio clips: `./audio_droidC/`
  - Downloaded device files: `./files_droidC/`

```text
DroidPilot/
├── AGENTS.md                         # Concise AI agent instructions & hard constraints
├── PLAN.md                           # This detailed architectural & UI specification
├── README.md                         # Human quickstart, VPS setup, Android 13+ Restricted Settings guide
├── .gitignore
├── .github/
│   └── workflows/
│       ├── ci.yml                    # Push/PR: Node ESM tests + Android Lint/UnitTest/githubDebug APK
│       └── release.yml               # Tag v*: Signed github APK + play AAB + SHA-256 checksums
├── cli/
│   ├── package.json                  # "type": "module", "dependencies": {}, bin: droidpilot & droidc
│   ├── bin/
│   │   └── droidpilot.js             # Entrypoint parsing args & routing to daemon or IPC command
│   ├── src/
│   │   ├── config.js                 # Defaults, port/host resolution, paths, env overrides
│   │   ├── auth/
│   │   │   └── hmac.js               # Pairing code generator, HMAC-SHA256 challenge/verify, timingSafeEqual
│   │   ├── ws/
│   │   │   ├── frames.js             # Pure RFC 6455 frame parser/serializer (text, binary, ping/pong, close)
│   │   │   └── server.js             # Custom node:http Upgrade WebSocket server + heartbeat + single-device lock
│   │   ├── ipc/
│   │   │   ├── framing.js            # Incremental NDJSON socket reader/writer
│   │   │   ├── server.js             # Local Unix socket (or localhost TCP fallback) IPC inside `serve`
│   │   │   └── client.js             # One-shot CLI client sending command JSON to running daemon
│   │   ├── protocol/
│   │   │   └── schema.js             # Message types, binary frame headers, validation, error codes
│   │   └── commands/
│   │       ├── helpers.js            # Flag parsing, JSON/point validation, smart URL builder, IPC dispatch
│   │       ├── serve.js              # Starts WS + IPC server, prints Smart URL, handles signals
│   │       ├── capture.js            # screenshot, ui-tree, audio
│   │       ├── input.js              # tap, long-press, swipe, pinch, gesture, gaming inputs, type, key
│   │       ├── device.js             # launch, open-url, clipboard, device-info, status, stop
│   │       └── files.js              # files ls / read / write / mkdir
│   └── test/
│       ├── ws-frames.test.js         # RFC 6455 masking, fragmentation, 16-bit/64-bit lengths, ping/pong
│       ├── auth.test.js              # HMAC challenge-response, expired code, wrong signature rejection
│       ├── protocol.test.js          # Binary frame codec + strict command/WS/IPC schema tests
│       ├── ipc.test.js               # End-to-end daemon <-> IPC <-> mock WS client tests
│       └── cli-args.test.js          # Flag validation, --json formatting, help output
└── android/
    ├── settings.gradle.kts
    ├── build.gradle.kts
    ├── gradle.properties
    └── app/
        ├── build.gradle.kts          # Flavors: `github` (all-files) vs `play` (scoped/SAF)
        ├── proguard-rules.pro
        └── src/
            ├── main/
            │   ├── AndroidManifest.xml
            │   ├── res/
            │   │   ├── drawable/     # Launcher & notification vector icons
            │   │   ├── mipmap-anydpi-v26/ # Adaptive icon definitions
            │   │   ├── values/       # App strings & dark Material theme
            │   │   └── xml/
            │   │       ├── accessibility_service_config.xml
            │   │       └── network_security_config.xml
            │   └── java/dev/droidpilot/app/
            │       ├── MainActivity.kt               # Single-screen Jetpack Compose UI
            │       ├── ui/
            │       │   ├── Theme.kt
            │       │   ├── HomeScreen.kt             # URL input, Connect, Kill-switch, Permission cards
            │       │   └── RestrictedSettingsSheet.kt# Android 13+ sideload Accessibility helper
            │       ├── service/
            │       │   └── PilotForegroundService.kt # Persistent connection, notification actions, lifecycle
            │       ├── protocol/
            │       │   ├── Messages.kt               # kotlinx.serialization DTOs & BinaryFrameCodec
            │       │   └── CommandValidator.kt       # Strict inbound command parameter parser
            │       ├── accessibility/
            │       │   ├── PilotAccessibilityService.kt # UI dump, coordinates, type/key, API 30+ shot
            │       │   ├── UiTreeSerializer.kt       # Flattens AccessibilityNodeInfo into indexed JSON
            │       │   ├── UiNavigator.kt            # Spatial DPAD / TAB focus candidate selector
            │       │   ├── GestureEngine.kt          # Single-stroke, Bezier/Catmull-Rom, joystick & multi-segment builder
            │       │   └── ComboEngine.kt            # Choreographed/burst combo planner & pause-aware runner
            │       ├── capture/
            │       │   ├── ScreenCaptureManager.kt   # Hybrid: Accessibility API 30+ primary, MediaProjection fallback
            │       │   └── InternalAudioRecorder.kt  # Android 10+ AudioPlaybackCapture -> WAV clip
            │       ├── network/
            │       │   └── PilotWsClient.kt          # OkHttp WebSocket client, auto-reconnect, binary/text router
            │       ├── security/
            │       │   ├── HmacAuth.kt               # URL query parser + HMAC-SHA256 nonce signer
            │       │   └── SafetyGate.kt             # Pause lock + sensitive action confirmation dialog
            │       └── files/
            │           └── StorageBridge.kt          # Interface dispatched to flavor implementation
            ├── github/
            │   ├── AndroidManifest.xml               # Adds MANAGE_EXTERNAL_STORAGE
            │   └── java/dev/droidpilot/app/files/FlavorStorageImpl.kt
            ├── play/
            │   ├── AndroidManifest.xml               # No MANAGE_EXTERNAL_STORAGE; SAF DocumentFile only
            │   └── java/dev/droidpilot/app/files/FlavorStorageImpl.kt
            └── test/java/dev/droidpilot/app/
                ├── CommandValidatorTest.kt
                ├── GamingInputAndComboTest.kt
                ├── GestureAndUiTest.kt
                ├── HmacAuthTest.kt
                ├── ProtocolCodecTest.kt
                └── SafetyGateTest.kt
```

---

## 3. Technology Stack — What To Use & What NOT To Use

| Layer | Technology TO USE | Technology NOT To Use (Explicitly Forbidden) | Reason |
| :--- | :--- | :--- | :--- |
| **CLI Runtime** | Pure Node.js ESM (`>=20`, `node:*` stdlib only) | `ws`, `express`, `commander`, `yargs`, `axios`, Python, TypeScript compile step | Zero external npm dependencies, instant startup, trivial security audit, works natively in Termux & VPS |
| **WebSocket Server** | Custom RFC 6455 server on `node:http` + `node:crypto` | Third-party WS libraries | Full control over upgrade auth, binary frames, heartbeat, zero supply-chain bloat |
| **Daemon <-> CLI IPC** | Unix Domain Socket (`node:net`, fallback `127.0.0.1` TCP if needed) | Launching new WS server per CLI command | Keeps phone APK persistently connected while AI agents invoke stateless one-shot flag commands |
| **Android Language & UI** | Kotlin + Jetpack Compose (Material 3, single screen) | XML multi-fragment bloat, React Native, Flutter | Native Android Accessibility/MediaProjection APIs integrate cleanly with minimal APK size |
| **Android WS Client** | OkHttp WebSocket + `kotlinx.coroutines` + `kotlinx.serialization` | Raw `java.net.Socket` reimplementation inside APK | Reliable TLS (`wss://`) handling for VPS reverse proxies, clean ping/pong, automatic reconnect |
| **Screen & Input Engine** | `AccessibilityService` (`dispatchGesture` + `takeScreenshot` API 30+) + `MediaProjection` fallback | `adb`, Shizuku (`rish`), Root (`su`) | Zero PC/ADB setup required for end users; full multi-touch & coordinate precision |
| **Internal Audio** | Android 10+ `AudioPlaybackCaptureConfiguration` -> PCM -> WAV | Third-party C++/FFmpeg binaries in APK | Lightweight APK, no native `.so` bloat, clean `.wav` files directly readable by agents/tools |
| **Android Build System** | GitHub Actions (`ubuntu-latest`, JDK 17, Gradle) via `git` + `gh` | Installing Java, Gradle, or Android SDK in Termux | Respects 1GB/day mobile data limit and avoids freezing mobile devices |

---

## 4. Authentication, Transport & VPS Support

### 4.1 Smart Single URL Format
When starting the server:
- **Localhost (Default):** `droidc serve` binds to `127.0.0.1:8765` and outputs:
  ```text
  ws://127.0.0.1:8765/?code=K9M4-P2X7
  ```
- **VPS / Public Domain (Behind TLS Reverse Proxy like Caddy/Nginx):**
  `droidc serve --host 127.0.0.1 --port 8765 --public-url wss://pilot.yourdomain.com`
  Outputs:
  ```text
  wss://pilot.yourdomain.com/?code=K9M4-P2X7
  ```
- **Direct VPS IP (Testing without domain TLS):**
  `droidc serve --host 0.0.0.0 --port 8765 --public-url ws://<VPS_IP>:8765`
  *(Note: `network_security_config.xml` permits cleartext so user-entered `ws://` works, while `PilotWsClient` blocks `ws://` at runtime unless the user explicitly enables the on-screen **"Allow insecure ws:// (VPS IP / local testing)"** checkbox; `wss://` is strongly recommended in UI & docs!)*

### 4.2 Zero-Plaintext-Reuse HMAC Challenge-Response Flow
Even if the user pastes one single URL in the app (`?code=...`), the raw pairing code is **never sent over the wire after parsing** and expires immediately once used:

1. **URL Parse (Client):** APK parses `baseUrl` (stripping `?code=` from the HTTP upgrade URL and normalizing empty or `/` paths to `/ws`) and keeps `pairingSecret` in memory.
2. **WS Upgrade:** APK connects to `wss://pilot.yourdomain.com/ws` (or `ws://127.0.0.1:8765/ws`).
3. **Challenge (Server -> Client):** Immediately on socket open (before accepting any commands), server generates `nonce = crypto.randomBytes(32).toString("hex")` and sends:
   `{ "type": "auth_challenge", "nonce": "<hex>", "serverTs": 1795800000 }`
4. **Proof (Client -> Server):** APK computes `hmac = HMAC_SHA256(pairingSecret_or_sessionSecret, nonce + ":" + deviceId + ":" + serverTs)` and sends:
   `{ "type": "auth_response", "deviceId": "<uuid>", "deviceName": "Pixel...", "sdkInt": 35, "appVersion": "0.1.0", "hmac": "<hex>" }`
5. **Verify & Upgrade (Server -> Client):**
   - Server checks `crypto.timingSafeEqual(expectedHmac, receivedHmac)`.
   - On first pairing: invalidates single-use `code`, generates a strong 256-bit `sessionToken`, stores `sessionSecret = SHA256(sessionToken)` in memory, and returns `{ "type": "auth_ok", "sessionToken": "<hex>" }`.
   - On reconnect (if VPS connection drops temporarily): APK reconnects using `sessionToken` via the same HMAC challenge-response — **no re-typing URL needed!**
   - Invalid auth or >5s challenge timeout -> immediate `4001` WebSocket close + rate-limit backoff.

---

## 5. CLI Design (`cli/` — `droidpilot` / `droidc`)

### 5.1 Daemon + Local IPC Lifecycle
- `droidpilot serve` (alias `droidc serve`):
  - Flags: `--host <ip>` (default `127.0.0.1`), `--port <num>` (default `8765`), `--public-url <url>`, `--out-dir <path>` (default `./screenshots_droidC`, recorded in daemon metadata; `screenshot`/`ui-tree` default to `./screenshots_droidC` in the caller's CWD), `--daemon` (detach), `--idle-timeout <sec>` (default `0`), `--json`.
  - Creates runtime state in `~/.droidpilot/daemon.json` (overridable via `DROIDPILOT_HOME`) containing `{ pid, ipcSocketPath, ipcTcpPort, ipcToken, wsHost, wsPort, publicUrl, outDir, startedAt, connectedDevice }`.
  - IPC Unix domain socket (falling back to `127.0.0.1` ephemeral TCP if Unix socket creation is blocked) enforces a per-run random `ipcToken` so only the local user running the CLI can issue commands to the daemon.
- `droidc status [--json]` — Reports daemon status, connected phone model, Android SDK, latency, and active device status.
- `droidc stop [--json]` — Gracefully closes WebSocket + IPC server.

### 5.2 Complete CLI Command & Flag Reference

All action commands support `--json` (structured stdout for AI agents) and `--timeout <ms>` (default `15000`; `files read`/`write` default to `30000`, `audio` scales with `--duration`, and long input actions auto-scale above `15000`).

| Command | Flags & Arguments | Behavior & Output |
| :--- | :--- | :--- |
| **`screenshot`** | `[--out-dir ./screenshots_droidC] [--name <prefix>] [--no-ui] [--method auto\|accessibility\|projection]` | Captures PNG screenshot + paired UI hierarchy JSON; writes `<dir>/<name>.png` and `<dir>/<name>.json`. Prints paths cleanly (or JSON with `screenshot_path`, `ui_json_path`, `element_count`, `screen`, `active_package`, `capture_method`, `bytes`). |
| **`ui-tree`** | `[--out-dir ...] [--name <prefix>] [--stdout] [--include-all]` | Fast UI hierarchy dump (without PNG) with exact bounding boxes & centers. |
| **`tap`** | `--x <int> --y <int> [--duration 50] [--human] [--jitter <px>]` | Single-finger tap at pixel coordinates with optional human jitter/duration variance. |
| **`long-press`** | `--x <int> --y <int> [--duration 600] [--human] [--jitter <px>]` | Convenience wrapper for long press at `(x, y)`. |
| **`swipe`** | `--x1 <int> --y1 <int> --x2 <int> --y2 <int> [--duration 300] [--human] [--curve <int>] [--jitter <px>]` | Smooth straight or curved quadratic Bezier swipe stroke. |
| **`pinch`** | `--x <int> --y <int> --scale <float> [--spread 250] [--duration 350]` | **2-finger multi-touch zoom**: `scale > 1.0` pinches out (zoom in); `scale < 1.0` pinches in (zoom out) centered at `(x, y)`. |
| **`gesture`** | `(--strokes '<json>' \| --segments '<json>') [--smooth]` | Arbitrary multi-finger multi-stroke or chained multi-segment gesture JSON (supports `smooth`, `willContinue`, `continuesFrom`). |
| **`multi-tap`** | `(--points '[[x,y],...]' \| --point x,y ...) [--duration 50] [--stagger-ms 0] [--human] [--jitter <px>]` | Simultaneous 2..10 finger taps in a single `GestureDescription`. |
| **`joystick`** | `--x <int> --y <int> (--angle <deg> --distance <px> \| --dx <int> --dy <int> \| --waypoints '[[x,y],...]') [--move-ms 120] [--hold-ms 500] [--buttons '<json>'] [--human] [--jitter <px>]` | Virtual thumbstick move + directional hold chained with concurrent action buttons (`0`=right, `90`=up). |
| **`two-finger-swipe`** | `--x1 <int> --y1 <int> --x2 <int> --y2 <int> [--spacing 140] [--duration 350] [--human] [--jitter <px>]` | Parallel 2-finger swipe for camera, map, or system gestures. |
| **`rotate`** | `--x <int> --y <int> --angle <deg> [--radius 200] [--start-angle 0] [--duration 400] [--human]` | 2-finger simultaneous rotational arc around `(x, y)`. |
| **`combo`** | `(--steps '<json>' \| --x <int> --y <int> --count <1..50> [--interval-ms 40] [--duration-ms 30] [--jitter <px>] [--human])` | High-speed on-device burst or choreographed sequence (`tap`, `swipe`, `multi_tap`, `wait`, `key`, `joystick`; max 50 steps, 60s cap, instant pause abort). |
| **`rapid-tap`** | `--x <int> --y <int> [--count 5] [--interval-ms 40] [--duration-ms 30] [--jitter <px>] [--human]` | Burst tap shorthand backed by `combo` (`--count` defaults to `5`). |
| **`type`** | `--text "<string>" [--clear] [--submit] [--mode auto\|paste\|step] [--delay-ms <ms>]` | Types text into focused Accessibility node (`SET_TEXT`, clipboard `PASTE`, or incremental `step` mode) with reliable clear/submit. |
| **`key`** | `--key HOME\|BACK\|RECENTS\|NOTIFICATIONS\|QUICK_SETTINGS\|POWER_DIALOG\|ENTER\|LOCK_SCREEN\|TAKE_SCREENSHOT\|DPAD_*\|TAB\|ESCAPE` | Triggers `AccessibilityService.performGlobalAction(...)`, IME enter, or node focus traversal. |
| **`launch`** | `--package <pkg>` or `--component <pkg/act>` | Launches installed app via Android `PackageManager.getLaunchIntentForPackage` or explicit `ComponentName`. |
| **`open-url`** | `--url "<https://...>"` | Fires `Intent.ACTION_VIEW` on the device. |
| **`audio`** | `[--duration <1..60>] [--source internal\|mic] [--out-dir ./audio_droidC] [--name <prefix>]` | Records WAV clip (default `5s` `internal`) using `AudioPlaybackCapture` (Android 10+) or mic fallback and saves `.wav` locally. |
| **`files ls`** | `[--path "<dir>"]` | Lists directory entries (name, size, isDir, modifiedAt). |
| **`files read`** | `--path "<file>" [--out <local_path>] [--out-dir ./files_droidC]` | Streams file bytes from phone to local workspace. |
| **`files write`** | `--in <local_file> --path "<remote_file>"` | Uploads file to granted device storage (gated if Confirm Sensitive Actions is ON). |
| **`files mkdir`** | `--path "<dir>"` | Creates directory in granted device storage. |
| **`clipboard`** | `get` or `set --text "..."` | Reads or sets device clipboard (note: Android 10+ requires foreground/accessibility focus for background clipboard read). |
| **`device-info`** | `[--json]` | Returns model, Android SDK, screen `width x height`, density, battery %, active app package, and permission states. |

### 5.3 Paired UI Element JSON Schema (`./screenshots_droidC/shot_<ts>.json`)

```json
{
  "timestamp": "2026-11-27T18:05:01.420Z",
  "screen": { "width": 1080, "height": 2400, "densityDpi": 420, "rotation": 0 },
  "activePackage": "com.android.settings",
  "screenshotFile": "shot_20261127_180501_001.png",
  "captureMethod": "accessibility",
  "elementCount": 24,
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

## 6. WebSocket Wire Protocol (Zero-Bloat Binary + JSON)

To keep large PNG screenshots and WAV audio clips fast without inflating JSON payloads by +33% base64 overhead:
- **Text Frames (`0x1`)**: UTF-8 JSON control messages, requests, UI trees, and small responses.
- **Binary Frames (`0x2`)**: Large payloads (`screenshot.png`, `audio.wav`, `files.read`/`files.write`) using a compact header:
  - `[4-byte uint32 BE metadataLength][UTF-8 JSON metadata { id, kind, mime, chunkIndex, totalChunks, sha256 }][raw payload bytes]`

### Standard Error Codes
- `ERR_AUTH_FAILED` — Challenge verification failed, expired pairing code, or invalid IPC token.
- `ERR_DEVICE_OFFLINE` — No APK currently connected to `serve`.
- `ERR_DEVICE_BUSY` — Another Android device is already actively connected to `serve`.
- `ERR_PAUSED_BY_USER` — User paused remote control via APK UI or notification kill-switch.
- `ERR_USER_DENIED` — User rejected action at APK's sensitive-action confirmation prompt.
- `ERR_ACCESSIBILITY_DISABLED` — Accessibility service not enabled on phone.
- `ERR_MEDIA_PROJECTION_REQUIRED` — Screen/audio capture requested on `< API 30` or internal audio without active MediaProjection grant.
- `ERR_AUDIO_BLOCKED_BY_APP` — Target app disallows `AudioPlaybackCapture`, microphone/audio init failed, or `RECORD_AUDIO` permission missing.
- `ERR_STORAGE_PERMISSION` — Storage/SAF folder grant missing for requested path.
- `ERR_INVALID_PAYLOAD` — Invalid CLI flags, malformed JSON/binary frame, or schema validation failure.
- `ERR_UNKNOWN_COMMAND` — Unrecognized CLI or device protocol command.
- `ERR_TIMEOUT` — WebSocket or IPC command exceeded `--timeout`.
- `ERR_DAEMON_NOT_RUNNING` — Local `droidpilot serve` daemon is not running or unreachable.
- `ERR_INTERNAL` — Unexpected internal or runtime failure.

---

## 7. Android App Core Modules (`android/`)

### 7.1 `PilotAccessibilityService` & `GestureEngine`
- Configured via `accessibility_service_config.xml`:
  - `android:canRetrieveWindowContent="true"`
  - `android:canPerformGestures="true"`
  - `android:canTakeScreenshot="true"` (API 30+)
  - `android:accessibilityFlags="flagDefault|flagReportViewIds|flagRetrieveInteractiveWindows"`
- **Multi-touch & Zoom (`GestureEngine.kt`)**:
  - Uses `GestureDescription.Builder().addStroke(StrokeDescription(...))`.
  - `pinch(x, y, scale, spread, duration)`: builds **two simultaneous `StrokeDescription` paths** moving symmetrically outward (`scale > 1.0`) or inward (`scale < 1.0`) along a diagonal vector around `(x, y)`, clamped safely inside screen bounds `[0..width-1, 0..height-1]`.
  - `customGesture(strokes)` / `customGestureSegments(segments)`: supports up to 10 concurrent pointers with `startMs` offsets, `smooth` Catmull-Rom curves, and `willContinue`/`continuesFrom` chained segments (up to 20 segments, 60s cap).
- **Hybrid Screenshot Strategy (`ScreenCaptureManager.kt`)**:
  - Android 11+ (`Build.VERSION_CODES.R`): calls `AccessibilityService.takeScreenshot(Display.DEFAULT_DISPLAY, executor, callback)` -> HardwareBuffer -> `Bitmap` -> PNG bytes (zero permission dialog popups on reconnect!).
  - Android < 11 or `--method projection`: uses active `MediaProjection` + `VirtualDisplay` + `ImageReader`.

### 7.2 `InternalAudioRecorder`
- Requires Android 10 (`API 29+`) + `RECORD_AUDIO` + active `MediaProjection` foreground service (`foregroundServiceType="dataSync|mediaProjection|microphone"`).
- Uses `AudioPlaybackCaptureConfiguration.Builder(mediaProjection).addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()`.
- Streams PCM16 `44100 Hz` mono into a clean 44-byte RIFF/WAV header buffer and stops cleanly at `--duration` (max 60s).
- If capture yields silence due to OS/DRM policy, returns metadata flag `drmOrOptOutWarning: true` so the CLI agent knows why.

### 7.3 Dual Build Flavors (`github` vs `play`)
- **`github` flavor** (`applicationIdSuffix ".oss"` optional or unified ID):
  - Declares `MANAGE_EXTERNAL_STORAGE` in `src/github/AndroidManifest.xml`.
  - Requests Android 11+ *"All files access"* settings intent for full `/sdcard/` automation.
- **`play` flavor**:
  - Strictly omits `MANAGE_EXTERNAL_STORAGE`.
  - Uses Android Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`) so the user picks an allowed root directory (e.g., `Downloads/DroidPilot`), persisted via `takePersistableUriPermission()`.

---

## 8. Android App UI & UX Specification

### Design Philosophy
- **Single-Screen Material 3 Dark-First Interface** (no complex drawer/tabs — clean, fast, obvious in 5 seconds).
- **Minimalist Control Focus:** Open app -> paste URL -> tap **Connect** -> verify green permission dots -> minimize app.

### Screen Wireframe

```text
+-------------------------------------------------------+
|  DroidPilot                        [ * Connected ]    |
|  v0.1.0 (github)                                      |
+-------------------------------------------------------+
|  CONNECTION                                           |
|  +-----------------------------------------------+    |
|  | wss://pilot.example.com/?code=K9M4-P2X7  [Paste]   |
|  +-----------------------------------------------+    |
|  [x] Allow insecure ws:// (VPS IP / local testing)    |
|                                                       |
|  [  Disconnect  ]              [ Pause Control ]      |
+-------------------------------------------------------+
|  PERMISSIONS STATUS                                   |
|  (*) Accessibility Service        [ Active / Grant ]  |
|      -> If off on Android 13+: [Restricted Guide]     |
|  (*) Screen & Internal Audio      [ Ready / Grant ]   |
|  (*) File Access (github/play)    [ Granted / Manage ]|
|  (*) Persistent Notification      [ Granted / Grant ] |
+-------------------------------------------------------+
|  SAFETY & AGENT LOG                                   |
|  [x] Confirm sensitive actions (file writes)          |
|  [ ] Include non-interactive layout nodes             |
|                                                       |
|  Recent Commands:                                     |
|  18:05:01  screenshot                          [OK]   |
|  18:05:04  tap                                 [OK]   |
|  18:05:07  pinch                               [OK]   |
+-------------------------------------------------------+
```

### Persistent Foreground Notification
Always visible while connected or awaiting reconnect:
- **Title:** `DroidPilot Active — Connected to <host>` (or `DroidPilot Paused` / `DroidPilot Reconnecting...` / `DroidPilot Connecting...` / `DroidPilot Standby`)
- **Actions:** `[ Pause / Resume ]` | `[ Disconnect ]`
- Allows instant physical override by the phone owner regardless of which app is currently on screen.

### Android 13+ "Restricted Settings" Guided Helper
When `AccessibilityService` is disabled and `SDK >= 33`, tapping **Grant** (or **Android 13+ Restricted Settings Guide**) opens an inline bottom sheet explaining the 3-step OS flow:
1. Tap **1. Open App Info** (direct intent to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`).
2. Tap the top-right **3-dot menu (`⋮`) -> "Allow restricted settings"**.
3. Return and tap **2. Accessibility** (direct intent to `Settings.ACTION_ACCESSIBILITY_SETTINGS`) -> enable DroidPilot.

---

## 9. GitHub Actions CI/CD Pipeline (`.github/workflows/`)

### `ci.yml` (Triggers: every `push` on `main`/`feat/**`/`fix/**`/`docs/**` and `pull_request`)
1. **`cli-test` job (`ubuntu-latest`, Node 20 & 22):**
   - Verifies zero runtime `npm` dependencies, runs `node --check` on all `.js` files, `find cli/test -name "*.test.js" -print0 | xargs -0 node --test`, and smoke-checks `--help`/`--version`.
2. **`android-check` job (`ubuntu-latest`, JDK 17, Gradle 8.10.2 via `setup-gradle`):**
   - Verifies `play` flavor manifest omits `MANAGE_EXTERNAL_STORAGE`.
   - Runs `gradle :app:lintGithubDebug :app:lintPlayDebug :app:testGithubDebugUnitTest :app:testPlayDebugUnitTest :app:assembleGithubDebug :app:assemblePlayDebug --no-daemon`.
   - Uploads debug APK (`app-github-debug.apk`) as workflow artifact so we can download and test via `gh run download` directly on phone!

### `release.yml` (Trigger: tag `v*`)
1. **`verify` job:** Runs full CLI checks/tests, `play` manifest check, and Android lint/unit tests (`lintGithubDebug`, `lintPlayDebug`, `testGithubDebugUnitTest`, `testPlayDebugUnitTest`).
2. **`build-and-release` job:**
   - Configures optional release keystore if GitHub Secrets (`ANDROID_KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) are set (otherwise falls back to debug signing so release builds always produce installable artifacts).
   - Builds `app-github-release.apk` (`:app:assembleGithubRelease`) and `app-play-release.aab` (`:app:bundlePlayRelease`).
   - Packages `droidpilot-cli-v*.tar.gz` and generates `SHA256SUMS.txt`.
   - Publishes a GitHub Release automatically (`permissions: contents: write`) with `.apk`, `.aab`, CLI tarball, and checksums attached.

---

## 10. Phased Implementation Milestones

1. **Milestone 1 — Repo Foundation & Protocol Contract:**
   - Initialize `git` repo, `.gitignore`, `README.md`, `cli/package.json`, shared protocol specification & schema tests.
2. **Milestone 2 — Zero-Dep Node.js ESM CLI (`cli/`):**
   - Implement RFC 6455 WebSocket server, HMAC-SHA256 challenge-response auth, local IPC daemon (`serve`), and all flag commands (`screenshot`, `ui-tree`, `tap`, `swipe`, `pinch`, `gesture`, `type`, `key`, `audio`, `files`, `clipboard`, `device-info`) + comprehensive `node --test` mock device integration suite.
3. **Milestone 3 — Android Companion App (`android/`):**
   - Scaffold Gradle project with `github`/`play` flavors, Jetpack Compose single-screen UI, `PilotForegroundService`, `PilotWsClient` + HMAC auth, `PilotAccessibilityService` (UI JSON + multi-touch `GestureEngine` + API 30+ `takeScreenshot`), `MediaProjection` + `InternalAudioRecorder`, and `StorageBridge`.
4. **Milestone 4 — GitHub Actions CI/CD & First APK Build:**
   - Push via `git` + configure GitHub repo/CI via `gh` CLI, verify `.github/workflows/ci.yml` passes cleanly on GitHub runners, download and install debug APK on phone.
5. **Milestone 5 — Live E2E Verification & Release (`v0.1.0`):**
   - Connect phone APK to Termux/VPS `droidc serve`, verify real `screenshot` into `./screenshots_droidC/`, multi-touch `pinch`, `audio`, and `files`, then tag release for APK + AAB generation.
