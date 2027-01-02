# Build and try the two-app preview

Use an Android development emulator with hardware graphics enabled. No phone, NEMESIS installation or vehicle is required. The example is a normal Android Activity. The simulator is a separate, bound-only application with no launcher icon. It draws synthetic frames on demand.

## Try the included APKs

Use a fresh emulator if an earlier preview used another signing key. Install the producer first so Android can resolve its signature permission. From the unpacked kit, with one emulator running and Android platform tools on the path, run

```bash
adb -e install -r simulator.apk
adb -e install -r example.apk
adb -e shell am start -n ev.homeroute.sdk.example/.MapPreviewActivity
```

1. **Local** starts with the original in-app animation. Tap the source button once to select **remote**. Look for “Remote simulator visible” and a moving marker. Only this mode uses the other process.
2. While remote is selected, run `adb -e shell ps | grep ev.homeroute`. Verify distinct process IDs for `ev.homeroute.sdk.example` and `ev.homeroute.simulator`. Rotate, switch between square and fill, change pages and return. Check that only the active page draws and the four corner labels fit.
3. With remote active, run `adb -e shell am force-stop ev.homeroute.simulator`. Expect fallback and a disconnect or timeout message. Cycle the source back to remote to bind again.
4. Select **live**. Expect fallback because this example is not the selected Home launcher. **Off** should show only fallback. Neither mode should open another screen.
5. To exercise a missing producer, use a separate clean emulator with only the example installed. Selecting remote should leave fallback visible. For a mismatch test, sign the example and simulator with different development keys on another clean emulator and expect denial.

These are device checks to run. Host fixtures cannot verify Android IPC or the pixels on a physical display.

## Compile from source

From the repository root, use Bash, JDK 17, Android platform 30 and Build Tools 34.0.0. Set `ANDROID_HOME` to the absolute SDK path. If set, `ANDROID_JAR` overrides the platform JAR. Each build uses a fresh ignored output folder.

```bash
set -eu
TOOLS="$ANDROID_HOME/build-tools/34.0.0"
PLATFORM="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-30/android.jar}"
mkdir -p .local
OUT="$(mktemp -d "$PWD/.local/map-kit.XXXXXXXX")"
echo "$OUT"
mkdir "$OUT/sdk" "$OUT/META-INF"
javac --release 8 -classpath "$PLATFORM" -d "$OUT/sdk" $(find sdk/src -name '*.java')
cp sdk/LICENSE sdk/NOTICE "$OUT/META-INF/"
jar cf "$OUT/homeroute-sdk-1.2.3.jar" -C "$OUT/sdk" . -C "$OUT" META-INF
for app in simulator example; do
  mkdir -p "$OUT/$app/classes" "$OUT/$app/dex"
  javac --release 8 -classpath "$PLATFORM:$OUT/homeroute-sdk-1.2.3.jar" \
    -d "$OUT/$app/classes" $(find "sdk/$app/src" -name '*.java')
  jar cf "$OUT/$app/app.jar" -C "$OUT/$app/classes" .
  "$TOOLS/d8" --min-api 19 --lib "$PLATFORM" --output "$OUT/$app/dex" \
    "$OUT/homeroute-sdk-1.2.3.jar" "$OUT/$app/app.jar"
  "$TOOLS/aapt" package -f -M "sdk/$app/AndroidManifest.xml" -I "$PLATFORM" \
    -A "$OUT/META-INF" -F "$OUT/$app/raw.apk" "$OUT/$app/dex"
  "$TOOLS/zipalign" -f 4 "$OUT/$app/raw.apk" "$OUT/$app/aligned.apk"
done
```

## Sign both APKs with one development certificate

Continue in the same shell. Pick a test-only password when prompted. Skip key generation and point both signing commands at your existing development keystore when updating a test installation. Keep signing material private. Never distribute a keystore or use a production key for this simulator.

```bash
keytool -genkeypair -alias preview -keyalg RSA -keysize 2048 -validity 365 \
  -keystore "$OUT/preview.p12" -storetype PKCS12 -dname "CN=Local Android Preview"
for app in simulator example; do
  "$TOOLS/apksigner" sign --ks "$OUT/preview.p12" \
    --out "$OUT/$app.apk" "$OUT/$app/aligned.apk"
  "$TOOLS/apksigner" verify --verbose --print-certs --min-sdk-version 19 "$OUT/$app.apk"
  "$TOOLS/aapt" dump badging "$OUT/$app.apk" | grep -E '^(package|sdkVersion|launchable-activity)'
done
```

Check for minimum SDK 19, a valid v1 signature and matching certificate SHA-256 digests. Run the install commands above from `"$OUT"`. The SDK JAR is independent of the example and the simulator. A launcher can import the JAR or the SDK Java sources, never both.

Run `python3 -m unittest -v tests.test_launcher_sdk` from the source root for the focused host checks.
