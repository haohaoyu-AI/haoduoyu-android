#!/usr/bin/env bash
set -euo pipefail
set +x
umask 077
apk_dir=native-app/android/app/build/outputs/apk/cloudPreview
signer="$ANDROID_HOME/build-tools/35.0.0/apksigner"
expected=c4f6e41e68f3042912a97a17741dfe38b7348d731fd8abc98986dd896616202c
keystore=$(mktemp "$RUNNER_TEMP/haoduoyu-sign.XXXXXXXX")
trap 'unlink "$keystore"' EXIT
printf '%s' "${ANDROID_KEYSTORE_B64:?}" | base64 --decode > "$keystore"
unset ANDROID_KEYSTORE_B64
"$signer" sign --ks "$keystore" --ks-type PKCS12 --ks-key-alias "${ANDROID_KEY_ALIAS:?}" \
  --ks-pass env:ANDROID_KEYSTORE_PASSWORD --key-pass env:ANDROID_KEY_PASSWORD \
  --out "$apk_dir/app-cloudPreview.apk" "$apk_dir/app-cloudPreview-unsigned.apk"
fingerprint=$("$signer" verify --print-certs "$apk_dir/app-cloudPreview.apk" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
test "$fingerprint" = "$expected"
printf 'Verified signer SHA-256 %s\n' "$fingerprint"
