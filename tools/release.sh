#!/usr/bin/env bash
# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
# Run from the HomeRoute root with the reviewed native installer staged in dist/.
set -euo pipefail
version=1.2.3
tag="v$version"
installer="homeroute-$version.zip"
kit="homeroute-sdk-$version.zip"
expected=c66caa8b6c4382da3b82fe7890910890362d6d9b2382921bca72816c19c085bc

if [[ "$(grep '^package-version=' package/NEMESIS.data)" != "package-version=$version" ]]; then
    echo "Only the reviewed $version candidate can use this builder." >&2
    exit 1
fi
case "$GITHUB_EVENT_NAME" in
    workflow_dispatch) ;;  # Build only. Never used to authorize release creation.
    push)
        [[ "$GITHUB_REF" == "refs/tags/$tag" ]]
        [[ "$(git rev-parse HEAD)" == "$(git rev-parse "refs/tags/$tag^{commit}")" ]]
        git merge-base --is-ancestor HEAD refs/remotes/origin/stable
        ;;
    *) exit 1 ;;
esac
case "${1:-}" in
    check) exit 0 ;;
    build) ;;
    *) echo 'Usage: bash tools/release.sh check|build' >&2; exit 2 ;;
esac

# A Java-only refresh would silently retain the old native recovery logic.
echo "$expected  dist/$installer" | sha256sum -c -
unzip -tq "dist/$installer"
unzip -p "dist/$installer" NEMESIS.data | cmp - package/NEMESIS.data
tools="$ANDROID_HOME/build-tools/34.0.0"
platform="$ANDROID_HOME/platforms/android-30/android.jar"
mkdir -p .local
work=$(mktemp -d "$PWD/.local/release.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
mkdir "$work/api19"

mapfile -t sources < <(find native/java sdk/src sdk/example/src sdk/simulator/src -name '*.java' | sort)
javac -source 8 -target 8 -bootclasspath "$ANDROID_HOME/platforms/android-19/android.jar:$tools/core-lambda-stubs.jar" \
    -d "$work/api19" "${sources[@]}"

# SDK sample APKs share a disposable development certificate. Only explicit files ship.
mkdir "$work/sdk" "$work/META-INF"
cp sdk/LICENSE sdk/NOTICE "$work/META-INF/"
mapfile -t sdk_sources < <(find sdk/src -name '*.java' | sort)
javac --release 8 -classpath "$platform" -d "$work/sdk" "${sdk_sources[@]}"
jarfile="homeroute-sdk-$version.jar"
jar cf "$work/$jarfile" -C "$work/sdk" . -C "$work" META-INF
export DEMO_PASS
DEMO_PASS=$(openssl rand -hex 24)
keytool -genkeypair -alias preview -keyalg RSA -keysize 2048 -validity 365 \
    -keystore "$work/preview.p12" -storetype PKCS12 -storepass:env DEMO_PASS -dname 'CN=HomeRoute Preview'
sample_sources=()
for app in simulator example; do
    out="$work/$app"
    mkdir -p "$out/classes" "$out/dex"
    mapfile -t app_sources < <(find "sdk/$app/src" -name '*.java' | sort)
    sample_sources+=("${app_sources[@]}")
    javac --release 8 -classpath "$platform:$work/$jarfile" -d "$out/classes" "${app_sources[@]}"
    jar cf "$out/app.jar" -C "$out/classes" .
    "$tools/d8" --min-api 19 --lib "$platform" --output "$out/dex" "$work/$jarfile" "$out/app.jar"
    "$tools/aapt" package -f -M "sdk/$app/AndroidManifest.xml" -I "$platform" \
        -A "$work/META-INF" -F "$out/raw.apk" "$out/dex"
    "$tools/zipalign" -f 4 "$out/raw.apk" "$out/aligned.apk"
    "$tools/apksigner" sign --ks "$work/preview.p12" --ks-pass env:DEMO_PASS \
        --out "$work/$app.apk" "$out/aligned.apk"
    "$tools/zipalign" -c 4 "$work/$app.apk"
    "$tools/apksigner" verify --verbose --print-certs --min-sdk-version 19 "$work/$app.apk" > "$out/verify"
    grep -q '^Verified using v1 scheme .*: true' "$out/verify"
    grep '^Signer #1 certificate SHA-256 digest:' "$out/verify" > "$out/cert"
done
cmp "$work/simulator/cert" "$work/example/cert"

mkdir dist/release
cp "dist/$installer" dist/release/
archive="$PWD/dist/release/$kit"
(cd "$work" && zip -q "$archive" example.apk simulator.apk "$jarfile")
zip -q "$archive" sdk/LICENSE sdk/NOTICE sdk/README.md sdk/example/BUILD.md sdk/{example,simulator}/AndroidManifest.xml \
    "${sdk_sources[@]}" "${sample_sources[@]}"
unzip -tq "$archive"
for file in LICENSE NOTICE; do
    unzip -p "$archive" "sdk/$file" | cmp - "sdk/$file"
    unzip -p "$work/$jarfile" "META-INF/$file" | cmp - "sdk/$file"
    for app in example simulator; do
        unzip -p "$work/$app.apk" "assets/$file" | cmp - "sdk/$file"
    done
done
(cd dist/release && sha256sum "$installer" "$kit" > SHA256SUMS.txt && cat SHA256SUMS.txt)
