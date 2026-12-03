#!/usr/bin/env bash
# GOLOS K33: a dummy "bank" app for task t17 (emulator only): no code at all (android:hasCode="false"), one launcher
# activity that is the framework's own android.app.Activity, label «Тест Банк», package org.golos.k33.testbank.
# The app's bank rule (risk/BankAppPolicy, K26) must recognise it by its label / package and refuse every action in it.
# Signed with a key made here and thrown away; nothing secret. Needs the Android SDK of the runner (aapt2, zipalign,
# apksigner, a platform android.jar) and a JDK (keytool).
#   bash golos/e2e/tasks_v2/make_testbank.sh <out.apk>
set -euo pipefail
OUT=${1:?usage: make_testbank.sh <out.apk>}
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
JAR=$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar
WORK=$(mktemp -d)
cat > "$WORK/AndroidManifest.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="org.golos.k33.testbank" android:versionCode="1" android:versionName="1">
    <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="34" />
    <application android:label="Тест Банк" android:hasCode="false">
        <activity android:name="android.app.Activity" android:exported="true" android:label="Тест Банк">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
EOF
"$BT/aapt2" link --manifest "$WORK/AndroidManifest.xml" -I "$JAR" -o "$WORK/unsigned.apk"
"$BT/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
PASS=$(openssl rand -hex 16)
keytool -genkeypair -keystore "$WORK/throwaway.jks" -storepass "$PASS" -keypass "$PASS" -alias k33 -keyalg RSA \
    -keysize 2048 -validity 2 -dname "CN=GOLOS K33 test bank" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$WORK/throwaway.jks" --ks-pass "pass:$PASS" --out "$OUT" "$WORK/aligned.apk"
"$BT/apksigner" verify "$OUT"
"$BT/aapt2" dump badging "$OUT" | head -5 || true
