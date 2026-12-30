# ccNC Home Map card

HomeRoute 1.2.2 adds an optional renderer for ccNC Home's MapHost v1 service. The phone supplies the secondary picture through CarPlay or Android Auto. ccNC owns the card, fallback, gestures and visibility. This integration sends pictures only. The existing [launcher SDK](../sdk/README.md) remains available to other launchers.

The theme needs only the generic MapHost service and card behavior described below. It can accept a renderer without bundling the HomeRoute SDK or naming HomeRoute. The ccNC Home 2.1.2 and 2.1.2.1 packages checked during development do not declare the service.

## ccNC 2.1.2.2 compatibility

The 2.1.2.2 build inspected for this integration exports `dev.ccnc.home/.MapHost` and matches the pinned signer. **Use CarPlay with this build.** In this build, `HomeActivity.updateMap()` checks `proj.carplay` or the app's debug flag before selecting an available renderer. When ccNC detects Android Auto alone, the production card selects its fallback even if MapHost accepted an offer. If mode detection throws, ccNC marks both modes available. Reliable Android Auto selection needs a ccNC build that includes `proj.androidAuto` in the condition. HomeRoute keeps the same trust checks for both receivers.

A vehicle tester reported success and supplied a screenshot of the Map widget with CarPlay connected. A still image cannot confirm frame updates, the source of the pixels or recovery after disconnect.

## Before testing

Use a parked test unit with a known recovery path. Confirm that factory Home, primary projection, audio and camera priority work before changing launchers. You need a compatible HomeRoute installation and a ccNC Home build that **exports MapHost v1**. The signing identity alone does not establish service availability.

1. Select ccNC Home as the default Android Home activity. The Map card is hidden by default in 2.1.2.2. While parked, swipe left from the Welcome screen to the app grid. Long-press an app icon, choose **Add Widget → Map**, then tap **Done**. Look for the two-column widget on the grid. The Welcome screen’s Left Card and Right Card selectors do not include Map. If Home closes, stop and capture the relevant log excerpt before changing settings. The card cannot display a live map during editing.
2. In **NEMESIS Manager → My Packages → HomeRoute → Settings**, check **Share map with ccNC Home**. It defaults to **Allow**. The verified launcher can receive a picture including your location and route. Set it to **Off** before connecting the phone if you prefer to keep that picture private.
3. Reconnect the phone. For Android Auto, leave the Android Auto view enabled. Start guidance and check that the picture actually changes.
4. To withdraw consent, set the option to **Off**. Reconnect the phone after changing settings. ccNC should fall back to its own map when no renderer is available.

The original private 1.2.2 RC1 defaulted to **Off**. NEMESIS carries forward settings that differ from the previous default. An upgrade from RC1 can therefore switch sharing to **Allow** even if you previously switched it back to **Off**. Check this setting after upgrading. Missing or malformed settings still block sharing.

## Renderer contract

HomeRoute binds explicitly to `dev.ccnc.home/.MapHost` from the active system receiver. The Home activity must be foreground, the screen on and unlocked, and the host a single-signer installation with a unique application UID. The receiver checks the exact package, signer and exported service. A missing service, changed signing identity, debuggable build, shared UID or unavailable safety state blocks this path. The factory output has priority. The two receivers and the launcher SDK share one output reservation.

The [signer check](../native/java/ev/homeroutes/MapHostTrust.java) uses the certificate of `files/apks/home.apk` in ccNC's official [2.1.2](https://github.com/JacobPantuso/ccnc-gen5w/releases/tag/v2.1.2) and [2.1.2.1](https://github.com/JacobPantuso/ccnc-gen5w/releases/tag/v2.1.2.1) packages. Recheck a new signing certificate against an authenticated release before changing the pin.

| Endpoint | Transaction |
| --- | --- |
| `dev.ccnc.home.IMapHost` | Synchronous code 1 offers version 1 and a sink Binder. The v1 spec gives a single integer reply. ccNC 2.1.2.2 writes `writeNoException()` before that integer. HomeRoute accepts exactly `[1]` or `[0, 1]`. |
| `dev.ccnc.home.IMapSink` | One-way code 1 supplies owner, generation, presence flag 1, Surface, width and height. One-way code 2 detaches the matching owner and generation. |
| `dev.ccnc.home.IMapOwner` | One-way code 1 reports generation and result. Results are 0 waiting, 1 visible, 2 hidden, 3 busy, 4 denied and 5 failed. |

Home verifies the renderer's UID (1000) on each call. Each accepted offer replaces the previous sink. Busy, denied and failed return the card to fallback until a new offer. The host supplies an 832 × 720 surface and scales it to fit the card while preserving its aspect ratio. The receiver reports visible after a successful swap. Home must also wait for the first frame before uncovering the picture.

Home is responsible for detaching and covering the card immediately when it is off page, moving, in valet mode or obscured by camera or other priority UI. Some overlays keep Home focused, so the renderer cannot detect all of them. A new attachment must advance the generation. Home should ignore stale state and restore fallback on hidden, detach or renderer death.

## Parked acceptance checks

- With an authorized ADB connection, watch `adb logcat -v time -s ccncMapHost:I HomeRoutes:I`. Look for an accepted `offer, version 1`, then `surface N: state 0` and `surface N: state 1` for the same generation. Verify a changing picture on the card. An offer followed by `: not taken` is a refusal. A successful offer with no surface states warrants checking projection detection, card placement and visibility. Keep logs local and remove personal information before sharing excerpts.
- With sharing off, verify the stock fallback. With sharing on, check each supported phone and transport separately. Compare actual map changes with the primary display. Check audio, HUD, full-screen switching and reconnect.
- During page changes, card editing, valet and camera takeover, verify that the old picture disappears immediately. Confirm the first picture after returning belongs to the current session. Test loss of focus, Home switching, process death and phone disconnection.
- Verify a rejected or missing service leaves the normal projection session usable. Repeat the factory Home and SDK regression checks and check removal and recovery before release.

The host fixtures simulate Binder and graphics events. They cannot verify actual Android service resolution, GPU output or vehicle behavior.
