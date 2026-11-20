#!/usr/bin/env bash
set -euo pipefail

source_dir=TMessagesProj_App/build/outputs/apk/afat/release
out_dir=release-packages
: "${ANDROID_HOME:?Set ANDROID_HOME}"
signer="$ANDROID_HOME/build-tools/36.0.0/apksigner"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt2"
signing_key=${UNIGRAM_ANDROID_KEYSTORE_B64:-}

mkdir -p "$out_dir"
if [[ -n "$signing_key" ]]; then
    : "${UNIGRAM_ANDROID_STORE_PASSWORD:?Set the store password secret}"
    : "${UNIGRAM_ANDROID_KEY_ALIAS:?Set the key alias secret}"
    : "${UNIGRAM_ANDROID_KEY_PASSWORD:?Set the key password secret}"
    keystore="$(mktemp)"
    trap 'rm -f "$keystore"' EXIT
    printf '%s' "$signing_key" | base64 --decode > "$keystore"
elif [[ "$GITHUB_REF_NAME" != test ]]; then
    echo 'Configure the Android release signing secrets before publishing dev.' >&2
    exit 1
else
    echo '::notice::The test branch uses the existing test certificate.'
fi

for variant in universal arm64-v8a armeabi-v7a x86_64 x86; do
    if [[ "$variant" == universal ]]; then
        apk=Unigram.apk
    else
        apk="Unigram-$variant.apk"
    fi
    if [[ -n "$signing_key" ]]; then
        "$signer" sign --ks "$keystore" --ks-key-alias "$UNIGRAM_ANDROID_KEY_ALIAS" \
            --ks-pass env:UNIGRAM_ANDROID_STORE_PASSWORD --key-pass env:UNIGRAM_ANDROID_KEY_PASSWORD \
            --v4-signing-enabled false --in "$source_dir/$apk" --out "$out_dir/$apk"
    else
        cp "$source_dir/$apk" "$out_dir/$apk"
    fi
    "$signer" verify --verbose "$out_dir/$apk"
    manifest="$("$aapt" dump badging "$out_dir/$apk")"
    grep -q "^package: name='org.unigram.messenger' " <<< "$manifest"
    if grep -q '^application-debuggable' <<< "$manifest"; then
        echo "Debuggable APK: $apk" >&2
        exit 1
    fi
done
python3 -B .github/scripts/check-apk-bundle.py "$out_dir"
python3 -B .fork/tests/check_settings_localization.py "$out_dir/Unigram.apk"
