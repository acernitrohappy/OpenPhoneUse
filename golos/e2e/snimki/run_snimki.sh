#!/usr/bin/env bash
# GOLOS K36: screenshots of GOLOS's own interface on the Android emulator, for the report and the owner.
#   light/  the setup wizard (every step), the home screen, the conversation list, Settings (top to bottom), Cloud,
#           My computer: the system in light mode;
#   dark/   the same in dark mode (`cmd uimode night yes`; the app follows the system by default);
#   shrift130/  the wizard, the home screen and Settings with the system font size at 130%.
# EMULATOR ONLY (golos/e2e/emulator/require_emulator.sh): the flows clear the app's data. Nothing is typed into the
# app, downloaded or sent. Usage: run_snimki.sh <debug.apk> <output dir>. Writes <output dir>/INDEX.md.
set -uo pipefail

APK=${1:?usage: run_snimki.sh <debug.apk> <output dir>}
OUT=${2:?usage: run_snimki.sh <debug.apk> <output dir>}
OUT=$(mkdir -p "$OUT" && cd "$OUT" && pwd)
HERE=$(cd "$(dirname "$0")" && pwd)
PKG=com.golosai.app

. "$HERE/../emulator/require_emulator.sh"
golos_require_emulator || { echo "run_snimki.sh: not an emulator, nothing done" >&2; exit 3; }

sh_() { adb shell "$@" | tr -d '\r'; }
wait_boot() {
    local deadline=$((SECONDS + $1))
    adb wait-for-device
    while [ $SECONDS -lt $deadline ]; do
        if [ "$(sh_ getprop sys.boot_completed 2>/dev/null)" = "1" ] && [ -n "$(sh_ pidof com.android.systemui 2>/dev/null)" ]; then
            return 0
        fi
        sleep 3
    done
    return 1
}

wait_boot 300 || { echo "device did not finish booting"; exit 1; }
# Russian, as the owner's phone (same as run_emulator.sh).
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
echo "persist.sys.locale=$(sh_ getprop persist.sys.locale)"

adb install -r "$APK" || { echo "the APK did not install"; exit 1; }

: > "$OUT/runs.tsv"
run() { # run <name> <flow.yaml>: Maestro in its own folder, every PNG it takes collected into $OUT/<name>/
    local name=$1 flow=$2 dir="$OUT/$1"
    mkdir -p "$dir/maestro"
    touch "$dir/.start"
    (cd "$dir" && timeout 1200 maestro --device "$ANDROID_SERIAL" test "$flow" --format junit --output "$dir/junit.xml" --test-output-dir "$dir/maestro") > "$dir/maestro.log" 2>&1
    local rc=$?
    # The screen the flow ended on, in case it stopped early.
    adb exec-out screencap -p > "$dir/zz-poslednij-ekran.png" 2>/dev/null || true
    # takeScreenshot writes its PNG to the working directory or the test output; Maestro's own failure shots
    # (screenshot-*) stay in maestro/. A shot found beside the flows is moved, so the next run starts clean.
    for where in "$dir/maestro" "$HERE/flows" "$HOME/.maestro/tests"; do
        [ -d "$where" ] || continue
        find "$where" -name '*.png' -newer "$dir/.start" 2>/dev/null | while IFS= read -r f; do
            case "$(basename "$f")" in
                screenshot-*) ;;
                *) [ -e "$dir/$(basename "$f")" ] || cp "$f" "$dir/"; case "$f" in "$HERE"/*) rm -f "$f" ;; esac ;;
            esac
        done
    done
    printf '%s\t%s\t%s\n' "$name" "$rc" "$(find "$dir" -maxdepth 1 -name '*.png' ! -name 'zz-*' | wc -l)" >> "$OUT/runs.tsv"
    tail -5 "$dir/maestro.log"
    sh_ am force-stop dev.mobile.maestro.test >/dev/null 2>&1 || true
    sh_ am force-stop dev.mobile.maestro >/dev/null 2>&1 || true
    sleep 2
}

sh_ settings put system font_scale 1.0
sh_ cmd uimode night no
sleep 2
run light "$HERE/flows/snimki.yaml"

sh_ cmd uimode night yes
sleep 3
run dark "$HERE/flows/snimki.yaml"

sh_ cmd uimode night no
sh_ settings put system font_scale 1.3
sleep 3
run shrift130 "$HERE/flows/snimki-shrift.yaml"
sh_ settings put system font_scale 1.0

{
    echo "# GOLOS K36: снимки экранов"
    echo
    echo "Эмулятор: $(sh_ getprop ro.product.model), Android $(sh_ getprop ro.build.version.release), $(sh_ wm size | tail -1), $(sh_ wm density | tail -1)"
    echo
    echo "| Набор | Код Maestro | Снимков |"
    echo "|---|---|---|"
    while IFS=$'\t' read -r name rc count; do echo "| $name | $rc | $count |"; done < "$OUT/runs.tsv"
    for name in light dark shrift130; do
        echo
        echo "## $name"
        find "$OUT/$name" -maxdepth 1 -name '*.png' | sort | while IFS= read -r f; do echo "- $(basename "$f")"; done
    done
} > "$OUT/INDEX.md"
cat "$OUT/INDEX.md"
# Pass only when every run finished.
! awk -F'\t' '$2 != 0 { bad = 1 } END { exit !bad }' "$OUT/runs.tsv"
