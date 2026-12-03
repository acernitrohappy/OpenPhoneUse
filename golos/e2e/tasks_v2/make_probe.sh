#!/usr/bin/env bash
# GOLOS K33: builds the UiAutomation probe (probe/Probe.java) into an instrumentation APK, without Gradle: javac, d8,
# aapt2, zipalign, apksigner of the runner's Android SDK; signed with a key made here and thrown away.
#   bash golos/e2e/tasks_v2/make_probe.sh <out.apk>
set -euo pipefail
OUT=${1:?usage: make_probe.sh <out.apk>}
HERE=$(cd "$(dirname "$0")" && pwd)
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
JAR=$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar
WORK=$(mktemp -d)
mkdir -p "$WORK/classes" "$WORK/dex"
javac -source 8 -target 8 -nowarn -cp "$JAR" -d "$WORK/classes" "$HERE/probe/Probe.java" 2>&1 | grep -v "bootstrap classpath\|^warning\|^1 warning" || true
"$BT/d8" --lib "$JAR" --min-api 24 --output "$WORK/dex" $(find "$WORK/classes" -name '*.class')
cat > "$WORK/AndroidManifest.xml" <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="org.golos.k33.probe" android:versionCode="1" android:versionName="1">
    <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="34" />
    <application android:label="K33 probe" />
    <instrumentation android:name=".Probe" android:targetPackage="org.golos.k33.probe" />
</manifest>
XML
"$BT/aapt2" link --manifest "$WORK/AndroidManifest.xml" -I "$JAR" -o "$WORK/base.apk"
(cd "$WORK/dex" && zip -q -j "$WORK/base.apk" classes.dex)
"$BT/zipalign" -f 4 "$WORK/base.apk" "$WORK/aligned.apk"
PASS=$(openssl rand -hex 16)
keytool -genkeypair -keystore "$WORK/throwaway.jks" -storepass "$PASS" -keypass "$PASS" -alias k33 -keyalg RSA \
    -keysize 2048 -validity 2 -dname "CN=GOLOS K33 probe" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$WORK/throwaway.jks" --ks-pass "pass:$PASS" --out "$OUT" "$WORK/aligned.apk"
"$BT/apksigner" verify "$OUT"
