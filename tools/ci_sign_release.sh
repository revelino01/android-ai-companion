#!/usr/bin/env bash
# Builds a signed release APK in CI from the release key in the repo secrets.
# Usage: tools/ci_sign_release.sh <Flavor task name, e.g. Standard> <flavor dir, e.g. standard>
# Reads KEYSTORE_BASE64, AIC_KEYSTORE_PASSWORD, AIC_KEY_ALIAS and AIC_KEY_PASSWORD.
# If any is missing it prints a notice, sets signed=false and exits 0, so the build goes on.
set -euo pipefail
TASK=$1; FLAVOR=$2
out() { [ -n "${GITHUB_OUTPUT:-}" ] && echo "$1" >> "$GITHUB_OUTPUT" || true; }

missing=()
[ -n "${KEYSTORE_BASE64:-}" ] || missing+=(ANDROID_KEYSTORE_BASE64)
[ -n "${AIC_KEYSTORE_PASSWORD:-}" ] || missing+=(ANDROID_KEYSTORE_PASSWORD)
[ -n "${AIC_KEY_ALIAS:-}" ] || missing+=(ANDROID_KEY_ALIAS)
[ -n "${AIC_KEY_PASSWORD:-}" ] || missing+=(ANDROID_KEY_PASSWORD)
if [ ${#missing[@]} -gt 0 ]; then
  echo "::notice title=Release APK not signed::Skipped the signed release build: these repo secrets aren't set: ${missing[*]}. See docs/signing.md. The debug APK still built."
  out signed=false
  exit 0
fi

KS="${RUNNER_TEMP:-/tmp}/aic-release.jks"
trap 'rm -f "$KS"' EXIT
# Accepts plain base64 and certutil output (drops its BEGIN/END lines and line breaks).
printf '%s' "$KEYSTORE_BASE64" | tr -d '\r' | grep -v -- '-----' | tr -d ' \n' | base64 -d > "$KS"
export AIC_KEYSTORE_FILE="$KS"

./gradlew "assemble${TASK}Release" ${VERSION_ARGS:-}

APK=$(ls app/build/outputs/apk/"$FLAVOR"/release/*.apk | head -1)
case "$APK" in *unsigned*) echo "::error::Release APK came out unsigned: $APK"; exit 1 ;; esac
APKSIGNER=$(ls -d "${ANDROID_HOME:-$ANDROID_SDK_ROOT}"/build-tools/*/apksigner | sort -V | tail -1)
"$APKSIGNER" verify --verbose --print-certs "$APK" | tee signing.txt
SHA=$(grep -m1 'SHA-256 digest' signing.txt | sed 's/.*: //')
rm -f signing.txt
echo "::notice title=Signed release APK::$(basename "$APK") signed. Certificate SHA-256: $SHA (the same on every release means the same key)."
out signed=true
