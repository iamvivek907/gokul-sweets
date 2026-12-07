#!/usr/bin/env bash
set -euo pipefail

: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
: "${ANDROID_DEV_KEYSTORE:?Set ANDROID_DEV_KEYSTORE to the DEV signing keystore}"
: "${ANDROID_DEV_KEYSTORE_PASSWORD:?Set the DEV signing password}"
input_dir=${1:?Provide the unsigned APK directory}
output_dir=${2:?Provide the signed APK directory}
build_tools="$ANDROID_HOME/build-tools/35.0.0"
aligned_dir=$(mktemp -d)
trap 'rm -rf "$aligned_dir"' EXIT
mkdir -p "$output_dir"

for app in staff rider; do
    unsigned="$input_dir/app-$app-dev-release-unsigned.apk"
    aligned="$aligned_dir/app-$app-dev.apk"
    signed="$output_dir/app-$app-dev.apk"
    "$build_tools/zipalign" -P 16 -f 4 "$unsigned" "$aligned"
    "$build_tools/apksigner" sign --ks "$ANDROID_DEV_KEYSTORE" \
        --ks-key-alias gokul-dev --ks-pass env:ANDROID_DEV_KEYSTORE_PASSWORD \
        --key-pass env:ANDROID_DEV_KEYSTORE_PASSWORD --out "$signed" "$aligned"
    "$build_tools/apksigner" verify "$signed"
done
