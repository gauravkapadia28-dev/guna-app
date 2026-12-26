#!/usr/bin/env bash
# Signs a release APK with the private release key, carrying a key-rotation lineage from the
# old key in the repository, so it installs over earlier builds and keeps their data.
# Needs GUNA_KEYSTORE (file), GUNA_KEYSTORE_PASSWORD and GUNA_KEY_ALIAS.
# Usage: tools/sign-release.sh <unsigned.apk> <signed.apk>
set -euo pipefail
in=$1 out=$2
: "${GUNA_KEYSTORE:?}" "${GUNA_KEYSTORE_PASSWORD:?}" "${GUNA_KEY_ALIAS:?}"
export GUNA_KEYSTORE_PASSWORD
bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
old=(--ks app/debug.keystore --ks-key-alias guna-debug --ks-pass pass:android)
new=(--ks "$GUNA_KEYSTORE" --ks-key-alias "$GUNA_KEY_ALIAS" --ks-pass env:GUNA_KEYSTORE_PASSWORD)
"$bt/apksigner" rotate --out "$work/lineage" --old-signer "${old[@]}" --new-signer "${new[@]}"
"$bt/apksigner" sign "${old[@]}" --next-signer "${new[@]}" --lineage "$work/lineage" \
  --rotation-min-sdk-version 28 --out "$out" "$in"
"$bt/apksigner" verify --verbose --print-certs "$out"
