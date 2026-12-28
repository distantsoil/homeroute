# Hosting a HomeRoute map in your launcher

**Gen5W launcher developer guide · Android 4.4 / API 19 · 28 December 2026**

**Your launcher chooses where the map appears.** Give HomeRoute an Android `Surface` for that rectangle. HomeRoute draws the iPhone’s secondary CarPlay map into it. Your app keeps control of layout, gestures, themes and what the driver sees when the map is unavailable.

**Integration proposal.** [HomeRoute 1.0.1](https://github.com/distantsoil/homeroute/tree/86148e790befa5c690ffd130f81bc666e2465ae38376e732454d9bb0c7004f58) supports the factory Home screen. It does **not** expose a third-party SDK. You can build and test the map area today. A live feed requires a new, authorized connection from HomeRoute. The messages in this guide describe that connection, not existing API calls.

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

### The handle goes one way, the pictures the other

On the factory Home screen, HomeRoute adds a view immediately above the existing navigation map. It copies the map’s layout and leaves the original beneath it. The vehicle artwork and fade stay in place. A custom launcher does not need to find or imitate that factory map. It supplies its own view instead.

| Direction | What crosses the boundary |
|---|---|
| Launcher to HomeRoute | A parcelable [Surface](https://developer.android.com/reference/android/view/Surface) handle, its dimensions, a callback and a generation number. The view itself stays in the launcher process. |
| HomeRoute to display | Decoded frames go to the surface through Android graphics buffers. No per-frame Binder messages, screenshots or polling. |
| HomeRoute to launcher | Visibility changes. The fallback stays visible until the renderer has successfully presented a frame for the current target. |

### Why a new interface is necessary

The existing [Bridge](https://github.com/distantsoil/homeroute/blob/86148e790befa5c690ffd130f81bc666e2465ae38376e732454d9bb0c7004f58/native/java/ev/homeroutes/Bridge.java#L33-L69) only accepts Android system UID 1000. Selecting an app as the default Home does not grant that identity. Copying the factory client will not authorize an ordinary launcher. Keep the system-only check intact. Never ask a developer to run their app as root or sign it as a system app.

HomeRoute’s [package descriptor](https://github.com/distantsoil/homeroute/blob/86148e790befa5c690ffd130f81bc666e2465ae38376e732454d9bb0c7004f58/package/NEMESIS.data#L13-L50) still requires compatible Launcher, DiPO and receiver files. `os=any` and `models=any` remove store filters, not the software checks. A different default launcher does not bypass installation requirements. This guide covers CarPlay maps, not Android Auto.

### Source map for maintainers

- [HomeSurface: layout and attachment](https://github.com/distantsoil/homeroute/blob/86148e790befa5c690ffd130f81bc666e2465ae38376e732454d9bb0c7004f58/native/java/ev/homeroutes/HomeSurface.java#L101-L164) shows how the factory client supplies a surface.
- [Video: target replacement](https://github.com/distantsoil/homeroute/blob/86148e790befa5c690ffd130f81bc666e2465ae38376e732454d9bb0c7004f58/native/java/ev/homeroutes/Video.java#L197-L214) replaces the local rendering window without requesting a new phone stream.
- [Video: presentation](https://github.com/distantsoil/homeroute/blob/86148e790befa5c690ffd130f81bc666e2465ae38376e732454d9bb0c7004f58/native/java/ev/homeroutes/Video.java#L371-L395) checks the target and session, draws and swaps buffers before reporting visibility.

## Build a map slot in your launcher

### Start with the view you already own

| Your layout | Where to put the video |
|---|---|
| Native card or dashboard | Use a `FrameLayout` with fallback content first, the texture second and any trim or controls last. Keep the texture transparent until ready. |
| Cards painted on a Canvas | Wrap the painted page and add one sibling texture. Compute its bounds from the same layout calculation as the painted rectangle. Do not create views or send IPC inside `onDraw`. |
| Scrolling or recycled pages | Put the texture inside the moving page, not above the entire activity. Only the selected, visible slot may own it. Retire the old binding before reusing the view. |
| Web-based Home | Add a native child in the Android host alongside the web view. Convert layout coordinates to measured Android pixels. A DOM element alone cannot supply an Android surface. |

### Size the image independently of the panel

The [1.0.1 receiver](https://github.com/distantsoil/homeroute/blob/86148e790befa5c690ffd130f81bc666e2465ae38376e732454d9bb0c7004f58/native/receiver.c#L345-L362) advertises **832 × 720 pixels** at up to **15 fps**. Its 105 × 92 mm fields describe the virtual display to the phone. They are not layout units. Resizing your view changes the local rendering target, not the map the phone generates. A future client should use the dimensions reported by the negotiated interface.

Use the measured inner width and height after padding. Fit the image inside the slot, rather than stretching it or cropping off the position marker. Keep the child within the renderer’s limits. This example uses the 1.0.1 source dimensions and target limits:

```text
scale = min(slotWidth / 832.0, slotHeight / 720.0,
            1920 / 832.0, 1080 / 720.0)
width  = round(832 * scale)
height = round(720 * scale)
left   = floor((slotWidth  - width)  / 2)
top    = floor((slotHeight - height) / 2)
```

A 480 × 480 slot fits **480 × 415**. A 960 × 450 slot fits **520 × 450**. Fill leftover space with the host background. Skip attachment if either dimension is zero. Send the actual measured child dimensions, not the outer slot size or density-independent units.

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
| No HomeRoute, 1.0.1 only, unsupported interface or no phone | Home stays usable. The slot shows the chosen fallback, never a persistent black box. No repeated launch attempts. |
| View first, connection first, rapid resize, zero bounds | At most one valid attachment for the current target. No divide-by-zero, stretched map, or stale frame while waiting. |
| Attach A, replace with B, then deliver A’s delayed callbacks and detach | Only B can become visible. Old messages cannot evict B. Repeated changes do not accumulate surfaces. |
| Change page, enter edit mode, recycle a card, switch profile | The old host shows no live map. Previews stay static. Scroll, long press and cancel continue to work. |
| Wrong caller, revoked grant, new signer, competing launcher | No unauthorized frames. A rejected request cannot displace a valid owner. The old owner stops receiving frames on revocation. |
| Kill either process, unplug and reconnect, switch default Home | No stale image or crash. A new eligible target recovers. Factory Home returns to normal without reinstalling. |
| Parked car: wired and wireless CarPlay, music, route start and stop | Test Apple Maps and Google Maps separately. Check framing, tap and audio. Stay on Home for over two minutes, then verify primary CarPlay. |
| Camera, emergency display or valet | The map yields immediately, cannot obscure safety UI and cannot open CarPlay from a blocked tap. Recheck on return. |

### What to report

Record the launcher version, HomeRoute version, head-unit software version, source and target sizes, connection state, generation and last result. Keep locations, phone names, raw logs and real route screenshots out of public reports.

**Release decision:** ship only after both maintainers verify authorization, factory fallback and safety behavior on the target head unit. A passing layout test or successful NEMESIS installation is not proof of support.