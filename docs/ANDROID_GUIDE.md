# Android Companion Guide (`dev.omnipilot.app` v1.0.1)

OmniPilot for Android (`minSdk = 26` / Android 8.0, `targetSdk = 35` / Android 15) works **without ADB, Shizuku, or root**. It combines two complementary engines over a single WebSocket connection:
1. **Built-in In-App WebView Browser Mode** (zero Accessibility, MediaProjection, or IME permissions needed)
2. **Native Android OS Automation** (`AccessibilityService`, optional `OmniPilotImeService` keyboard, `MediaProjection` + `AudioPlaybackCapture`, and flavor-isolated file access)

---

## 1. Hybrid Automation Modes (`Auto` / `WebView Only` / `Native Only`)

Choose your mode on the `Home` screen under **AUTOMATION MODE & WEBVIEW ENGINE** (persisted across restarts and broadcast live via `device_status`):

| Mode | General Commands (`screenshot`, `ui-tree`, `tap`, `click`, `move`, `scroll`, `swipe`, `pinch`, `gesture`, `multi-tap`, `joystick`, `two-finger-swipe`, `rotate`, `combo`, `type`, `key`, `open-url`) | `omnic browser ...` & `screenshot --method webview` | `omnic launch` & `--method accessibility\|projection` |
| :--- | :--- | :--- | :--- |
| **`Auto`** *(default)* | Uses **Native OS** when Accessibility is **ON**; automatically routes to **In-App WebView** when Accessibility is **OFF** | Always routes to **In-App WebView** | Native OS (returns `ERR_ACCESSIBILITY_DISABLED` if Accessibility is OFF) |
| **`WebView Only`** | Always routes to **In-App WebView** (zero Accessibility/IME/Projection needed) | Always routes to **In-App WebView** | Returns `ERR_UNSUPPORTED` |
| **`Native Only`** | Always routes to **Native OS** (requires Accessibility / MediaProjection) | Returns `ERR_UNSUPPORTED` | Native OS |

System commands (`device-info`, `clipboard`, `audio`, `files`) always execute natively; `windows` and `shell` always return `ERR_UNSUPPORTED` on Android.

---

## 2. Permission Matrix

| Feature | In-App WebView Mode | Native Android OS Mode |
| :--- | :--- | :--- |
| **Background Execution & Kill-Switch** | Foreground Service + Persistent Notification (`POST_NOTIFICATIONS` on Android 13+) | Foreground Service + Persistent Notification |
| **Screen Capture (`screenshot`)** | **None** (`WebViewTabManager` software `Canvas` capture) | `AccessibilityService` on Android 11+ (`API 30+`); `MediaProjection` on Android 8–10 or `--method projection` |
| **UI Coordinates (`ui-tree`)** | **None** (`WebViewDomBridge` DOM + open Shadow DOM) | `AccessibilityService` (`PilotAccessibilityService`) |
| **Taps, Swipes, Multi-Touch, Joystick** | **None** (`WebViewDomBridge` synthetic Pointer/Touch/Mouse events) | `AccessibilityService.dispatchGesture()` (up to 10 concurrent strokes, 20 chained segments) |
| **Keyboard Combos (`CTRL+W`, `F1..F24`)** | **None** (native browser shortcuts + DOM `KeyboardEvent`) | Optional **OmniPilot Keyboard** (`OmniPilotImeService`); Accessibility fallback covers global keys, media keys, `ENTER`/`ESCAPE`/`TAB`/`DPAD_*`/arrows, and `CTRL+A/C/V/X` |
| **Internal Audio (`audio --source internal`)** | `MediaProjection` + `RECORD_AUDIO` | `MediaProjection` + `RECORD_AUDIO` |
| **Files (`files ls/read/write/mkdir`)** | `github`: `MANAGE_EXTERNAL_STORAGE`; `play`: SAF folder picker | `github`: `MANAGE_EXTERNAL_STORAGE`; `play`: SAF folder picker |

---

## 3. Built-in In-App WebView Engine & `BrowserScreen`

Switching to the bottom **Browser** tab (or tapping **Open Browser**) opens `BrowserScreen`, backed by the service-retained `WebViewTabManager`:

- **Service-Retained Lifecycle:** Up to **`MAX_TABS = 10`** live `WebView` instances are retained inside `PilotForegroundService` using `MutableContextWrapper` so tabs persist when you switch back to `Home` or background the app, without leaking `Activity` contexts.
- **Multi-Tab UI:** Tab strip with active indicator & close buttons (`X/10`), `http://`/`https://` URL bar, **Back / Forward / Reload** buttons, **Desktop UA: ON/OFF** chip (switches to a desktop Chrome User-Agent and reloads), blocked-URL warning banner, and an on-screen **Pause / Resume & Disconnect** kill-switch banner.
- **Exact Coordinate Alignment:**
  - Offscreen or scrolled tabs are measured/laid out, rendered with `Canvas.translate(-scrollX, -scrollY)`, and queried through `WebViewDomBridge` using `window.visualViewport` scale/offsets so `elements[].bounds` and `center` align 1:1 with the PNG screenshot.
- **Supported `omnic browser` Subcommands (`--target android`):**
  - `tabs`, `new-tab [--url]`, `close-tab [--tab-id]`, `back [--tab-id]`, `forward [--tab-id]`, `reload [--tab-id]`, `eval --script "<js>" [--tab-id]` (only when **Allow Browser Eval** is toggled ON).

### WebView Security Hardening (`UrlPolicy` & `WebSettings`)
- **`UrlPolicy`:** Allows **only `http://` and `https://`** URLs with valid hosts (`about:blank` permitted only in subframes). Explicitly blocks `file://`, `content://`, `intent://`, `javascript:`, `vbscript:`, `data:`, whitespace, and control characters across the URL bar, `open-url`, `browser new-tab`, and `shouldOverrideUrlLoading`.
- **Hardened `WebSettings` & `WebChromeClient`:** `allowFileAccess = false`, `allowContentAccess = false`, `allowFileAccessFromFileURLs = false`, `allowUniversalAccessFromFileURLs = false`, `databaseEnabled = false`, `javaScriptCanOpenWindowsAutomatically = false`, `setSupportMultipleWindows(false)`, `MIXED_CONTENT_NEVER_ALLOW`, `safeBrowsingEnabled = true`, denies geolocation & WebRTC `PermissionRequest`s, blocks `onCreateWindow` / `onShowFileChooser`, and cancels JS `alert`/`confirm`/`prompt` dialogs.
- **`Allow Browser Eval`:** Default **OFF**. When enabled, executes JS (including async Promises) only after `SafetyGate` confirmation if **Confirm sensitive actions** is ON, and aborts immediately if paused.

### Honest Android WebView Caveats
1. **Isolated Session vs External Chrome:** The in-app WebView uses OmniPilot's app-private cookie store and DOM storage; logins inside your external Chrome browser are not shared automatically.
2. **Strict OAuth / Login Providers:** Certain sites (such as Google Sign-In) block embedded WebViews via policy or User-Agent checks. Toggling **Desktop UA: ON** may help on some websites, while strict providers may still require using Chrome in Native Accessibility mode.
3. **Hardware DRM Video:** Protected DRM media streams render blank in software `Canvas` captures (`View.draw(Canvas)`).

---

## 4. Android 13+ "Allow Restricted Settings" Guide

When sideloading `app-github-release.apk` on Android 13+, the OS hides the Accessibility toggle until restricted settings are unlocked:

1. Open **Settings -> Apps -> OmniPilot** (or tap **Android 13+ Restricted Settings Guide -> Open App Info** in the app).
2. Tap the **3-dot menu (`⋮`)** at the top right -> **Allow restricted settings**.
3. Return to OmniPilot -> tap **Accessibility Service** -> enable **OmniPilot Automation Bridge**.

---

## 5. Build Flavors (`github` vs `play`)

| Flavor | Output Artifact | Storage Permission | Implementation |
| :--- | :--- | :--- | :--- |
| **`github`** | `app-github-release.apk` | `MANAGE_EXTERNAL_STORAGE` (full `/sdcard/` access) | `android/app/src/github/` |
| **`play`** | `app-play-release.aab` | **None** — Scoped Storage / SAF (`ACTION_OPEN_DOCUMENT_TREE`) | `android/app/src/play/` |
