#!/usr/bin/env bash
# Run from the HomeRoute root. Only the 1.2.2 Java refresh is supported.
set -euo pipefail
version=1.2.2
tag="v$version"
installer="homeroute-$version.zip"
kit="homeroute-sdk-$version.zip"
expected=f0396fbb7a5e0030b47accdaa4c80a0994aeb7e01cb718a081ccc018406dde80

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

[[ "$(git -C ../hmg_nemesis rev-parse HEAD)" == 83ffc52b849ba3fe2e8b585cac2c2796044f6293 ]]
tools="$ANDROID_HOME/build-tools/34.0.0"
platform="$ANDROID_HOME/platforms/android-30/android.jar"
mkdir -p .local
work=$(mktemp -d "$PWD/.local/release.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
mkdir "$work/jars" "$work/api19"

# Reject a changed baseline before opening it (rebuild_java.py checks its digest).
curl --proto '=https' -fsSL --retry 3 -o "$work/initial.zip" \
    https://github.com/distantsoil/homeroute/releases/download/v1.2.0/homeroute-1.2.0.zip
while read -r digest path; do
    file="$work/jars/${path##*/}"
    curl --proto '=https' -fsSL --retry 3 -o "$file" "https://repo.maven.apache.org/maven2/$path"
    echo "$digest  $file" | sha256sum -c -
done < tools/porter.sha256

mapfile -t sources < <(find native/java sdk/src sdk/example/src sdk/simulator/src -name '*.java' | sort)
javac -source 8 -target 8 -bootclasspath "$ANDROID_HOME/platforms/android-19/android.jar:$tools/core-lambda-stubs.jar" \
    -d "$work/api19" "${sources[@]}"
# Reproduce the unpublished intermediate installer from reviewed, public source.
# Both builders verify the digest of their input before opening the ZIP.
previous=d761f961533df0839fdd04b8738485917ec848cf08fcf54b0d998013bc222c99
[[ "$(git rev-parse 'refs/tags/v1.2.1^{commit}')" == "$previous" ]]
git clone --local --quiet --no-checkout . "$work/previous"
git -C "$work/previous" checkout --quiet --detach "$previous"
ln -s "$PWD/../hmg_nemesis" "$work/hmg_nemesis"
build_args=(--android "$platform" --tools "$tools" --jars "$work/jars")
(cd "$work/previous" && python3 tools/rebuild_java.py --base "$work/initial.zip" "${build_args[@]}")
python3 tools/rebuild_java.py --base "$work/previous/dist/homeroute-1.2.1.zip" "${build_args[@]}"
echo "$expected  dist/$installer" | sha256sum -c -

# SDK sample APKs share a disposable development certificate. Only explicit files ship.
mkdir "$work/sdk" "$work/META-INF"
cp LICENSE NOTICE "$work/META-INF/"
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
zip -q "$archive" LICENSE NOTICE sdk/README.md sdk/example/BUILD.md sdk/{example,simulator}/AndroidManifest.xml \
    "${sdk_sources[@]}" "${sample_sources[@]}"
unzip -tq "$archive"
(cd dist/release && sha256sum "$installer" "$kit" > SHA256SUMS.txt && cat SHA256SUMS.txt)
