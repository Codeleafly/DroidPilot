# AGENTS.md — DroidPilot

## Project Overview

DroidPilot is an open-source remote Android automation bridge built for shell-capable AI coding agents (e.g., Antigravity, Claude Code, Codex) and developers:
- **`cli/` (`droidpilot`, alias `droidc`)**: Pure Node.js ESM CLI hosting an RFC 6455 WebSocket server (`serve` daemon + local IPC) and flag-driven one-shot commands. Saves screenshots and paired UI coordinate maps to `./screenshots_droidC/` (audio clips to `./audio_droidC/`, downloaded files to `./files_droidC/`) by default.
- **`android/`**: Kotlin Android companion app built around `AccessibilityService` (UI hierarchy + exact coordinates + multi-touch gestures + Android 11+ screenshots), `MediaProjection` + `AudioPlaybackCapture` (fallback screenshots & internal audio clips), and flavor-aware file system access.
- **`.github/workflows/`**: CI/CD pipelines building and testing the Android APK (`github` flavor) and AAB (`play` flavor) on GitHub runners.

Read [PLAN.md](PLAN.md) before modifying architecture, wire protocol, or build flavors.

## Setup, Build & Self-Verification Commands

### CLI (`cli/`) — Run Locally (Termux / Linux / VPS)
- Syntax check all JS modules:
  ```bash
  find cli -name "*.js" -print0 | xargs -0 -n1 node --check
  ```
- Run full unit & protocol test suite (Node built-in test runner):
  ```bash
  node --test cli/test/*.test.js
  ```
- Smoke check CLI help:
  ```bash
  node cli/bin/droidpilot.js --help
  ```

### Android (`android/`) — Run in GitHub Actions CI ONLY
- Debug lint, unit tests, and APK builds (run inside `android/` via CI `setup-gradle`):
  ```bash
  gradle :app:lintGithubDebug :app:lintPlayDebug :app:testGithubDebugUnitTest :app:testPlayDebugUnitTest :app:assembleGithubDebug :app:assemblePlayDebug --no-daemon
  ```
- Release artifacts (CI release tags `v*`):
  ```bash
  gradle :app:assembleGithubRelease :app:bundlePlayRelease --no-daemon
  ```

## Must-Follow Rules (Hard Constraints)

1. **Zero External Dependencies in `cli/`**:
   - Use strictly pure Node.js ESM (`"type": "module"`) and built-in `node:*` modules (`node:http`, `node:crypto`, `node:net`, `node:fs/promises`, `node:util`, `node:test`, etc.).
   - Never add third-party `npm` runtime dependencies (no `ws`, `express`, `commander`, `axios`, etc.).
2. **Never Install Heavy Android/Build Toolchains on Termux**:
   - Do **not** run `pkg install` / `apt` / `sdkmanager` for Java/JDK, Gradle, Android SDK, NDK, or heavy packages in Termux (bandwidth/device constraint: 1GB/day mobile data and mobile device performance).
   - Verify Android code via GitHub Actions (`git` push + `gh` CLI workflow inspection), never by compiling Gradle locally on Termux.
3. **No Python Code**:
   - This repository uses **Node.js ESM** (`cli/`) and **Kotlin** (`android/`). Do not add Python source files.
4. **Accessibility-First Automation**:
   - Do not rely on `adb`, `rish`/Shizuku, or root. All screen tapping, swiping, pinch/zoom, and multi-touch gestures must execute via Android `AccessibilityService.dispatchGesture()`.
   - Screenshots default to Android 11+ `AccessibilityService.takeScreenshot()`, with `MediaProjection` reserved for `< API 30` fallback and `AudioPlaybackCapture`.
5. **Dual Build Flavor Isolation (`github` vs `play`)**:
   - `MANAGE_EXTERNAL_STORAGE` must exist **only** in the `github` flavor manifest/code paths.
   - The `play` flavor (`.aab`) must use Scoped Storage / Storage Access Framework (SAF) exclusively.
6. **Agent-Ready File Outputs**:
   - Default capture output directory is `./screenshots_droidC/` in the caller's current working directory (override via `--out-dir`).
   - Every `screenshot` command must write both the PNG image and its paired UI element coordinates JSON file, and support `--json` machine-readable stdout.
7. **Feature Branch Workflow (Mandatory Before Every Update)**:
   - Never commit new features, enhancements, or bug fixes directly onto `main`.
   - Before starting any new feature or update, always create a dedicated branch from `main` (e.g., `git checkout -b feat/<name>`, `fix/<name>`, or `docs/<name>`).
   - Commit, push the branch to GitHub (`git push -u origin <branch>`), verify local CLI tests + GitHub Actions CI pass on that branch, and only then merge cleanly into `main`.

## Security & Scope Boundaries

- **Default Localhost Bind**: `droidpilot serve` must bind to `127.0.0.1` by default; public/VPS exposure requires explicit `--host 0.0.0.0` (recommended behind TLS `wss://` reverse proxy).
- **Mandatory Challenge-Response Auth**: Never accept unauthenticated WebSocket control commands. Verify connections via single-use pairing code + HMAC-SHA256 nonce challenge using constant-time comparison (`crypto.timingSafeEqual`), then rotate to an ephemeral session token.
- **No Secrets in Git**: Never commit `.jks`/`.keystore` files, signing passwords, `.env` files, or pairing tokens. Release signing relies solely on GitHub Actions Secrets.
- **On-Device Kill-Switch**: Preserve the Android app's persistent foreground notification with 1-tap **Pause** and **Disconnect** controls, plus the optional sensitive-action confirmation gate.

## Code Conventions

- Keep CLI modules small, single-purpose, and cleanly separated (`ws/`, `ipc/`, `commands/`, `protocol/`, `auth/`).
- Validate every incoming/outgoing WebSocket and IPC payload against explicit protocol message schemas; return structured error codes rather than crashing the daemon.
- Always run `node --test` and `node --check` after any `cli/` change before concluding work.
