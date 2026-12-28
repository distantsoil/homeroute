# HomeRoute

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
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache_2.0-blue" alt="License: Apache 2.0"></a>
  <a href="https://github.com/distantsoil/homeroute"><img src="https://img.shields.io/badge/source-GitHub-181717?logo=github" alt="HomeRoute source on GitHub"></a>
</p>

HomeRoute is a [NEMESIS](https://github.com/xwtk/hmg_nemesis) package that shows a CarPlay map alongside the clock and vehicle widget on the stock Gen5W Home screen. The iPhone sends a separate map view. HomeRoute doesn't crop the main CarPlay display or draw directions on the car's own map.

**HomeRoute 1.0.3** uses the package ID `homeroute`. Check [compatibility](#compatibility) before installing. Use the installer asset under [Releases](https://github.com/distantsoil/homeroute/releases), not GitHub’s **Download ZIP** for the source tree.

## Home screen

**Stock Home** shows the built-in navigation map beside the clock and vehicle.

![Kia EV6 Home screen with the stock navigation map](assets/home-stock-redacted.png)

**HomeRoute** shows the iPhone’s map in the same space. Tap the map to open CarPlay. Disconnect the phone to return to the built-in map.

![Kia EV6 Home screen showing Google Maps through CarPlay with HomeRoute](assets/home-google-maps-redacted.png)

Both screenshots are from a US Kia EV6. Location and route details are obscured for privacy.

## Map content setting

In **NEMESIS Manager > My Packages > HomeRoute > Settings > Map content**, choose **Map**, **Turn card**, or **Map + turn card**. The setting takes effect the next time the phone connects. Saving it does not reboot the head unit or change the cluster or HUD guidance. Turn card and Map + turn card have not been tested on a car.

## Compatibility

- **Head unit:** Gen5W with Android API 19, ARMv7 and a compatible factory Home map. The package accepts any model and firmware label. The store listing alone cannot confirm compatibility.
- **Requirements:** NEMESIS 1.18.0 or later and CarPlay/AA 1.0.27 or later. LivePatch must be able to patch both Launcher and DiPO. Both receiver libraries must match the reviewed CarPlay/AA 1.0.27 inputs. A version number alone is not sufficient.
- **Conflicts:** CarPlay Ultra changes the same receiver hooks. HomeRoute cannot run alongside it or [earlier packages](#moving-from-earlier-packages) named `homeroutes` or `ev.homeroutes`.
- **Phone:** CarPlay only. Google Maps on an iPhone uses CarPlay, not Android Auto. HomeRoute does not support Android Auto.

Earlier builds showed Apple Maps and Google Maps over wired CarPlay on a US EV6 with May 2026 firmware `260507`. With 0.2.19 the driver confirmed wireless CarPlay stayed connected on Home, tapping the map opened CarPlay, music continued during navigation, and the reverse camera took priority. These observations do not establish support for other vehicles.

### Other vehicles and regions

With CarPlay/AA 1.0.27, **1.0.3 passes offline install checks for 220 firmware listings**. The original Launcher patch failed on 112 of those, including Canadian Ioniq 5 `260206` and US Ioniq Electric `260507` builds. This is not on-car validation. The September receiver family is not supported.

**Don't override a compatibility warning.** Preinstall code 2 means an unsupported or missing Android API level; code 3 means an unsupported or missing CPU architecture. An **unsupported CarPlay receiver** error means the installed CarPlay/AA files do not match the receiver HomeRoute can patch. If LivePatch rejects a target, report its name and the error message. Do not force the patch or change the base package to work around it.

To [request a compatibility check](https://github.com/distantsoil/homeroute/issues/new?title=Compatibility%20request%3A%20), include the vehicle model, model year, market, full **Software Version** from the head unit, and installed NEMESIS and CarPlay/AA versions. No HomeRoute installation is needed. Leave out VINs, serial numbers, locations, routes and raw logs.

Maintainers can compare the [read-only inventory](tools/inspect.sh) with the supported receiver files and check whether both launcher and CarPlay patches apply. Matching files alone don't establish support. Confirm the map, tap behavior, wireless stability, camera priority and clean removal on the target vehicle before expanding the store listing.

## How it works
- LivePatch/Porter patches in a separate `homeroute` package. No edits to another package's source or installed configuration; no firmware flashing.
- Bundled, source-built FFmpeg software decoder for the secondary map only. No global codec-list or stock decoder-library changes. HomeRoute uses signaled BT.601 or BT.709 and full or limited range. If accepted parameter sets disagree, the decoder uses the conservative BT.601 limited-range default for later pictures.
- A sibling texture directly above the native Home map, beneath existing stock artwork/fade. It stays transparent until a frame is rendered. Native map remains underneath.
- Only the system-UID Home process may supply a surface. An independent stream uses the existing receiver's session security APIs. No pairing bypass, external key files or key logging.
- Its own firewall chain opens only TCP 7136 from the projection network. Removal deletes only that chain.

These results apply only to the tested receiver build. Original screenshots and firmware inputs stay private under `.local/`.

## For developers

Building a custom Gen5W launcher? [Hosting a HomeRoute map in your launcher](docs/launcher-integration.md) explains how to size a map panel, handle taps and restore fallback content when the phone disconnects. [Download the PDF](docs/launcher-integration.pdf).

The guide describes a proposed integration. HomeRoute 1.0.3 supports the factory Home screen only and does not expose a third-party SDK.

## Local build

The Windows build uses sibling checkouts of [hmg_nemesis](https://github.com/xwtk/hmg_nemesis) for Porter and packaging, and [projection.carplay-aa](https://github.com/xwtk/projection.carplay-aa) for `native/livepatch/strip_gnu_dynamic.py`. Neither checkout is modified.

Use an authorized decoded firmware tree. Place the loaded `libCarPlayCore.so` and `libCarPlayUtils.so` and current `Launcher_WP3.odex` and `HKMC_DiPO.odex` in `.local/car/` or specify `--receiver`. Don't commit these files.

The [builder](tools/build.py) expects NDK r21e targeting API 19, Android SDK platform 30, Java 17, `%TEMP%/jdkdl/r8.jar`, and `%TEMP%/bak/baksmali.jar` with its smali dependencies in `%TEMP%/bak/jars/`. Full upstream Guava 27.1-android and failureaccess 1.0.1 JARs belong in `.local/toolchain/porter/`; the pruned CLI-tool copies are not compatible with Porter's assembler. The builder does not download firmware or install anything.

```text
python tools/build.py --stock <decoded-system> --sdk <Android-SDK>
```

The decoder build also needs Git Bash, GNU Make (`HOMEROUTE_MAKE` can select its executable) and the [FFmpeg 6.1.7 source archive](https://ffmpeg.org/releases/ffmpeg-6.1.7.tar.xz) at `.local/ffmpeg-6.1.7.tar.xz` or supplied with `--ffmpeg-archive`. The builder checks the pinned archive hash before extracting it.

Output: `dist/homeroute-1.0.3.zip`. The install ZIP carries exact-input binary deltas, its own decoder and Porter patches, not full OEM libraries. It includes the matching FFmpeg source and relink kit at `files/codec-notices/ffmpeg-source-and-relink.zip`. Decoder tests use host FFmpeg to generate silent synthetic video. Review video-patent obligations before publication.

Build before running `python -m unittest tests.test_gates tests.test_patch.PatchTests`. The ARM checks run against the receiver images reconstructed from the current install ZIP, not a separately generated patch.

The original store icon is `assets/homeroutes.svg`; the package uses `package/icon.png` (256 × 256 PNG). NEMESIS decodes raster favicons, caps them at 256 KiB and scales them for its package and list views.

Run `python tools/make_social_preview.py` with Pillow to regenerate the [README banner](assets/social/homeroute-readme-banner.png) (1600 × 560) and [social preview](social-preview.png) (1280 × 640). The social preview uses a fictional map.

## Rendering and diagnostics

HomeRoute requests a separate secondary display. It does not replace the primary CarPlay display or change pairing. When the phone map is visible, tapping it asks the stock CarPlay app to open Apple Maps. Otherwise the same tap still opens the stock navigation app.

The package status includes `sys.ehr.codec`, `sys.ehr.render` and `sys.ehr.home`: decoded/posted frame counts and aggregate brightness, texture/swap observations, and Home surface visibility. `sys.ehr.colors` reports the latest accepted H.264 color signal: video format, full-range flag, primaries, transfer and matrix. `-1` means the stream did not specify that field. `sys.ehr.order` shows submitted pictures, IDRs, last IDR, decoded pictures, and the local input ordinal of the latest decoded picture. `g/b/d/u` counts forward jumps, backwards steps, duplicates and unknown tags in decoded output. Reordering is expected for some streams, and these are local counters, not evidence of network packet loss. These counters contain no images or route data. Uninstall clears these properties.

For a parked test, connect wired CarPlay and wait until the phone map is visible on Home. Then arm one calibration run with `nemesis root -c 'setprop sys.ehr.pattern 1'`. The next decoded picture consumes the flag and starts a moving blue square on an opaque test pattern, using the same producer buffer, texture and stock Home fade. It ends after 64 test frames or about four seconds, whichever comes first. If the stream stops delivering frames, the overlay is hidden until live video resumes. Cancel an unused arm with `nemesis root -c "setprop sys.ehr.pattern ''"`.

For a separately authorized local capture, keep the phone disconnected and set `sys.ehr.capture=1` as root before reconnecting. The next secondary decoder consumes the flag and buffers up to 18 seconds or 8 MiB of secondary H.264 data, without audio. It saves the result in DiPO's private `files/homeroute-map.cap` after recording stops. `sys.ehr.cap` reports `recording`, `ready`, or a failure. The file starts with `HRCAP003`. Each record contains a big-endian 64-bit relative time in nanoseconds, followed by four big-endian 32-bit fields: NAL-length width, decoder reconfiguration flag, configuration length, and video access-unit length. The two payloads are the receiver's original configuration and length-prefixed AVC video before HomeRoute reformats them. An existing capture is never overwritten. Keep the file private and remove the device copy after retrieving it.

A lost or invalid Home window hides the overlay while decoding continues off-screen. A replacement window can immediately show the cached frame without restarting CarPlay or waiting for another keyframe. A fatal graphics error or a stalled renderer closes the secondary stream and restores the stock Home map. Status warns while a Java rendering error remains; successful frame presentation clears rendering failures, not received packets or disconnecting.

Home restarts and failed window changes release the old display resources. A callback from a previous receiver cannot hide the current map, and a recreated Home surface does not start an extra service lookup loop. A pending phone connection disappearing does not leave receiver shutdown waiting for another connection, and an exited receiver closes its listener and ends the accepted connection. Startup confirms the Home service is available before enabling reception. If Android silently drops the registration, HomeRoute retries once without rebuilding its renderer.

The decoder rejects pictures outside the negotiated size and the 832×720 map budget before allocating picture buffers, including size changes inside the video stream. The builder accepts only the reviewed native receiver inputs; matching a few patch locations is not sufficient.

## Moving from earlier packages

If NEMESIS Manager lists `homeroutes` or `ev.homeroutes`, uninstall it first and let the head unit finish rebooting. Confirm its LivePatch entries are gone before installing `homeroute`. If removal fails, don't force it, delete package folders or bypass conflict checks.

## Credits

[Mark Crowle-Groves (distantsoil)](https://github.com/distantsoil) created HomeRoute for [NEMESIS](https://github.com/xwtk/hmg_nemesis).

Thanks to [KramerTech](https://github.com/KramerTech/gen5-codec-patch) for figuring out the missing-codec issue on Gen5W. We use a package-private decoder rather than their system-wide patch. If reusing their MIT-licensed code, retain its copyright and licence notice; this acknowledgement does not replace those notices.

## License

Original HomeRoute work is licensed under [Apache 2.0](LICENSE), with attribution in [NOTICE](NOTICE). Both files ship in the NEMESIS package. Bundled [FFmpeg](https://ffmpeg.org/) (LGPL 2.1 or later) and LLVM components retain their own licenses and notices.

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

In both cases the log bundles can be uploaded and sent as an issue. Note that the log bundles contain location data and other data you may not wish to share publicly. 
Apple logs are short lived, and wrap quickly so the long running log is always preferred in a reproducible fault case 
