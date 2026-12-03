#!/usr/bin/env bash
# GOLOS K30: checks a release APK and writes what it found to the job summary.
#   usage: golos-release-apk-check.sh <apk> <signed|any>
# Fails when the APK is debuggable, when its manifest names a DEBUG_* action or the e2e receiver, when its dex
# carries the debug-only e2e classes (app/src/debug), or (signed) when apksigner does not verify it.
# Prints the APK's SHA-256 and, when signed, the signing certificate's SHA-256 (public values, not secrets).
set -euo pipefail
apk="$1"
mode="${2:-any}"
summary="${GITHUB_STEP_SUMMARY:-/dev/null}"
tools="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)"
work="$(mktemp -d)"
fail=0

"$tools/aapt2" dump badging "$apk" > "$work/badging.txt"
"$tools/aapt2" dump xmltree --file AndroidManifest.xml "$apk" > "$work/manifest.txt"
grep -E "^(package|application-label):" "$work/badging.txt"

# 1. Not debuggable: no application-debuggable in badging, no android:debuggable=true in the manifest.
if grep -q "^application-debuggable" "$work/badging.txt"; then
  echo "::error::release APK is debuggable (aapt2 badging: application-debuggable)"; fail=1
fi
if grep -E "android:debuggable" "$work/manifest.txt" | grep -qiE "0xffffffff|true"; then
  echo "::error::release APK manifest has android:debuggable=true"; fail=1
fi
echo "debuggable: $(grep -c '^application-debuggable' "$work/badging.txt" || true) lines in badging, $(grep -c 'android:debuggable' "$work/manifest.txt" || true) in the manifest"

# 2. No debug receivers: no DEBUG_* intent action and no e2e receiver in the merged manifest.
hooks="$(grep -nE "DEBUG_|E2eReceiver|com\.phoneuse\.e2e" "$work/manifest.txt" || true)"
if [ -n "$hooks" ]; then
  echo "::error::release manifest names a debug receiver:"; echo "$hooks"; fail=1
fi
echo "manifest receivers: $(grep -c 'E: receiver' "$work/manifest.txt" || true); DEBUG_* / e2e entries: $(printf '%s' "$hooks" | grep -c . || true)"

# 3. No debug-only classes (app/src/debug/java/com/phoneuse/e2e) in the dex.
unzip -o -q "$apk" 'classes*.dex' -d "$work/dex"
e2e="$(grep -a -o -E "Lcom/phoneuse/e2e/[A-Za-z0-9_$]+;" "$work/dex"/classes*.dex | sort -u || true)"
if [ -n "$e2e" ]; then
  echo "::error::release dex carries e2e classes:"; echo "$e2e"; fail=1
fi
echo "dex files: $(ls "$work/dex" | wc -l); com/phoneuse/e2e classes: $(printf '%s' "$e2e" | grep -c . || true)"

sha="$(sha256sum "$apk" | cut -d' ' -f1)"
echo "APK SHA-256: $sha"
{
  echo "### Release APK check"
  echo "- \`$(grep '^package:' "$work/badging.txt")\`"
  echo "- debuggable: no; DEBUG_*/e2e receivers in the manifest: none; e2e classes in the dex: none"
  echo "- APK SHA-256: \`$sha\`"
} >> "$summary"

# 4. Signature (golos-release.yml): apksigner must verify it; the certificate digest goes to the summary.
if [ "$mode" = signed ]; then
  "$tools/apksigner" verify --verbose --print-certs "$apk" > "$work/certs.txt" 2>&1 || { cat "$work/certs.txt"; echo "::error::apksigner verify failed"; exit 1; }
  grep -E "^Verified using|^Signer #1 certificate (DN|SHA-256)" "$work/certs.txt" || true
  cert="$(grep -m1 -oE 'certificate SHA-256 digest: [0-9a-f]{64}' "$work/certs.txt" | grep -oE '[0-9a-f]{64}')"
  echo "Certificate SHA-256: $cert"
  echo "- signing certificate SHA-256: \`$cert\`" >> "$summary"
  echo "CERT_SHA256=$cert" >> "${GITHUB_ENV:-/dev/null}"
fi
echo "APK_SHA256=$sha" >> "${GITHUB_ENV:-/dev/null}"
rm -rf "$work"
exit "$fail"
