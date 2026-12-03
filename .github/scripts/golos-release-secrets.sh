#!/usr/bin/env bash
# GOLOS K30: checks that the four release-signing secrets reach the job (golos-release.yml) and fails with a plain
# Russian message naming the missing ones. Prints secret names only, never their values. GOLOS build runs it with
# no secrets to prove the message (golos-build.yml, job release-r8).
set -u
missing=()
for name in RELEASE_KEYSTORE_BASE64 RELEASE_STORE_PASSWORD RELEASE_KEY_ALIAS RELEASE_KEY_PASSWORD; do
  if [ -z "${!name:-}" ]; then missing+=("$name"); fi
done
if [ "${#missing[@]}" -gt 0 ]; then
  msg="Нет секретов подписи: ${missing[*]}. Добавьте секреты по golos/PODPIS.md (шаг 3) и запустите сборку снова."
  echo "::error title=Нет ключа подписи ГОЛОС::$msg"
  echo "### $msg" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
  exit 1
fi
echo "Секреты подписи заданы: 4 из 4 (значения не печатаются)."
