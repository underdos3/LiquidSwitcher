# Liquid Switcher — Developer Guide

This guide covers building, testing, deploying, and debugging Liquid Switcher on Android TV and Google TV devices.

---

## 🚀 Quick Start with Developer CLI (`./dev.sh`)

Liquid Switcher includes a unified developer CLI script (`./dev.sh`) that automates everyday development workflows.

### 1. Set Your TV IP Address
Before running `./dev.sh`, configure your target Android TV / Google TV device:

- **Option A (ADB Wi-Fi connection)**:
  Connect directly to your TV over Wi-Fi. `./dev.sh` will auto-detect your connected device:
  ```bash
  adb connect <TV_IP>:5555
  ```

- **Option B (Environment Variable)**:
  Export your TV's IP address in your current shell or add it to your `~/.zshrc` / `~/.bashrc`:
  ```bash
  export TV_DEVICE="<TV_IP>:5555"
  ```
  *(You can also pass it inline for a single command: `TV_DEVICE="<TV_IP>:5555" ./dev.sh deploy`)*

### 2. Daily Development Workflow
```bash
# 1. Connect to TV over ADB Wi-Fi
adb connect <TV_IP>:5555

# 2. Fast-build, deploy, and ensure accessibility permissions
./dev.sh deploy

# 3. Test dock overlay on TV
./dev.sh trigger

# 4. Inject navigation or remote keys from terminal
./dev.sh next
./dev.sh key ok
./dev.sh dismiss
```

### CLI Command Reference

| Command | Arguments | Description |
|---|---|---|
| `./dev.sh deploy` | None | Fast-builds debug APK, installs to TV, and ensures accessibility service is bound. |
| `./dev.sh reload-accessibility` | None | Re-enables AccessibilityService if cached/unbound (without wiping settings). |
| `./dev.sh trigger` | None | Broadcasts overlay trigger intent (`TRIGGER_OVERLAY`) to open dock on TV. |
| `./dev.sh next` | None | Broadcasts `TRIGGER_NEXT` to cycle to next app. |
| `./dev.sh prev` | None | Broadcasts `TRIGGER_PREV` to cycle to previous app. |
| `./dev.sh dismiss` | None | Dismisses active dock overlay (`TRIGGER_DISMISS`). |
| `./dev.sh shot` | `[name]` | Captures clean TV screenshot to `captures/` and opens it locally. |
| `./dev.sh logs` | None | Streams color-filtered logcat for switcher and accessibility service. |
| `./dev.sh key` | `<key_name>` | Injects remote keyevent (`up`, `down`, `left`, `right`, `ok`, `back`, `menu`, `next`, `prev`). |
| `./dev.sh format` | None | Auto-formats Kotlin with Spotless + ktlint. |
| `./dev.sh test` | None | Runs local unit and Robolectric test suites. |
| `./dev.sh lint` | None | Runs Android Lint checks (`lintDebug`). |
| `./dev.sh clean` | None | Cleans build artifacts and local captures. |

---

## 🛠️ Manual Build & Installation

### 1. Build Debug APK
```bash
./gradlew assembleDebug
```
The output APK will be at `app/build/outputs/apk/debug/app-debug.apk`.

### 2. Sideload via ADB
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 3. Grant Accessibility Service Permissions
Liquid Switcher requires Android Accessibility permissions to intercept remote control keys:
```bash
adb shell settings put secure enabled_accessibility_services com.baris.tvappswitcher/.KeyInterceptorService
adb shell settings put secure accessibility_enabled 1
```

---

## 🧪 Testing & Code Hygiene

### Unit & Robolectric Tests
Liquid Switcher has comprehensive Robolectric and unit test suites covering configuration persistence, key interception logic, dock layout, and app sorting algorithms.

Run tests:
```bash
./dev.sh test
# or
./gradlew testDebugUnitTest
```

### Formatting & Linting
Run Spotless and ktlint:
```bash
./dev.sh format
# or
./gradlew spotlessApply
```

---

## 🏗️ Architecture & Component Overview

- **`KeyInterceptorService` (`AccessibilityService`)**:
  - Global key event capture (`onKeyEvent`) with microsecond bypass for standard navigation keys when dock is inactive or in live preview mode.
  - Broadcast receiver for external automation intents (`TRIGGER_OVERLAY`, `TRIGGER_NEXT`, `TRIGGER_PREV`, `TRIGGER_CONFIRM`, `TRIGGER_DISMISS`, `PREVIEW_OVERLAY`).
  - Exposes live preview helpers (`triggerLivePreview`, `dismissLivePreview`) so Switcher Look adjustments update the active overlay immediately without blocking settings D-Pad input.
- **`AppSwitcherOverlay`**:
  - Floating `WindowManager` view (`TYPE_ACCESSIBILITY_OVERLAY`).
  - Fluid spring physics magnification using dynamic `SpringAnimation`.
  - Translucent obsidian glass dock with custom specular shaders and drop shadows.
  - Live style preview mode (`showOrUpdatePreview` / `applyLiveStyleUpdates`) that updates scale, transparency, margin, dim, tooltip, and countdown bar in place with a 2.5s auto-dismiss timer.
- **`MainActivity` & Settings UI**:
  - Overscan-safe 4-tab 10-foot TV Navigation Rail (**Switching**, **Apps**, **Switcher Look**, **Shortcuts**).
  - **Apps** includes an inline horizontal switcher sequence strip; **Switcher Look** provides 4 full-width vertical sliders (`Dock Size`, `Transparency`, `Bottom Margin`, `Background Dim`) with locked horizontal bounds and live overlay feedback.
  - `ReorderAppsDialog` supports D-Pad **Grab & Move** (`OK` to grab, `Up`/`Down` to reorder live, `OK` to drop, `Back` to cancel).
- **`AppRepository`**:
  - Caches installed leanback TV apps asynchronously.
  - Monitors package install/uninstall/update broadcasts.
- **`ConfigManager`**:
  - Manages persisted preferences (`switch_delay_seconds`, `dock_scale_percent`, `dock_transparency_percent`, app ordering, direct key shortcuts).
- **`SoundCueHelper`**:
  - Low-latency sound pool for navigation feedback.
