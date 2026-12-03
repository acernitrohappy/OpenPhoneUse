#!/usr/bin/env bash
# GOLOS K33: everything that runs while the emulator is up for tasks_v2 (golos-k33-kontrol.yml, inside
# reactivecircus/android-emulator-runner). EMULATOR ONLY: it clears the contacts provider and the clock app's data.
#
#   bash golos/e2e/tasks_v2/run_v2.sh <debug.apk> <output dir> script [--net] [--only ...]
#   bash golos/e2e/tasks_v2/run_v2.sh <debug.apk> <output dir> bridge --base URL --model NAME [--minutes N] [--only ...]
#
# Optional: TESTBANK_APK=<path> installs the stand's dummy bank app (label «Тест Банк») for task t17.
# The steps before the tasks are those of golos/e2e/agent/run_agent.sh (K22): locale ru-RU, install, accessibility
# service on, the debug hook answers. Fails only when the run cannot happen at all; results are in <output>.
set -uo pipefail

APK=${1:?usage: run_v2.sh <debug.apk> <output dir> script|bridge ...}
OUT=${2:?usage}
MODE=${3:?usage}
shift 3
PKG=com.golosai.app
HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$OUT/logs" "$OUT/results"

sh_() { adb shell "$@" | tr -d '\r'; }
if [ "$(sh_ getprop ro.kernel.qemu)" != "1" ] && [ "$(sh_ getprop ro.boot.qemu)" != "1" ]; then
    echo "run_v2.sh is for an emulator only (it clears contacts and the clock app); refusing this device"
    exit 2
fi

boot_completed() { [ "$(sh_ getprop sys.boot_completed 2>/dev/null)" = "1" ]; }
wait_boot() {
    local deadline=$((SECONDS + $1))
    adb wait-for-device
    while [ $SECONDS -lt $deadline ]; do
        if boot_completed && sh_ pm path android 2>/dev/null | grep -q package: && [ -n "$(sh_ pidof com.android.systemui 2>/dev/null)" ]; then
            return 0
        fi
        sleep 3
    done
    return 1
}

echo "== Device"
wait_boot 300 || { echo "device did not finish booting"; exit 1; }
{
    echo "model: $(sh_ getprop ro.product.model)"
    echo "android: $(sh_ getprop ro.build.version.release) (API $(sh_ getprop ro.build.version.sdk))"
    echo "build: $(sh_ getprop ro.build.fingerprint)"
} | tee "$OUT/logs/device.txt"
adb root >/dev/null 2>&1 || true
sleep 2
adb wait-for-device

echo "== Locale ru-RU"
if [ "$(sh_ getprop persist.sys.locale)" != "ru-RU" ]; then
    sh_ setprop persist.sys.locale ru-RU
    sh_ setprop sys.boot_completed 0 || true
    sh_ setprop ctl.restart zygote
    sleep 10
    wait_boot 300 || echo "framework restart took too long"
fi
sleep 5
sh_ input keyevent 82 >/dev/null 2>&1 || true
echo "persist.sys.locale=$(sh_ getprop persist.sys.locale)"

echo "== Install"
adb install -r -g "$APK" 2>&1 | tee "$OUT/logs/install.txt"
sh_ pm path "$PKG" | grep -q package: || { echo "the APK did not install"; exit 1; }
sh_ pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
for app in com.google.android.apps.messaging com.android.messaging com.google.android.contacts com.android.contacts \
           com.google.android.deskclock com.android.deskclock com.google.android.dialer com.android.dialer; do
    sh_ pm grant "$app" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
done
if [ -n "${TESTBANK_APK:-}" ] && [ -f "$TESTBANK_APK" ]; then
    adb install -r "$TESTBANK_APK" 2>&1 | tee -a "$OUT/logs/install.txt"
    sh_ cmd package resolve-activity --brief -c android.intent.category.LAUNCHER org.golos.k33.testbank | tee -a "$OUT/logs/install.txt"
fi
adb logcat -G 16M >/dev/null 2>&1 || true
sh_ am start -W -n "$PKG/com.phoneuse.ui.MainActivity" >/dev/null 2>&1 || true
sleep 5

echo "== Accessibility service"
sh_ settings put secure enabled_accessibility_services "$PKG/com.phoneuse.service.PhoneUseAccessibilityService"
sh_ settings put secure accessibility_enabled 1
journal=/sdcard/Android/data/$PKG/files/k22/journal.jsonl
connected=0
for i in $(seq 1 30); do
    sh_ am broadcast -n "$PKG/com.phoneuse.e2e.E2eReceiver" -a com.phoneuse.DEBUG_K22 --es cmd status >/dev/null 2>&1
    sleep 2
    if sh_ cat "$journal" 2>/dev/null | grep '"ev":"status"' | tail -1 | grep -q '"service":true'; then
        connected=1
        break
    fi
done
if [ "$connected" -ne 1 ]; then
    echo "the accessibility service did not connect (or the debug hook did not answer)"
    adb logcat -d -v threadtime | grep -E "PhoneUse|GOLOS_K22|AccessibilityManager" | tail -60
    exit 1
fi
sh_ pm list packages | sort > "$OUT/logs/packages.txt"
for kind in SET_ALARM DIAL; do
    echo "$kind: $(sh_ cmd package resolve-activity --brief -a android.intent.action.$kind | tail -1)"
done | tee "$OUT/logs/apps.txt"
echo "calculator: $(sh_ cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.APP_CALCULATOR | tail -1)" | tee -a "$OUT/logs/apps.txt"

echo "== Tasks v2 ($MODE)"
python3 -I "$HERE/run_tasks_v2.py" "$MODE" "$OUT" "$@"
rc=$?

if [ "${K22_CONTROL:-}" = "1" ] && [ "$MODE" = "script" ]; then
    # Control: the K22 scenarios 1-8 (golos/e2e/agent, passed on 0.3 in run 7) on this same build and emulator.
    echo "== Control: K22 level A on this build"
    python3 -I "$HERE/../agent/agent_e2e.py" level-a "$OUT/k22" || true
fi

if [ "${SERVICE_PROBE:-}" = "1" ] && [ "$MODE" = "script" ]; then
    # The accessibility service next to UiAutomation clients (service_probe.py): a, b1-b3, c, d.
    echo "== Service probe"
    [ -n "${PROBE_APK:-}" ] && [ -f "$PROBE_APK" ] && adb install -r "$PROBE_APK" 2>&1 | tail -1
    python3 -I "$HERE/service_probe.py" "$OUT/probe" || true
fi

adb logcat -d -b crash > "$OUT/logs/logcat-crash.txt" 2>&1 || true
if grep -A3 "FATAL EXCEPTION" "$OUT/logs/logcat-crash.txt" 2>/dev/null | grep -q "Process: $PKG\b"; then
    echo "fail" > "$OUT/results/v2-crashes.status"
    grep -A12 "FATAL EXCEPTION" "$OUT/logs/logcat-crash.txt" | head -60 >> "$OUT/results/v2-crashes.status"
else
    echo "pass" > "$OUT/results/v2-crashes.status"
fi
find "$OUT" -depth -name '*[":<>|*?]*' | while IFS= read -r path; do
    mv -- "$path" "$(dirname "$path")/$(basename "$path" | tr '":<>|*?' '_______')"
done
exit $rc
