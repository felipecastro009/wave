#!/usr/bin/env bash
set -euo pipefail
umask 077
: "${ANDROID_HOME:?}" "${RUNNER_TEMP:?}" "${WAVE_RELEASE_KEYSTORE_BASE64:?}"
: "${WAVE_RELEASE_STORE_PASSWORD:?}" "${WAVE_RELEASE_KEY_ALIAS:?}" "${WAVE_RELEASE_KEY_PASSWORD:?}"
: "${WAVE_RELEASE_CERT_SHA256:?}" "${VERSION:?}" "${CODE:?}"
tools="$ANDROID_HOME/build-tools/37.0.0"
store=$(mktemp "$RUNNER_TEMP/wave.XXXXXXXX")
trap 'rm -f "$store"' EXIT
printf '%s' "$WAVE_RELEASE_KEYSTORE_BASE64" | base64 --decode > "$store"
unset WAVE_RELEASE_KEYSTORE_BASE64
apk="wave-$VERSION.apk"
"$tools/zipalign" -c 4 app-release-unsigned.apk
"$tools/apksigner" sign --ks "$store" --ks-key-alias "$WAVE_RELEASE_KEY_ALIAS" \
  --ks-pass env:WAVE_RELEASE_STORE_PASSWORD --key-pass env:WAVE_RELEASE_KEY_PASSWORD \
  --out "$apk" app-release-unsigned.apk
unset WAVE_RELEASE_STORE_PASSWORD WAVE_RELEASE_KEY_PASSWORD WAVE_RELEASE_KEY_ALIAS
info=$("$tools/apksigner" verify --verbose --print-certs "$apk")
cert=$(awk '/certificate SHA-256 digest:/ {print $NF}' <<< "$info" | sort -u)
[[ "$cert" == "$WAVE_RELEASE_CERT_SHA256" && "$cert" =~ ^[0-9a-f]{64}$ ]] || {
  echo 'Unexpected release certificate' >&2
  exit 1
}
if grep -qi 'CN=Android Debug' <<< "$info"; then
  echo 'Debug certificate rejected' >&2
  exit 1
fi
manifest=$("$tools/aapt" dump badging "$apk")
grep -Fq "package: name='com.wave.music' versionCode='$CODE' versionName='$VERSION'" <<< "$manifest"
if grep -q '^application-debuggable' <<< "$manifest"; then exit 1; fi
sha256sum "$apk" > "$apk.sha256"
sha256sum -c "$apk.sha256"
