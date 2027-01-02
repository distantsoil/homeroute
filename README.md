# HomeRoute

**HomeRoute 1.2.3** shows wired and wireless CarPlay and Android Auto maps on Gen5W Home. It also supports the [ccNC Home Map widget](#ccnc-home). On factory Home, tap the mini-map to open the connected phone’s projection app. Disconnect the phone to return to the built-in map.

<p align="center">
  <a href="social-preview.png"><img src="assets/social/homeroute-readme-banner.png" alt="HomeRoute: a CarPlay map on the Gen5W Home screen. View the social preview." width="100%"></a>
</p>

<p align="center">
  <a href="https://github.com/xwtk/hmg_nemesis"><img src="assets/buttons/nemesis.svg" alt="NEMESIS on GitHub" height="56"></a>
  <a href="#compatibility"><img src="assets/buttons/compatibility.svg" alt="Compatibility" height="56"></a>
  <a href="#local-build"><img src="assets/buttons/build.svg" alt="Local build" height="56"></a>
</p>

<p align="center">
  <a href="https://github.com/sponsors/distantsoil"><img src="https://img.shields.io/badge/Sponsor-GitHub-ea4aaa?style=for-the-badge&amp;logo=githubsponsors&amp;logoColor=white" alt="Sponsor on GitHub" height="28"></a>
  <a href="https://ko-fi.com/distantsoil"><img src="https://img.shields.io/badge/Support-Ko--fi-d13b20?style=for-the-badge&amp;logo=kofi&amp;logoColor=white" alt="Support Mark on Ko-fi" height="28"></a>
  <a href="https://donate.stripe.com/00wfZg3Hhgk3bV5eFw3Je00"><img src="https://img.shields.io/badge/Donate-Stripe-635bcb?style=for-the-badge&amp;logo=stripe&amp;logoColor=white" alt="Donate with Stripe" height="28"></a>
</p>

<p align="center">
  <a href="#local-build"><img src="https://img.shields.io/badge/built_with-C-00599C?logo=c&amp;logoColor=white" alt="Built with C"></a>
  <a href="#local-build"><img src="https://img.shields.io/badge/built_with-Java-E8A33D?logo=openjdk&amp;logoColor=white" alt="Built with Java"></a>
  <a href="#compatibility"><img src="https://img.shields.io/badge/Gen5W-Android_4.4.2-333?logo=android&amp;logoColor=80E8BA" alt="Gen5W running Android 4.4.2"></a>
  <a href="https://github.com/xwtk/hmg_nemesis"><img src="https://img.shields.io/badge/NEMESIS-1.18.0%2B-80E8BA" alt="Requires NEMESIS 1.18.0 or later"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-AGPL--3.0--only-blue" alt="License: AGPL-3.0-only"></a>
  <a href="https://github.com/distantsoil/homeroute"><img src="https://img.shields.io/badge/source-GitHub-181717?logo=github" alt="HomeRoute source on GitHub"></a>
</p>

HomeRoute is a [NEMESIS](https://github.com/xwtk/hmg_nemesis) package. The phone sends a separate view for the factory Home screen. HomeRoute doesn’t crop the main projection display or draw directions on the car’s own map.

Check [compatibility](#compatibility) before installing [homeroute-1.2.3.zip](https://github.com/distantsoil/homeroute/releases/tag/v1.2.3). GitHub’s **Download ZIP** contains source code, not an installer.

## Home screen

**Stock Home** shows the built-in navigation map beside the clock and vehicle.

![Kia EV6 Home screen with the stock navigation map](assets/home-stock-redacted.png)

**HomeRoute** shows the phone’s map in the same space. This example shows Google Maps over CarPlay.

![Kia EV6 Home screen showing Google Maps through CarPlay with HomeRoute](assets/home-google-maps-redacted.png)

Both screenshots are from a US Kia EV6. Location and route details are obscured for privacy.

## ccNC Home

Map sharing is **on by default** for a compatible, verified ccNC Home launcher. The picture may show your location and route. To disable it, open **NEMESIS Manager → My Packages → HomeRoute → Settings → Share map with ccNC Home**, choose **Off** and reconnect the phone.

To display the map in ccNC 2.1.2.2, swipe left from the Welcome screen to the app grid. Long-press an app icon and choose **Add Widget → Map → Done**. The Map widget spans two columns. The Welcome screen's Left Card and Right Card selectors have different choices.

The inspected ccNC 2.1.2.2 build selects the phone map for CarPlay. When it detects Android Auto alone, it shows the fallback. See [compatibility and setup](docs/ccnc-maphost.md).

## Android Auto settings

In **NEMESIS Manager > My Packages > HomeRoute > Settings**, start with **Cluster + Native Home + Clean**. Reconnect the phone after changing a setting.

- **View:** Cluster requests a second picture for Home, not the physical instrument panel. Map can show an angled view with guidance overlays. Turn card requests maneuver information instead of a full map. Off keeps Android Auto on the main screen only.
- **Resolution:** Native Home is the default. Try 480p for compatibility.
- **Guidance:** Clean uses the left part of a 1280×720 Cluster picture to leave out the right-hand turn card. This can crop map detail. Standard uses an 832×720 area. The phone controls the camera angle and card layout.

We tested wired and wireless Android Auto on a US EV6. One wireless session froze after navigation started. The map updated normally after rebooting, including after switching between Home and full-screen Android Auto. The cause of the freeze is unknown.

## CarPlay settings

In **NEMESIS Manager > My Packages > HomeRoute > Settings**, choose **CarPlay Display Mode** (previously Map content): **Map**, **Turn card**, or **Map + turn card**. Your saved choice carries over. The two turn-card modes still need vehicle testing.

**CarPlay Resolution** requests **Native (832×720)** by default or **Reduced (624×540)** for the Home picture. Both keep the same proportions and 15 fps limit. Reduced is experimental. Reconnect the iPhone to apply either setting. Neither changes the main display, instrument cluster or HUD.

## Compatibility

- **Head unit:** Gen5W with Android API 19, ARMv7 and a compatible factory Home map. No model or regional allowlist.
- **Android Auto:** LivePatch skips a missing GPM target. If present, it must patch successfully. HomeRoute only offers a second display on recognized receiver binaries with the reviewed shutdown path. Other receivers keep primary projection only. The two reviewed binaries are from the May 2026 US EV6, stock and with Turn-by-Turn 1.4.6 plus EV Routing 1.3.4. Identical files can occur on other models. CarPlay compatibility does not establish Android Auto compatibility.
- **Requirements:** NEMESIS 1.18.0 or later and CarPlay/AA 1.0.27 or later. LivePatch must be able to patch both Launcher and DiPO. Both receiver libraries must match the reviewed CarPlay/AA 1.0.27 inputs. A version number alone is not sufficient.
- **Conflicts:** CarPlay Ultra (`projection.carplay-ultra`) and Gen5W Theme Launcher (`gen5w.launcher`) overlap with HomeRoute’s receiver patches. Uninstall any conflicting package first.
- **Phone:** CarPlay or Android Auto. Google Maps on an iPhone uses CarPlay.

Earlier builds showed Apple Maps and Google Maps over wired CarPlay on a US EV6 with May 2026 firmware `260507`. With 0.2.19 the driver confirmed wireless CarPlay stayed connected on Home, tapping the map opened CarPlay, music continued during navigation, and the reverse camera took priority. These observations do not establish support for other vehicles.

### Other vehicles and regions

HomeRoute includes two CarPlay receiver layouts in one installer. The first was observed on a US EV6 (`260507`), the second on a US K5 (`260903`). Thanks to [Nyx-Asteria](https://github.com/Nyx-Asteria/homeroute/commit/7010e67ec695d02174ac248f92b1fb904dc4b0422e288e00efdc41416937bff0) for identifying the second layout. The installer selects by file contents, not model name or date. The second layout has not been tested on a car by this project.

LivePatch processes each library separately. If only one display patch loads or the two patches do not match, HomeRoute leaves the secondary map off. A successful installation alone does not confirm the phone will send a map.

**Older Launcher errors:** If `livepatch-homeroute.log` reports that `view/T;->onClick` is missing, check which version you tried. Since 1.0.3, HomeRoute handles taps on the map view instead of patching that listener. This removes that particular dependency. The rest of the Launcher, DiPO and receiver checks still have to pass.

**Don't override a compatibility warning.** Preinstall code 2 means an unsupported or missing Android API level; code 3 means an unsupported or missing CPU architecture. An **unsupported CarPlay receiver** error means the installed CarPlay/AA files do not match the receiver HomeRoute can patch. If LivePatch rejects a target, report its name and the error message. Do not force the patch or change the base package to work around it.

To [request a compatibility check](https://github.com/distantsoil/homeroute/issues/new?title=Compatibility%20request%3A%20), include the vehicle model, model year, market, full **Software Version** from the head unit, and installed NEMESIS and CarPlay/AA versions. No HomeRoute installation is needed. Leave out VINs, serial numbers, locations, routes and raw logs.

Maintainers can compare the [read-only inventory](tools/inspect.sh) with the supported receiver files and check whether both launcher and CarPlay patches apply. Matching files alone don't establish support. Confirm the map, tap behavior, wireless stability, camera priority and clean removal on the target vehicle before expanding the store listing.

## How it works
- LivePatch/Porter patches in a separate `homeroute` package. No edits to another package's source or installed configuration; no firmware flashing.
- Bundled, source-built FFmpeg software decoder for the secondary map only. No global codec-list or stock decoder-library changes. HomeRoute uses signaled BT.601 or BT.709 and full or limited range. If accepted parameter sets disagree, the decoder uses the conservative BT.601 limited-range default for later pictures.
- A sibling texture directly above the native Home map, beneath existing stock artwork/fade. It stays transparent until a frame is rendered. Native map remains underneath.
- The factory interface accepts surfaces only from system Home. The launcher SDK uses a separate interface for the selected, eligible foreground Home app. An independent stream uses the existing receiver's session security APIs. No pairing bypass, external key files or key logging.
- Its own firewall chain opens only TCP 7136 from the projection network. Removal deletes only that chain.

These results apply only to the tested receiver build. Original screenshots and firmware inputs stay private under `.local/`.

## For developers

ccNC Home uses [MapHost v1](docs/ccnc-maphost.md). Other launchers can use the [HomeRoute launcher SDK](sdk/README.md).

Download `homeroute-sdk-1.2.3.zip` from [GitHub Releases](https://github.com/distantsoil/homeroute/releases/tag/v1.2.3). The developer kit contains a Java library, source, a simulator and an example app. Only `homeroute-1.2.3.zip` is a NEMESIS installer.

Start with the [launcher guide](https://github.com/distantsoil/homeroute/wiki/Launcher-SDK), [SDK reference](sdk/README.md) and [two-app example](sdk/example/BUILD.md). A compatible default Home activity can request a live surface using `connectLive()`. Third-party live display is experimental. The launcher must supply a native view and manage its visibility.

## For maintainers

[Build and publish a release](docs/releases.md) covers the native installer, GitHub Actions, tag checks, Windows extraction and the NEMESIS Store upload.

## Local build

1.2.3 changes the native Android Auto receiver and requires the full build below. The [release script](tools/release.sh) checks the installer digest and package metadata before building the developer kit. The SDK sample apps use a fresh development certificate for each build. Install both together on a fresh emulator.

The Windows build uses sibling checkouts of [hmg_nemesis](https://github.com/xwtk/hmg_nemesis) for Porter and packaging, and [projection.carplay-aa](https://github.com/xwtk/projection.carplay-aa) for `native/livepatch/strip_gnu_dynamic.py`. Neither checkout is modified.

Use an authorized decoded firmware tree. Supply the effective CarPlay/AA 1.0.27 `libCarPlayCore.so` and `libCarPlayUtils.so` in separate directories for family A (`--receiver`) and B (`--receiver-b`). Include the current `Launcher_WP3.odex` and `HKMC_DiPO.odex` in the A directory. Don't commit these files.

The [builder](tools/build.py) expects NDK r21e targeting API 19, Android SDK platform 30, Java 17, `%TEMP%/jdkdl/r8.jar`, and `%TEMP%/bak/baksmali.jar` with its smali dependencies in `%TEMP%/bak/jars/`. Full upstream Guava 27.1-android and failureaccess 1.0.1 JARs belong in `.local/toolchain/porter/`; the pruned CLI-tool copies are not compatible with Porter's assembler. The builder does not download firmware or install anything.

```text
python tools/build.py --stock <decoded-system> --sdk <Android-SDK> --receiver .local/car --receiver-b .local/firmware-crawl/native-replay/september-family-observed-k5-1.0.27 --gpm-stock <reviewed-EV6-GPM-app-directory> --gpm-base-delta <CarPlay-AA-1.0.27-HKMC_GPM.delta> --gpm-base-fp <CarPlay-AA-1.0.27-fp-HKMC_GPM.zip>
```

The decoder build also needs Git Bash, GNU Make (`HOMEROUTE_MAKE` can select its executable) and the [FFmpeg 6.1.7 source archive](https://ffmpeg.org/releases/ffmpeg-6.1.7.tar.xz) at `.local/ffmpeg-6.1.7.tar.xz` or supplied with `--ffmpeg-archive`. The builder checks the pinned archive hash before extracting it.

The output is `dist/homeroute-<package-version>.zip`. The install ZIP carries exact-input binary deltas, its own decoder and Porter patches, not full OEM libraries. It includes the matching FFmpeg source and relink kit at `files/codec-notices/ffmpeg-source-and-relink.zip`. Decoder tests use host FFmpeg to generate silent synthetic video. Review video-patent obligations before publication.

Run `HOMEROUTE_PATCH_SHELL=mksh python3 tests/test_scripts.py -k patch_wrapper` on Linux to check receiver selection with Android-style shell patterns. Bash alone does not catch the 1.0.5 parsing bug.

Build before running `python -m unittest tests.test_gates tests.test_patch.PatchTests`. The ARM checks run against the receiver images reconstructed from the current install ZIP, not a separately generated patch.

The original store icon is `assets/homeroutes.svg`; the package uses `package/icon.png` (256 × 256 PNG). NEMESIS decodes raster favicons, caps them at 256 KiB and scales them for its package and list views.

Run `python tools/make_social_preview.py` with Pillow to regenerate the [README banner](assets/social/homeroute-readme-banner.png) (1600 × 560) and [social preview](social-preview.png) (1280 × 640). The social preview uses a fictional map.

## Rendering and diagnostics

### Android Auto

Test while parked. If primary projection fails, disconnect and select **Off** before reconnecting. For diagnostics, `nemesis root -c 'setprop sys.ehr.aa_test 0'` disables the extra offer until reboot or until the property is cleared. An unavailable settings file leaves the primary session alone.

For wired tests, start `adb logcat -v time HomeRouteAA:I '*:S'` before plugging in. For wireless tests, use a USB logger instead of Wi-Fi ADB. Look for `transport=wireless`, `stage=registered`, the selected resolution and Home swaps. `wireless-start-allowed` alone confirms only the main connection was allowed. `sys.ehr.aa.usb` retains the last USB decision, which can include the logger stick. Check `sys.ehr.aa.stage`, `sys.ehr.aa.render` and `sys.ehr.aa.home`, then confirm a changing picture by eye. Share only stage observations, never raw logs or route data.

For a logo or frozen map, start guidance on the main display, switch to Home for at least 60 seconds, return to projection, then disconnect. `primary=2` means native focus and `primary=1` projected. Compare `in`, `busy`, `waitIdr`, `queued`, `decoded` and `swaps` at each transition. Decoding can continue without swaps while the map is hidden. A swap can reuse an old picture. At stop compare native `rx`, `valid`, `refused` and ACK counts with the final decoder totals.

#### Home map recovery

If HomeRoute loses a frame and needs a new keyframe, it hides the stale map and cycles focus on **only the secondary display**. Primary Android Auto and CarPlay are unchanged. A replacement keyframe that produces no picture does not cancel a pending recovery, even before the first pause.

Look for `overrun`, then `AA recovery focus=2` (pause) and `AA recovery focus=1` (resume). HomeRoute requests resume once per pause, as soon as the matching `MEDIA_STOP` arrives or after one second if it hasn’t arrived.

If the picture doesn’t recover, HomeRoute can retry twice on the same channel, even if video hasn’t restarted. Attempts are at least ten seconds apart. Retries stop when the renderer has a fresh picture ready to show, even while Home is hidden, or when the channel closes or the phone disconnects. Queuing a frame, sending an ACK or swapping buffers doesn’t prove recovery. Return to Home and confirm the map changes.

The Home video queue has eight slots. Both counters reset at each media start:

- `peak` is the highest number of occupied slots. A single burst can set it to eight. That alone doesn’t show sustained load.
- `nearFull` counts arrivals that find or bring the queue to seven or eight occupied slots, including arrivals refused when full. Compare its increase with `in`, `busy` and `waitIdr` over the same interval.

### CarPlay

When the iPhone map is visible, tapping it asks the stock CarPlay app to open Apple Maps. Without a projected map the same tap opens the stock navigation app.

The package status includes `sys.ehr.codec`, `sys.ehr.render` and `sys.ehr.home`: decoded/posted frame counts and aggregate brightness, texture/swap observations, and Home surface visibility. `sys.ehr.colors` reports the latest accepted H.264 color signal: video format, full-range flag, primaries, transfer and matrix. `-1` means the stream did not specify that field. `sys.ehr.order` shows submitted pictures, IDRs, last IDR, decoded pictures, and the local input ordinal of the latest decoded picture. `g/b/d/u` counts forward jumps, backwards steps, duplicates and unknown tags in decoded output. Reordering is expected for some streams, and these are local counters, not evidence of network packet loss. These counters contain no images or route data. Uninstall clears these properties.

For a parked test, connect wired CarPlay and wait until the phone map is visible on Home. Then arm one calibration run with `nemesis root -c 'setprop sys.ehr.pattern 1'`. The next decoded picture consumes the flag and starts a moving blue square on an opaque test pattern, using the same producer buffer, texture and stock Home fade. It ends after 64 test frames or about four seconds, whichever comes first. If the stream stops delivering frames, the overlay is hidden until live video resumes. Cancel an unused arm with `nemesis root -c "setprop sys.ehr.pattern ''"`.

For a separately authorized local capture, keep the phone disconnected and set `sys.ehr.capture=1` as root before reconnecting. The next secondary decoder consumes the flag and buffers up to 18 seconds or 8 MiB of secondary H.264 data, without audio. It saves the result in DiPO's private `files/homeroute-map.cap` after recording stops. `sys.ehr.cap` reports `recording`, `ready`, or a failure. The file starts with `HRCAP003`. Each record contains a big-endian 64-bit relative time in nanoseconds, followed by four big-endian 32-bit fields: NAL-length width, decoder reconfiguration flag, configuration length, and video access-unit length. The two payloads are the receiver's original configuration and length-prefixed AVC video before HomeRoute reformats them. An existing capture is never overwritten. Keep the file private and remove the device copy after retrieving it.

A lost or invalid Home window hides the overlay while decoding continues off-screen. A replacement window can immediately show the cached frame without restarting CarPlay or waiting for another keyframe. A fatal graphics error or a stalled renderer closes the secondary stream and restores the stock Home map. Status warns while a Java rendering error remains; successful frame presentation clears rendering failures, not received packets or disconnecting.

Home restarts and failed window changes release the old display resources. A callback from a previous receiver cannot hide the current map, and a recreated Home surface does not start an extra service lookup loop. A pending phone connection disappearing does not leave receiver shutdown waiting for another connection, and an exited receiver closes its listener and ends the accepted connection. Startup confirms the Home service is available before enabling reception. If Android silently drops the registration, HomeRoute retries once without rebuilding its renderer.

The decoder rejects pictures outside the negotiated size and the 832×720 map budget before allocating picture buffers, including size changes inside the video stream. The builder accepts only the reviewed native receiver inputs; matching a few patch locations is not sufficient.

## Credits

[Mark Crowle-Groves (distantsoil)](https://github.com/distantsoil) created HomeRoute for [NEMESIS](https://github.com/xwtk/hmg_nemesis).

Thanks to [kamgurgul and the mib2q-carplay contributors](https://github.com/kamgurgul/mib2q-carplay), whose Android Auto cluster work for Audi units came before ours. They had already published the recovery that HomeRoute also uses for a stalled secondary map: briefly release video focus, then request it again so the phone sends a fresh keyframe, no more than once every ten seconds. Their implementation is licensed under GPL-3.0.

Thanks to [KramerTech](https://github.com/KramerTech/gen5-codec-patch) for figuring out the missing-codec issue on Gen5W. We use a package-private decoder rather than their system-wide patch. If reusing their MIT-licensed code, retain its copyright and licence notice; this acknowledgement does not replace those notices.

## License

HomeRoute's core, receivers, installer scripts, build tools and tests outside `sdk/` use the [GNU Affero General Public License, version 3 only](LICENSE) (`AGPL-3.0-only`). The [launcher SDK](sdk/), including its example and simulator, stays under [Apache 2.0](sdk/LICENSE). Previously published versions through 1.2.3 retain their original terms.

The K5 adaptations retain the Apache terms described in [NOTICE](NOTICE). FFmpeg (LGPL 2.1 or later) and LLVM retain their [component notices](native/codec/NOTICE).

Installers built from this revision include the matching HomeRoute source and [build instructions](#local-build) in `files/HomeRoute-source.zip`, alongside the license texts and the separate FFmpeg source and relink kit. If you distribute a modified version, provide its corresponding source. If it supports remote interaction over a network, offer that source to those users as required by section 13.

## Focused checks

```text
python -m unittest discover -s tests -p "test_*.py"
javac -d .local/avc-test native/java/ev/homeroutes/Avc.java tests/AvcTest.java
java -cp .local/avc-test ev.homeroutes.AvcTest
```

ARM hook tests require Unicorn and the local build artifacts. Native delta-applier tests additionally use `EHR_APPLY_HOST`, pointing to a host build of `native/apply.c`; the Android executable is cross-compiled by the builder. The retained inventory helper is `tools/inspect.sh`, not the map package.

Before deployment approval: verify actual secondary-phone negotiation, decoded pixels under the stock fade, main CarPlay and audio coexistence, disconnect/reconnect and Home lifecycle, camera priority, sustained load, and NEMESIS install/uninstall recovery without disturbing other packages. These are separate gates, not consequences of compilation.

## Troubleshooting issues

If you encounter issues, you have two main ways of troubleshooting:

1. A snapshot right after the issue occurs
2. A long running log

### Snapshot

You can either use the logs within nemesis or use [hmg_diag](https://www.github.com/distantsoil/hmg_diag)
If an issue occurs, take a note of the time it occurs and plug the hmg_diag USB stick in, tap ok and allow it to gather logs. 

### Long Running Log

* Download [hmg_logger](https://www.github.com/distantsoil/hmg_logger) and apply to a suitable USB stick
* At the start of your drive, plug the USB stick in and tap ok
* When the issue occurs, note the time, take a mental note and wait two minutes before unplugging the log.

Keep raw log bundles private. For a public issue, include the software and package versions, the failing target and a redacted error. For a reproducible fault, prefer a long recording because the CarPlay log buffer wraps quickly.
