#!/usr/bin/env bash
# GOLOS K22: everything that runs while the emulator is up (golos-agent-e2e.yml, inside
# reactivecircus/android-emulator-runner). Also usable by hand against one connected emulator.
#
#   bash golos/e2e/agent/run_agent.sh <debug.apk> <output dir> level-a
#   bash golos/e2e/agent/run_agent.sh <debug.apk> <output dir> level-b <base url> <model> [minutes]
#   bash golos/e2e/agent/run_agent.sh <debug.apk> <output dir> compare --models M --modes compact,full ...  (GOLOS K31)
#
# The APK must be a debug build made with -Pgolos.trace=true (the engine's action journal, logcat tag PU_TRACE).
# Steps: locale ru-RU -> install -> accessibility service on -> the debug hook answers -> a look at the contacts and
# SMS apps -> agent_e2e.py. Fails only when the run cannot happen at all; the scenario results are in
# <output>/results/agent-*.status for verdict_agent.py.
set -uo pipefail

APK=${1:?usage: run_agent.sh <debug.apk> <output dir> level-a|level-b ...}
OUT=${2:?usage}
LEVEL=${3:?usage}
PKG=com.golosai.app  # GOLOS K25: application id; classes and broadcast actions stay com.phoneuse.*
HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$OUT/logs" "$OUT/apps" "$OUT/results"

log() { echo "::group::$*" 2>/dev/null; echo "== $*"; }
endlog() { echo "::endgroup::"; }
sh_() { adb shell "$@" | tr -d '\r'; }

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

log "Device"
wait_boot 300 || { echo "device did not finish booting"; exit 1; }
{
    echo "model: $(sh_ getprop ro.product.model)"
    echo "android: $(sh_ getprop ro.build.version.release) (API $(sh_ getprop ro.build.version.sdk))"
    echo "build: $(sh_ getprop ro.build.fingerprint)"
} | tee "$OUT/logs/device.txt"
adb root >/dev/null 2>&1 || true
sleep 2
adb wait-for-device
endlog

log "Locale ru-RU"
# As in golos/e2e/run_emulator.sh (K19): the agent reads other apps' labels, so they must be the Russian ones.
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
endlog

log "Install"
adb install -r -g "$APK" 2>&1 | tee "$OUT/logs/install.txt"
sh_ pm path "$PKG" | grep -q package: || { echo "the APK did not install"; exit 1; }
sh_ pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
# The apps under test would otherwise open with the system's notification question over their first screen.
for app in com.google.android.apps.messaging com.android.messaging com.google.android.contacts com.android.contacts; do
    sh_ pm grant "$app" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
done
adb logcat -G 16M >/dev/null 2>&1 || true
# The first start (app process, database) outside of any scenario.
sh_ am start -W -n "$PKG/com.phoneuse.ui.MainActivity" >/dev/null 2>&1 || true
sleep 5
endlog

log "Accessibility service"
# K25 changed the application id, not the classes: the service is still com.phoneuse.service.* (fixed in K31).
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
sh_ cat "$journal" 2>/dev/null | tail -3
sh_ settings get secure enabled_accessibility_services
if [ "$connected" -ne 1 ]; then
    echo "the accessibility service did not connect (or the debug hook did not answer)"
    adb logcat -d -v threadtime | grep -E "PhoneUse|GOLOS_K22|AccessibilityManager" | tail -60
    exit 1
fi
endlog

log "Apps under test (a look at their first screens)"
for kind in contacts sms; do
    if [ "$kind" = contacts ]; then
        pkg=$(sh_ cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.APP_CONTACTS | tail -1 | cut -d/ -f1)
    else
        pkg=$(sh_ cmd role get-role-holders android.app.role.SMS | cut -d';' -f1)
    fi
    echo "$kind: ${pkg:-none}"
    [ -n "$pkg" ] || continue
    sh_ monkey -p "$pkg" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
    sleep 6
    if timeout 60 adb shell uiautomator dump /sdcard/k22-dump.xml 2>&1 | grep -q "dumped to"; then
        adb pull /sdcard/k22-dump.xml "$OUT/apps/$kind.xml" >/dev/null
        python3 -I "$HERE/../check_a11y.py" --texts "$OUT/apps/$kind.xml" 2>/dev/null | head -40 || true
    fi
    adb exec-out screencap -p > "$OUT/apps/$kind.png" 2>/dev/null || true
    sh_ am force-stop "$pkg"
done
sh_ pm list packages | sort > "$OUT/logs/packages.txt"
endlog

log "Agent scenarios ($LEVEL)"
shift 3
if [ "$LEVEL" = compare ]; then
    # GOLOS K31: the model comparison stand (bench/compare_models.py), same device preparation as above.
    python3 -I "$HERE/../../../bench/compare_models.py" --out "$OUT/compare" "$@"
else
    python3 -I "$HERE/agent_e2e.py" "$LEVEL" "$OUT" "$@"
fi
rc=$?
endlog

adb logcat -d -b crash > "$OUT/logs/logcat-crash.txt" 2>&1 || true
if grep -A3 "FATAL EXCEPTION" "$OUT/logs/logcat-crash.txt" 2>/dev/null | grep -q "Process: $PKG\b"; then
    echo "fail" > "$OUT/results/agent-crashes.status"
    grep -A12 "FATAL EXCEPTION" "$OUT/logs/logcat-crash.txt" | head -60 >> "$OUT/results/agent-crashes.status"
else
    echo "pass" > "$OUT/results/agent-crashes.status"
    echo "no FATAL EXCEPTION of $PKG in the crash buffer" >> "$OUT/results/agent-crashes.status"
fi
find "$OUT" -depth -name '*[":<>|*?]*' | while IFS= read -r path; do
    mv -- "$path" "$(dirname "$path")/$(basename "$path" | tr '":<>|*?' '_______')"
done
exit $rc
