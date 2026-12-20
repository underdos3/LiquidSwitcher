#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ -z "${TV_DEVICE:-}" ]]; then
    _CONNECTED="$(adb devices 2>/dev/null | grep -E '^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+:[0-9]+' | head -n1 | awk '{print $1}')"
    DEVICE="${_CONNECTED:-}"
else
    DEVICE="$TV_DEVICE"
fi
PACKAGE="com.baris.tvappswitcher"
SERVICE="${PACKAGE}/.KeyInterceptorService"
APK="${SCRIPT_DIR}/app/build/outputs/apk/debug/app-debug.apk"
CAPTURES_DIR="${SCRIPT_DIR}/captures"

# Returns 0 if the accessibility service is bound to AccessibilityManagerService.
# NOTE: never `am force-stop` this app -- AccessibilityManagerService caches crashed
# services and will refuse to rebind until the package is uninstalled.
cmd_service_bound() {
    adb -s "$DEVICE" shell dumpsys accessibility 2>/dev/null |
        grep -q "Service\[label=Liquid Switcher Service"
}

cmd_wait_for_service() {
    local attempts="${1:-15}"
    local i
    for ((i = 0; i < attempts; i++)); do
        if cmd_service_bound; then
            return 0
        fi
        sleep 1
    done
    return 1
}

# Append $SERVICE to enabled_accessibility_services without dropping other services
# (such as com.gathin.tvhome/com.gathin.tvhome.InputKeyService).
enable_accessibility_preserving_others() {
    local existing="${1:-}"
    local merged
    if [[ -z "$existing" ]]; then
        existing="$(adb -s "$DEVICE" shell settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r')"
    fi
    if [[ -z "$existing" || "$existing" == "null" ]]; then
        merged="$SERVICE"
    elif echo ":$existing:" | grep -qE ":(com\.baris\.tvappswitcher/(\.|com\.baris\.tvappswitcher\.)KeyInterceptorService):"; then
        merged="$existing"
    else
        merged="${existing}:${SERVICE}"
    fi
    adb -s "$DEVICE" shell settings put secure accessibility_enabled 1
    adb -s "$DEVICE" shell settings put secure enabled_accessibility_services "$merged"
}

# Re-enable the accessibility service, clearing a stale "crashed" cache if needed.
cmd_reload_accessibility() {
    ensure_device
    echo "🛡️  Re-enabling accessibility service..."

    local prev_services
    prev_services="$(adb -s "$DEVICE" shell settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r')"
    enable_accessibility_preserving_others "$prev_services"

    if cmd_wait_for_service; then
        echo "✅ Accessibility service is bound."
        return 0
    fi

    # AccessibilityManagerService keeps crashed services in a cache that clearing the
    # stored setting does not reset. Toggling the master switch and restarting the app
    # usually forces a rebind -- and unlike uninstalling, it preserves the user's
    # SharedPreferences, so every settings value survives.
    echo "⚠️  Service not bound -- toggling master switch to force a rebind..."
    adb -s "$DEVICE" shell am force-stop "$PACKAGE" >/dev/null 2>&1 || true
    adb -s "$DEVICE" shell settings put secure accessibility_enabled 0
    sleep 1
    enable_accessibility_preserving_others "$prev_services"

    if cmd_wait_for_service 20; then
        echo "✅ Accessibility service is bound."
        return 0
    fi

    # Last resort. This DESTROYS all app data (every settings value the user configured),
    # so it never happens without explicit consent.
    echo "❌ Still not bound. A reinstall is the only remaining fix, but it will"
    echo "    wipe all Liquid Switcher settings (keys, dock sizing, app selection)."
    read -r -p "    Reinstall anyway? [y/N] " reply
    if [[ ! "$reply" =~ ^[Yy]$ ]]; then
        echo "Aborted. Nothing was changed."
        return 1
    fi

    # `settings put ... ""` errors with "Bad arguments"; `delete` is the correct clear.
    adb -s "$DEVICE" shell settings delete secure enabled_accessibility_services >/dev/null 2>&1 || true
    adb -s "$DEVICE" uninstall "$PACKAGE" >/dev/null || true
    adb -s "$DEVICE" install -r "$APK" >/dev/null
    enable_accessibility_preserving_others "$prev_services"

    if cmd_wait_for_service 20; then
        echo "✅ Accessibility service is bound (settings were reset)."
        return 0
    fi

    echo "❌ Accessibility service still not bound. Check: ./dev.sh logs"
    return 1
}

ensure_device() {
    if [[ -z "$DEVICE" ]]; then
        echo "❌ Error: No TV device specified or connected."
        echo "Please connect via ADB first: adb connect <TV_IP>:5555"
        echo "Or set the TV_DEVICE environment variable: export TV_DEVICE=<TV_IP>:5555"
        exit 1
    fi
    if ! adb devices | grep -q "$DEVICE"; then
        echo "Connecting to TV at $DEVICE..."
        adb connect "$DEVICE" || true
    fi
}

cmd_deploy() {
    ensure_device
    echo "🔨 Building debug APK..."
    "${SCRIPT_DIR}/gradlew" assembleDebug

    echo "📲 Installing APK to $DEVICE..."
    adb -s "$DEVICE" install -r "$APK"

    echo "🛡️ Ensuring accessibility service is enabled..."
    # accessibility_enabled MUST be set before enabled_accessibility_services;
    # the reverse order silently no-ops and leaves the service unbound.
    enable_accessibility_preserving_others

    if cmd_wait_for_service; then
        echo "✅ Successfully deployed to TV!"
    else
        echo "⚠️  Deployed, but accessibility service is not bound yet."
        echo "   The dock will not appear until it binds. Try:"
        echo "     ./dev.sh reload-accessibility"
        exit 1
    fi
}

cmd_trigger() {
    ensure_device
    echo "🚀 Triggering dock overlay..."
    adb -s "$DEVICE" shell am broadcast -a "${PACKAGE}.TRIGGER_OVERLAY"
}

cmd_dismiss() {
    ensure_device
    echo "👋 Dismissing dock overlay..."
    adb -s "$DEVICE" shell am broadcast -a "${PACKAGE}.TRIGGER_DISMISS"
}

cmd_next() {
    ensure_device
    adb -s "$DEVICE" shell am broadcast -a "${PACKAGE}.TRIGGER_NEXT"
}

cmd_prev() {
    ensure_device
    adb -s "$DEVICE" shell am broadcast -a "${PACKAGE}.TRIGGER_PREV"
}

cmd_confirm() {
    ensure_device
    adb -s "$DEVICE" shell am broadcast -a "${PACKAGE}.TRIGGER_CONFIRM"
}

cmd_screenshot() {
    ensure_device
    local name="${1:-screenshot_$(date +%Y%m%d_%H%M%S)}"
    if [[ "$name" != /* ]]; then
        mkdir -p "$CAPTURES_DIR"
        name="${CAPTURES_DIR}/${name}"
    fi

    # `open` picks the app by extension, so always keep the .png suffix or it opens in TextEdit
    if [[ "$name" != *.png ]]; then
        name="${name}.png"
    fi

    echo "📸 Capturing TV screen..."
    adb -s "$DEVICE" shell "screencap -p /data/local/tmp/screen.png"
    adb -s "$DEVICE" pull /data/local/tmp/screen.png "$name"
    adb -s "$DEVICE" shell "rm -f /data/local/tmp/screen.png"
    echo "✅ Screenshot saved to $name"

    if [[ "$(uname)" == "Darwin" ]] && [[ "${OPEN:-1}" == "1" ]]; then
        open -a Preview "$name" 2>/dev/null || open "$name" 2>/dev/null || true
    fi
}

cmd_logs() {
    ensure_device
    echo "📋 Streaming TVAppSwitcher logs (Ctrl+C to stop)..."
    adb -s "$DEVICE" logcat -v color -s AppSwitcherOverlay KeyInterceptorService AppRepository LiquidDockView ConfigManager SoundCueHelper
}

cmd_key() {
    ensure_device
    local target="${1:-}"
    local lower_target
    lower_target="$(echo "$target" | tr '[:upper:]' '[:lower:]')"
    local code=""
    case "$lower_target" in
        up) code=19 ;;
        down) code=20 ;;
        left) code=21 ;;
        right) code=22 ;;
        ok|enter|center) code=23 ;;
        back) code=4 ;;
        menu) code=82 ;;
        next|chup) code=166 ;;
        prev|chdown) code=167 ;;
        home) code=3 ;;
        [0-9]*) code="$target" ;;
        *)
            echo "Usage: ./dev.sh key <up|down|left|right|ok|back|menu|next|prev|home|<code_number>>"
            return 1
            ;;
    esac
    echo "🎮 Sending keyevent $code ($target)..."
    adb -s "$DEVICE" shell input keyevent "$code"
}

cmd_clean() {
    echo "🧹 Cleaning Gradle build and local captures..."
    "${SCRIPT_DIR}/gradlew" clean
    rm -rf "$CAPTURES_DIR"
    echo "✅ Clean completed!"
}

cmd_format() {
    echo "✨ Formatting code with Spotless + ktlint..."
    "${SCRIPT_DIR}/gradlew" spotlessApply
}

cmd_test() {
    echo "🧪 Running unit tests..."
    "${SCRIPT_DIR}/gradlew" test
}

cmd_lint() {
    echo "🔍 Running lint..."
    "${SCRIPT_DIR}/gradlew" lintDebug
}

usage() {
    cat <<EOF
Usage: ./dev.sh <command> [arguments]

Commands:
  deploy, install   Build and install APK on TV, auto-enable accessibility service
  reload-accessibility
                    Re-enable accessibility service, clearing a stale crashed cache
  trigger, dock     Open dock overlay on TV
  dismiss           Dismiss dock overlay on TV
  next              Cycle to next app in dock
  prev              Cycle to prev app in dock
  confirm           Launch selected app in dock
  shot, screenshot  Take clean TV screenshot (saved to captures/ and opened)
  logs, logcat      Follow filtered TVAppSwitcher logcat in color
  key <name|code>   Send remote keyevent (up, down, left, right, ok, back, menu, next, prev)
  test              Run local unit tests
  lint              Run Android lint checks
  format            Auto-format Kotlin code with Spotless + ktlint
  clean             Clean build cache and screenshots

Environment Variables:
  TV_DEVICE         Target TV ADB address (e.g. export TV_DEVICE=<TV_IP>:5555)
  OPEN              Open screenshot after capture (1=yes, 0=no; default: 1)
EOF
}

case "${1:-}" in
    deploy|install) cmd_deploy ;;
    trigger|dock) cmd_trigger ;;
    dismiss) cmd_dismiss ;;
    next) cmd_next ;;
    prev) cmd_prev ;;
    confirm) cmd_confirm ;;
    shot|screenshot) shift; cmd_screenshot "${1:-}" ;;
    logs|logcat) cmd_logs ;;
    key) shift; cmd_key "${1:-}" ;;
    test) cmd_test ;;
    lint) cmd_lint ;;
    reload-accessibility) cmd_reload_accessibility ;;
    format) cmd_format ;;
    clean) cmd_clean ;;
    help|--help|-h|"") usage ;;
    *)
        echo "Unknown command: $1"
        usage
        exit 1
        ;;
esac
