#!/usr/bin/env bash
# GOLOS e2e (K21): the guard of the destructive emulator suite (golos/e2e/emulator). Its flows clear the GOLOS app's
# data (Maestro clearState, the same as `pm clear com.golosai.app`), change the device locale and restart the framework,
# so they must never run on a real phone. Sourced by run_emulator.sh before its first command that changes anything;
# also runnable alone:  bash golos/e2e/emulator/require_emulator.sh
#
# Passes only when exactly one device is online and it is an emulator: ro.kernel.qemu is 1 (where a newer image does
# not set ro.kernel.qemu at all, ro.boot.qemu must be 1 instead; any other value of ro.kernel.qemu refuses), and the
# device says it is an emulator (an "emulator-" serial, or the ranchu/goldfish hardware of the Android emulator).
# On success ANDROID_SERIAL is exported, so every later adb and Maestro command goes to this emulator only.
# Exit (or return, when sourced) code 3 means refused; nothing has been changed on any device.

golos_require_emulator() {
    local online serial qemu boot_qemu hardware model
    online=$(adb devices | tr -d '\r' | awk 'NR > 1 && $2 == "device" { print $1 }')
    if [ -z "$online" ]; then
        echo "REFUSED: no device online" >&2
        return 3
    fi
    if [ "$(printf '%s\n' "$online" | wc -l)" -ne 1 ]; then
        echo "REFUSED: more than one device online ($(echo $online)); this suite runs against a single emulator" >&2
        return 3
    fi
    serial=$online
    qemu=$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')
    boot_qemu=$(adb -s "$serial" shell getprop ro.boot.qemu | tr -d '\r')
    hardware=$(adb -s "$serial" shell getprop ro.hardware | tr -d '\r')
    model=$(adb -s "$serial" shell getprop ro.product.model | tr -d '\r')
    echo "device: serial=$serial ro.kernel.qemu=${qemu:-unset} ro.boot.qemu=${boot_qemu:-unset} ro.hardware=$hardware model=$model"
    if [ -n "$qemu" ] && [ "$qemu" != "1" ]; then
        echo "REFUSED: ro.kernel.qemu=$qemu, not an emulator. These flows clear app data: use golos/e2e/phone on a phone." >&2
        return 3
    fi
    if [ -z "$qemu" ] && [ "$boot_qemu" != "1" ]; then
        echo "REFUSED: ro.kernel.qemu is not 1, not an emulator. These flows clear app data: use golos/e2e/phone on a phone." >&2
        return 3
    fi
    case "$serial" in
        emulator-*) ;;
        *)
            case "$hardware" in
                ranchu | goldfish) ;;
                *)
                    echo "REFUSED: $serial ($model, hardware $hardware) does not look like the Android emulator" >&2
                    return 3
                    ;;
            esac
            ;;
    esac
    export ANDROID_SERIAL=$serial
    echo "emulator confirmed: $serial"
    return 0
}

# Run alone: check and exit with the result. Sourced: only define the function.
if [ "${BASH_SOURCE[0]}" = "$0" ]; then
    golos_require_emulator
    exit $?
fi
