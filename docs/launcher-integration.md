> **For HomeRoute 1.2.1**, follow the [launcher SDK guide](https://github.com/distantsoil/homeroute/wiki/Launcher-SDK) and [Java API reference](../sdk/README.md). The 1.0.6 proposal below and its PDF are historical. Use the SDK instead of implementing the proposed protocol.

# Hosting a HomeRoute map in your launcher

**Gen5W launcher developer guide · HomeRoute 1.0.6 · Android 4.4 / API 19 · 29 December 2026**

**Can I show the map in my own launcher today?** [HomeRoute 1.0.6](https://github.com/distantsoil/homeroute/tree/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2) supports the factory Home screen only. You can build the map panel and test it with a local video source now. You cannot yet receive the live CarPlay feed in a third-party launcher.

**Integration proposal.** Your launcher would supply an Android `Surface` for the map rectangle. HomeRoute would draw the phone’s secondary display into it. Your app would control layout, gestures and fallback content. The proposed messages below are not a published SDK.

### Who owns what?

| Component | Responsibility |
|---|---|
| iPhone | Renders a separate CarPlay map when supported. The main display can show a different app. Your launcher does not ask the phone for a map. |
| HomeRoute | Receives and decodes the secondary video inside DiPO, the factory CarPlay app. Selects one authorized output and tells the launcher when a frame is ready to show. |
| Your launcher | Supplies the output surface and its measured pixel size. Handles page changes, fallback content, touch, and cleanup. It needs no second decoder. |

### Can my launcher host this?

If you control the Android view hierarchy in a hardware-accelerated Home activity, start with a single `TextureView`. The same design works for a small tile, a wide dashboard panel or a full page. No particular theme, grid, widget library or package name is required.

If your extension can only return text, icons, bitmaps or `RemoteViews`, the **launcher maintainer** must add a native video slot. Updating an icon repeatedly is not a substitute for a live surface. A text-only integration can still present supported turn guidance, which is a different feature.

## What HomeRoute already does

### How the factory launcher receives video

On factory Home, [HomeSurface](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/native/java/ev/homeroutes/HomeSurface.java#L112-L136) adds a transparent, non-clickable view above the navigation map and below the artwork and fade. The original map stays in place. A custom launcher would supply its own view instead.

| Direction | What crosses the boundary |
|---|---|
| Launcher to HomeRoute | A parcelable [Surface](https://developer.android.com/reference/android/view/Surface) handle, its dimensions, a callback and a generation number. The view itself stays in the launcher process. |
| HomeRoute to display | Decoded frames go to the surface through Android graphics buffers. No per-frame Binder messages, screenshots or polling. |
| HomeRoute to launcher | Visibility changes. The fallback stays visible until the renderer has successfully presented a frame for the current target. |

### What a tap does

Since 1.0.3, the [map view’s `performClick()`](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/tools/build.py#L34-L61) handles taps without replacing the model-specific factory listener. With a visible phone map and a live receiver, [HomeSurface asks DiPO to open Maps](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/native/java/ev/homeroutes/HomeSurface.java#L65-L90). DiPO keeps its safety checks. If HomeRoute cannot handle the tap, the factory click behavior remains available.

### How the mini-map recovers

If creating the graphics window fails with `EGL_BAD_ALLOC`, [Video](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/native/java/ev/homeroutes/Video.java#L183-L225) hides the overlay and keeps decoding off-screen. [HomeSurface](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/native/java/ev/homeroutes/HomeSurface.java#L32-L55) makes one automatic replacement attempt per uninterrupted failure. A new window can show the cached frame without restarting CarPlay. Only a [successful buffer swap](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/native/java/ev/homeroutes/Video.java#L378-L404) for the current target and session reveals the overlay.

### Why a new interface is necessary

The factory [Bridge](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/native/java/ev/homeroutes/Bridge.java#L33-L69) accepts only Android system UID 1000. Choosing a default Home app does not grant it that identity. Keep the restriction intact. Do not run a launcher as root or ask for system signing.

## Check the installation before debugging the view

### One installer, two receiver families

The [package](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/package/NEMESIS.data#L11-L59) requires NEMESIS 1.18.0+ and CarPlay/AA 1.0.27+. CarPlay Ultra conflicts. `models=any` and `os=any` remove listing filters, not compatibility checks. Changing the default launcher does not bypass them.

LivePatch ports `Launcher_WP3` and `HKMC_DiPO`. The [installer](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/package/bin/patch#L30-L65) checks `libCarPlayCore.so` and `libCarPlayUtils.so` separately, using the files produced by CarPlay/AA. It picks the matching patch for each file automatically. Family A was observed on a US EV6 and B on a US K5. Neither the badge nor the firmware date identifies the family. An incomplete or mismatched pair leaves the secondary map off.

### Which stage failed?

Before **Retry** or **Remove**, save the exact Software Version, package versions, job result, `livepatch-homeroute.log` and both Porter reports. Match the latest attempt by time. A previous failure can remain in a successful installation’s log.

| Symptom | What to check |
|---|---|
| Launcher reports `view/T;->onClick` missing | Check the attempted version. The 1.0.3 tap change removed that dependency. Other Porter conflicts still need investigation. |
| 1.0.5 stops at `libCarPlayCore.so` | KitKat’s mksh could misread the receiver list before matching the file. 1.0.6 escapes the pipe separators. A generic patch failure alone does not prove a receiver mismatch. |
| Explicit unsupported receiver error | Check the named library and CarPlay/AA version. Never add an unknown hash to force installation. An invalid list or fingerprint failure is a different error. |
| Installed, but no map | After reboot, check LivePatch and the HomeRoute service. With CarPlay connected, compare [receiver, decoder, render and Home status](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/package/bin/status.sh#L1-L13). Receiving packets does not prove a visible map. |

**Maintainer check:** Bash missed the 1.0.5 regression. Run the wrapper tests under mksh as well:

```sh
HOMEROUTE_PATCH_SHELL=mksh python3 tests/test_scripts.py -k patch_wrapper
```

**Canadian Ioniq 6:** On `CEEV.CAN.S5W_M.V015.011.260206`, the 1.0.6 USB install returned `rc=0`. Both ports had zero conflicts and the service was running after reboot. CarPlay was disconnected during the capture, so it did not verify a live map, HUD guidance or third-party launcher support.

## Build a map slot in your launcher

### Start with the view you already own

| Your layout | Where to put the video |
|---|---|
| Native card or dashboard | Use a `FrameLayout` with fallback content first, the texture second and any trim or controls last. Keep the texture transparent until ready. |
| Cards painted on a Canvas | Wrap the painted page and add one sibling texture. Compute its bounds from the same layout calculation as the painted rectangle. Do not create views or send IPC inside `onDraw`. |
| Scrolling or recycled pages | Put the texture inside the moving page, not above the entire activity. Only the selected, visible slot may own it. Retire the old binding before reusing the view. |
| Web-based Home | Add a native child in the Android host alongside the web view. Convert layout coordinates to measured Android pixels. A DOM element alone cannot supply an Android surface. |

### Size the image independently of the panel

The [1.0.6 receiver](https://github.com/distantsoil/homeroute/blob/ffa058d135ae4b7227f762ded3d7b5b0ec17ef0df9f6fbc92dcc949f64ed08c2/native/receiver.c#L378-L400) advertises **832 × 720 pixels** at up to **15 fps**. Its 105 × 92 mm fields describe the virtual display to the phone. They are not layout units. Resizing your view changes the local target, not the phone’s image. A future client should use the negotiated dimensions.

Use the measured inner width and height after padding. Fit the image inside the slot rather than stretching it or cropping off the position marker. This example uses the current source size and the factory bridge’s 1920 × 1080 target limit:

```text
scale = min(slotWidth / 832.0, slotHeight / 720.0,
            1920 / 832.0, 1080 / 720.0)
width  = round(832 * scale)
height = round(720 * scale)
left   = floor((slotWidth  - width)  / 2)
top    = floor((slotHeight - height) / 2)
```

A 480 × 480 slot fits **480 × 415**. A 960 × 450 slot fits **520 × 450**. Fill leftover space with the host background. Skip attachment if either dimension is zero. Send the actual measured child dimensions, not the outer slot size or density-independent units.

### Who chooses the map content?

In **NEMESIS Manager → My Packages → HomeRoute → Settings → Map content**, choose **Map** (default), **Turn card** or **Map + turn card**. The choice requests what the iPhone draws on the secondary display at the next CarPlay connection. Saving it does not reboot the head unit. A launcher should not write this setting or assume a particular result.

The two turn-card options still need vehicle testing. They do not configure cluster or HUD guidance. Check those separately during active navigation. This integration covers CarPlay, not Android Auto.

## A proposed connection for approved launchers

**Version 1 design, not a published SDK.** Keep the same messages for every launcher. A small HomeRoute client library could handle Binder and expose just a map view and availability state. The launcher should never need CarPlay session data, decoder internals or the private factory interface.

### Discover and authorize one host

1. **Choose the host.** Start disabled. After explicit user approval, resolve the selected Android HOME package and its dedicated [bound service](https://developer.android.com/develop/background-work/services/bound-services). Require a single matching component, a reviewed signing identity and an unambiguous UID. Never trust a package name supplied in a message. An unresolved chooser or untrusted build gets no map.
2. **Make the connection.** HomeRoute in DiPO binds to the verified component explicitly. The host validates the caller on the incoming Binder transaction, not in `onBind`. A shared UID alone cannot prove which system package called. Verify the trust model on the target firmware before enabling this path.
3. **Limit the grant.** Check the caller and current grant on every request. Restrict delivery to the approved foreground Home. If the system cannot establish eligibility, fail closed. Invalidate the grant on package replacement, default Home change, user revocation, process death or session end. Preserve the factory path when the integration is disabled.

### Minimum exchange

| Proposed message | Meaning |
|---|---|
| `offer(version, sink, format)` | HomeRoute offers a new connection, source size and target bounds. The host rejects unknown versions. The sink is a session-specific interface for receiving the host’s surface. |
| `attach(owner, generation, surface, w, h)` | The host sends a callback identity, newer generation and valid target in pixels. Validate before replacing the current target. Refuse stale or unauthorized requests. |
| `state(generation, result)` | HomeRoute tells the owner: waiting, visible, hidden, busy, denied or failed. Only a current `visible` result reveals the video. |
| `detach(owner, generation)` | The host withdraws that specific target. Repeated or late requests cannot remove its replacement. |

**Privacy:** a launcher that receives map images can copy them. Only approve trusted builds. Revoking access stops future frames, not copies already made. Keep frames out of logs, widget catalogs, previews and persistent caches.

## Keep the right map visible

### Treat the connection and the view as independent

The [TextureView](https://developer.android.com/reference/android/view/TextureView) may become available before or after HomeRoute connects. Reconcile both events on the host side. Keep view changes on the UI thread and serialize IPC off it. Do not let the old page reclaim a surface after the user has switched pages.

```text
When the grant, page visibility or measured texture changes:
    if the current target is no longer eligible, retire it
    if there is no grant or usable visible texture, show fallback
    otherwise, if this target is new or resized:
        hide video and allocate a fresh generation
        send attach with a Surface for the current texture
        release the local wrapper after the IPC has copied it

When a state callback reaches the UI thread:
    ignore it unless connection, owner and generation still match
    show video only for visible while the page remains eligible

To retire a target:
    hide it and invalidate its generation immediately
    request detach for the old owner and generation if connected
```

Keep the `SurfaceTexture` alive while in use. Never draw a local test pattern and a remote map into the same surface at once. On destruction, retire the target and let `TextureView` release its texture by returning `true` from the destruction callback. Do not send that texture again.

### Keep camera and navigation behavior separate

- **When leaving Home:** hide locally on page loss, pause, lock, valet or safety UI. Detach the target without ending CarPlay. Never place a system overlay above the reverse camera. Resume only after rechecking eligibility.
- **When switching launchers:** HomeRoute must arbitrate factory and custom requests together. One visible target wins. An attached background launcher must not steal it. Retire the previous graphics window and release its surface before reuse.
- **When tapping:** keep the texture non-clickable. Let the parent handle gestures. Open CarPlay only through the launcher’s existing permitted action, while connected and safe. Otherwise disable the tap. Do not forward raw touches to the map.
- **When the phone disconnects:** hide and clear the previous session’s image. On timeout or Binder death, show fallback without waiting for an acknowledgement. A still map while parked is not itself evidence of failure.

## Test the integration in stages

**Start without a car.** Display a local moving marker with labeled corners in the intended area. Resize the panel and swipe between pages. Once that works, use a separate test process as the producer. This proves the cross-process handoff without involving CarPlay. Neither test proves the real receiver will authorize the launcher.

| Scenario | Pass condition |
|---|---|
| No HomeRoute, factory-only 1.0.6, unsupported interface or no phone | Custom Home stays usable. The slot shows fallback, never a persistent black box. No repeated launch attempts. |
| View first, connection first, rapid resize, zero bounds | At most one valid attachment for the current target. No divide-by-zero, stretched map, or stale frame while waiting. |
| Attach A, replace with B, then deliver A’s delayed callbacks and detach | Only B can become visible. Old messages cannot evict B. Repeated changes do not accumulate surfaces. |
| Change page, enter edit mode, recycle a card, switch profile | The old host shows no live map. Previews stay static. Scroll, long press and cancel continue to work. |
| Wrong caller, revoked grant, new signer, competing launcher | No unauthorized frames. A rejected request cannot displace a valid owner. The old owner stops receiving frames on revocation. |
| Kill either process, unplug and reconnect, switch default Home | No stale image or crash. A new eligible target recovers. Factory Home returns to normal without reinstalling. |
| Graphics window allocation fails twice in succession | Keep fallback visible. Do not loop through replacement views. Ignore callbacks from the failed target. |
| Parked car: wired and wireless CarPlay, music, route start and stop | Test Apple Maps and Google Maps separately. Check framing, tap and audio. Stay on Home for over two minutes, then verify primary CarPlay. |
| Change Map content, then reconnect | Record the requested mode and what appeared. Check cluster and HUD turns independently against the same setup without the overlay. |
| Camera, emergency display or valet | The map yields immediately, cannot obscure safety UI and cannot open CarPlay from a blocked tap. Recheck on return. |

### What to report

Record the launcher version, HomeRoute version, head-unit software version, source and target sizes, connection state, generation and last result. Keep locations, phone names, raw logs and real route screenshots out of public reports.

**Release decision:** ship only after both maintainers verify authorization, factory fallback and safety behavior on the target head unit. A passing layout test or successful NEMESIS installation is not proof of support.