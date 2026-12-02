#!/usr/bin/env bash
# GOLOS e2e (K19, K21): everything that runs while the emulator is up (golos-emulator.yml, inside
# reactivecircus/android-emulator-runner).
#
#   bash golos/e2e/emulator/run_emulator.sh <debug.apk> <output dir>
#
# DESTRUCTIVE, EMULATOR ONLY: the flows clear the GOLOS app's data (Maestro clearState = pm clear), the script changes
# the device locale as root and restarts the framework. require_emulator.sh refuses (exit 3) before anything is
# changed unless exactly one device is online and it is an emulator (ro.kernel.qemu=1). For the owner's phone there
# is the safe suite golos/e2e/phone (PHONE-TEST.md).
#
# Steps: emulator check -> device locale ru-RU -> install the APK -> permissions of the installed app -> Maestro flows
# (golos/e2e/emulator/flows, each with a screen recording) -> navigation flows (golos/e2e/emulator/screens), a
# uiautomator dump of each screen -> accessibility and switch checks on the dumps -> the safe phone suite against this
# emulator, with the app's settings files compared before and after -> logcat and crash buffer.
# Each check writes <output>/results/<check>.status (first line pass|fail); verdict.py turns them into the run's
# result after the emulator is gone. This script itself fails only when the run cannot happen at all (not an
# emulator, no device, the APK does not install), so the recordings, dumps and logs are always uploaded.
set -uo pipefail

APK=${1:?usage: run_emulator.sh <debug.apk> <output dir>}
OUT=${2:?usage: run_emulator.sh <debug.apk> <output dir>}
PKG=com.golosai.app  # GOLOS K25: application id
E2E=$(cd "$(dirname "$0")" && pwd)
CHECKS=$(cd "$E2E/.." && pwd)
RES="$OUT/results"

# First of all: an emulator, or nothing at all.
# shellcheck source=require_emulator.sh
. "$E2E/require_emulator.sh"
golos_require_emulator || { echo "run_emulator.sh: not an emulator, nothing done" >&2; exit 3; }

mkdir -p "$OUT"/{flows,screens,dumps,video,logs,phone} "$RES"

log() { echo "::group::$*" 2>/dev/null; echo "== $*"; }
endlog() { echo "::endgroup::"; }
status() { # status <check> pass|fail [details...]
    local check=$1 result=$2
    shift 2
    { echo "$result"; printf '%s\n' "$@"; } > "$RES/$check.status"
    echo "-- $check: $result $*"
}
sh_() { adb shell "$@" | tr -d '\r'; }

boot_completed() { [ "$(sh_ getprop sys.boot_completed 2>/dev/null)" = "1" ]; }
wait_boot() { # wait_boot <seconds>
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

# ---------------------------------------------------------------------------------------------------------------
log "Device"
adb devices -l
wait_boot 300 || { echo "device did not finish booting"; exit 1; }
{
    echo "model: $(sh_ getprop ro.product.model)"
    echo "android: $(sh_ getprop ro.build.version.release) (API $(sh_ getprop ro.build.version.sdk))"
    echo "abi: $(sh_ getprop ro.product.cpu.abi)"
    echo "build: $(sh_ getprop ro.build.fingerprint)"
} | tee "$OUT/logs/device.txt"
endlog

# ---------------------------------------------------------------------------------------------------------------
log "Locale ru-RU"
# The app follows the device language (i18n/Lang.kt). persist.sys.locale is read when the framework starts, so it is
# set as root and the framework restarted; sys.boot_completed is cleared first to wait for the new start.
if [ "$(sh_ getprop persist.sys.locale)" != "ru-RU" ]; then
    adb root >/dev/null 2>&1 || true
    sleep 2
    adb wait-for-device
    sh_ setprop persist.sys.locale ru-RU
    sh_ setprop sys.boot_completed 0 || true
    sh_ setprop ctl.restart zygote
    sleep 10
    wait_boot 300 || echo "framework restart took too long"
fi
sleep 5
sh_ input keyevent 82 >/dev/null 2>&1 || true
locale=$(sh_ getprop persist.sys.locale)
echo "persist.sys.locale=$locale"
if [ "$locale" = "ru-RU" ]; then status locale pass "persist.sys.locale=$locale"; else status locale fail "persist.sys.locale=$locale"; fi
endlog

# ---------------------------------------------------------------------------------------------------------------
log "Install"
adb install -r "$APK" 2>&1 | tee "$OUT/logs/install.txt"
if ! sh_ pm path "$PKG" | grep -q package:; then
    echo "the APK did not install"
    exit 1
fi
sh_ dumpsys package "$PKG" > "$OUT/logs/dumpsys-package.txt"
grep -E "versionName|versionCode" "$OUT/logs/dumpsys-package.txt" | head -2
endlog

# ---------------------------------------------------------------------------------------------------------------
log "Permissions of the installed app"
aapt2=$(ls -1 "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/nonexistent}}"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1)
aapt_args=()
if [ -n "$aapt2" ]; then
    "$aapt2" dump permissions "$APK" > "$OUT/logs/aapt2-permissions.txt" 2>&1 && aapt_args=(--aapt "$OUT/logs/aapt2-permissions.txt")
fi
if python3 -I "$CHECKS/check_permissions.py" --dumpsys "$OUT/logs/dumpsys-package.txt" "${aapt_args[@]}" --report "$OUT/permissions.md"; then
    status permissions pass "see permissions.md"
else
    status permissions fail "see permissions.md"
fi
endlog

# ---------------------------------------------------------------------------------------------------------------
adb logcat -c || true
adb logcat -v threadtime > "$OUT/logs/logcat.txt" 2>&1 &
LOGCAT_PID=$!

maestro_test() { # maestro_test <flow.yaml> <output dir> <junit.xml>
    timeout 900 maestro --device "$ANDROID_SERIAL" test "$1" --format junit --output "$3" --test-output-dir "$2" 2>&1 | tee "$2.log"
    return "${PIPESTATUS[0]}"
}
stop_maestro_driver() {
    # The Maestro driver holds UiAutomation; uiautomator dump needs it free.
    sh_ am force-stop dev.mobile.maestro.test >/dev/null 2>&1 || true
    sh_ am force-stop dev.mobile.maestro >/dev/null 2>&1 || true
    sleep 2
}

log "Maestro flows"
: > "$RES/flows.tsv"
flows_failed=0
for flow in "$E2E"/flows/*.yaml; do
    name=$(basename "$flow" .yaml)
    echo "---- $name"
    mkdir -p "$OUT/flows/$name"
    sh_ rm -f "/sdcard/$name.mp4" >/dev/null 2>&1
    # Best effort: an emulator without a video encoder records nothing, which does not fail the flow.
    adb shell screenrecord --bit-rate 4000000 --time-limit 180 "/sdcard/$name.mp4" > "$OUT/logs/screenrecord-$name.txt" 2>&1 &
    rec=$!
    sleep 1
    maestro_test "$flow" "$OUT/flows/$name" "$OUT/flows/$name.xml"
    rc=$?
    sh_ pkill -INT screenrecord >/dev/null 2>&1 || true
    wait "$rec" 2>/dev/null || true
    sleep 2
    adb pull "/sdcard/$name.mp4" "$OUT/video/$name.mp4" >/dev/null 2>&1 || echo "no recording for $name"
    if [ "$rc" -eq 0 ]; then printf '%s\tpass\n' "$name" >> "$RES/flows.tsv"; else printf '%s\tfail (exit %s)\n' "$name" "$rc" >> "$RES/flows.tsv"; flows_failed=1; fi
    # A failed flow leaves its last screen: keep a picture and a dump of it, and print the dump's names to the log.
    if [ "$rc" -ne 0 ]; then
        adb exec-out screencap -p > "$OUT/flows/$name-failed-screen.png" 2>/dev/null || true
        stop_maestro_driver
        if timeout 60 adb shell uiautomator dump /sdcard/golos-dump.xml 2>&1 | grep -q "dumped to" && \
            adb pull /sdcard/golos-dump.xml "$OUT/flows/$name-failed-screen.xml" >/dev/null; then
            echo "---- last screen of $name:"
            python3 -I "$CHECKS/check_a11y.py" --texts "$OUT/flows/$name-failed-screen.xml" || true
        fi
    fi
done
cat "$RES/flows.tsv"
if [ "$flows_failed" -eq 0 ]; then status flows pass "$(tr '\t' ' ' < "$RES/flows.tsv")"; else status flows fail "$(tr '\t' ' ' < "$RES/flows.tsv")"; fi
endlog

# ---------------------------------------------------------------------------------------------------------------
log "Screens: navigation and uiautomator dumps"
: > "$RES/screens.tsv"
nav_failed=0
for flow in "$E2E"/screens/*.yaml; do
    name=$(basename "$flow" .yaml)
    echo "---- $name"
    mkdir -p "$OUT/screens/$name"
    maestro_test "$flow" "$OUT/screens/$name" "$OUT/screens/$name.xml"
    rc=$?
    stop_maestro_driver
    dumped=0
    for attempt in 1 2 3; do
        sh_ rm -f /sdcard/golos-dump.xml >/dev/null 2>&1
        if timeout 60 adb shell uiautomator dump /sdcard/golos-dump.xml 2>&1 | tr -d '\r' | grep -q "dumped to"; then
            adb pull /sdcard/golos-dump.xml "$OUT/dumps/$name.xml" >/dev/null && dumped=1 && break
        fi
        sleep 3
    done
    adb exec-out screencap -p > "$OUT/dumps/$name.png" 2>/dev/null || true
    if [ "$rc" -ne 0 ]; then nav_failed=1; fi
    printf '%s\tnavigation=%s\tdump=%s\n' "$name" "$([ "$rc" -eq 0 ] && echo ok || echo "fail(exit $rc)")" "$([ "$dumped" -eq 1 ] && echo ok || echo missing)" >> "$RES/screens.tsv"
done
cat "$RES/screens.tsv"
endlog

# ---------------------------------------------------------------------------------------------------------------
log "Accessibility"
dumps=("$OUT"/dumps/*.xml)
if [ -e "${dumps[0]}" ] && python3 -I "$CHECKS/check_a11y.py" --package "$PKG" --report "$OUT/a11y.md" --json "$OUT/a11y.json" "${dumps[@]}"; then
    a11y_ok=1
else
    a11y_ok=0
fi
missing_dumps=$(grep -c "dump=missing" "$RES/screens.tsv" || true)
if [ "$a11y_ok" -eq 1 ] && [ "$nav_failed" -eq 0 ] && [ "$missing_dumps" -eq 0 ]; then
    status a11y pass "see a11y.md" "$(tr '\t' ' ' < "$RES/screens.tsv")"
else
    status a11y fail "see a11y.md; navigation failed: $nav_failed; missing dumps: $missing_dumps" "$(tr '\t' ' ' < "$RES/screens.tsv")"
fi
endlog

log "Switch states in the dumps"
switch_dumps=()
for s in settings-voice settings-privacy settings-top settings-bottom nudges; do [ -f "$OUT/dumps/$s.xml" ] && switch_dumps+=("$OUT/dumps/$s.xml"); done
switch_rc=1
if [ "${#switch_dumps[@]}" -gt 0 ]; then
    # The defaults of 0.2.1 (check_switches.DEFAULTS): voice confirmation on, only local voice on (K20), cloud off,
    # place lookups on the internet off (K20).
    python3 -I "$CHECKS/check_switches.py" --defaults 0.2.1 \
        "${switch_dumps[@]}" > "$OUT/switches.txt" 2>&1
    switch_rc=$?
else
    echo "no settings dumps" > "$OUT/switches.txt"
fi
cat "$OUT/switches.txt"
if [ "$switch_rc" -eq 0 ]; then status switches pass "$(cat "$OUT/switches.txt")"; else status switches fail "$(cat "$OUT/switches.txt")"; fi
endlog

# ---------------------------------------------------------------------------------------------------------------
log "Safe phone suite against the emulator"
# golos/e2e/phone is what the owner runs on his phone. Here it runs against the emulator, on an app in its usual state
# (started, the voice models offer answered), and must leave the app's settings files exactly as they were.
maestro_test "$E2E/common/start.yaml" "$OUT/phone/start" "$OUT/phone/start.xml" > /dev/null
stop_maestro_driver
app_state() { # md5 of the app's settings files (DataStore and shared_prefs), as root
    adb root >/dev/null 2>&1 || true
    adb wait-for-device
    sh_ "find /data/data/$PKG/files/datastore /data/data/$PKG/shared_prefs -type f -exec md5sum {} + 2>/dev/null | sort -k2"
}
app_state > "$OUT/phone/state-before.txt"
python3 -I "$CHECKS/phone/run_phone.py" --yes --serial "$ANDROID_SERIAL" --out "$OUT/phone/run" 2>&1 | tee "$OUT/phone/run.log"
phone_rc=${PIPESTATUS[0]}
app_state > "$OUT/phone/state-after.txt"
echo "settings files before / after:"
cat "$OUT/phone/state-before.txt"
if [ "$phone_rc" -eq 0 ]; then status phone pass "run_phone.py exit 0, see phone/run/REPORT.md"; else status phone fail "run_phone.py exit $phone_rc, see phone/run.log"; fi
if [ -s "$OUT/phone/state-before.txt" ] && cmp -s "$OUT/phone/state-before.txt" "$OUT/phone/state-after.txt"; then
    status phone-state pass "the app's settings files are unchanged ($(wc -l < "$OUT/phone/state-before.txt") files)"
else
    status phone-state fail "settings files changed or not readable:" "$(diff "$OUT/phone/state-before.txt" "$OUT/phone/state-after.txt" | head -20)"
fi
endlog

# ---------------------------------------------------------------------------------------------------------------
log "Logs"
kill "$LOGCAT_PID" 2>/dev/null || true
adb logcat -d -b crash > "$OUT/logs/logcat-crash.txt" 2>&1 || true
# A crash of the app (not of Maestro's own driver) during the run.
if grep -A3 "FATAL EXCEPTION" "$OUT/logs/logcat-crash.txt" "$OUT/logs/logcat.txt" 2>/dev/null | grep -q "Process: $PKG\b"; then
    status crashes fail "$(grep -A8 "FATAL EXCEPTION" "$OUT/logs/logcat-crash.txt" | head -40)"
else
    status crashes pass "no FATAL EXCEPTION of $PKG in logcat"
fi
ls -la "$OUT/video" "$OUT/dumps" | head -60
# upload-artifact refuses names with " : < > | * ? (Maestro names folders after flows and commands).
find "$OUT" -depth -name '*[":<>|*?]*' | while IFS= read -r path; do
    mv -- "$path" "$(dirname "$path")/$(basename "$path" | tr '":<>|*?' '_______')"
done
endlog
exit 0
