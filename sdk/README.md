# HomeRoute launcher SDK 1.2.3

The SDK, example and simulator in this directory use the [Apache License 2.0](LICENSE). Keep the [attribution notice](NOTICE) with redistributions. This licence does not cover the HomeRoute receiver.

Use local simulation to try a map panel in a native Gen5W Home layout. It draws an animated synthetic map with labeled corners and provides view-scoped state events. Android 4.4 (API 19) or later is required. It runs with the phone disconnected. Live projection requires the matching HomeRoute installer and a compatible default Home app. Navigation actions remain disabled.

## Run the example

[Try the example and simulator APKs](example/BUILD.md). Install the simulator first. The example starts in local mode.

- Tap **Source** to cycle through local, remote, live and off. Remote uses the second APK. The example is a normal Activity, so live mode leaves its fallback visible. Off restores the fallback.
- Tap **Page selected** to deselect the slot. Switch back to present a fresh frame.
- Use **Square slot** and **Fill slot** to check the framing. The four corner labels should remain inside the picture.

## Add a slot to your launcher

Add `homeroute-sdk-1.2.3.jar` or [the SDK Java sources](src/ev/homeroute/sdk/) to your app. The SDK has no dependencies beyond the Android platform. Place one `HomeRouteView` over your fallback in a hardware-accelerated native layout. The map fits the source inside the slot. Unused space shows the fallback behind it.

```java
// In your Activity, import ev.homeroute.sdk.HomeRouteView.
HomeRouteView map = new HomeRouteView(context);
slot.addView(map, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
map.setListener(state -> {
    // Update a label or a control in this page.
    statusLabel.setText(state.availability.name());
});
map.setPageActive(true);
map.connectSimulator();
```

Call the view's methods on the Android UI thread. Set the page inactive when the slot leaves the selected page, enters a preview, or should yield to other UI. The view also stops drawing when detached, hidden or out of window focus. The sample uses the available view bounds. Apply inner spacing in its parent layout if needed.

## Choose an output

| SDK call | Behavior |
|---|---|
| `setSimulationEnabled(true)` | Draw the synthetic map locally. No producer APK or permission required. |
| `connectSimulator()` | Attach a new graphics surface to the test-signed simulator. Call again after a failure to retry. |
| `connectLive()` | Retire any simulation and request an eligible live picture. Keep fallback visible while unavailable. |
| `disconnect()` or `setSimulationEnabled(false)` | Retire the target and show fallback. |

### Test with another launcher

Use a development variant. Add the following permission directly inside its manifest and sign your launcher and the rebuilt simulator APK with the same **development** certificate. The included simulator trusts the bundled example's signing identity. You can keep the SDK JAR unchanged. On hosts targeting API 30 or higher, also declare package visibility with `<queries><package android:name="ev.homeroute.simulator" /></queries>`.

```xml
<uses-permission android:name="ev.homeroute.simulator.BIND" />
```

For a ccNC-style launcher, mount the view as a native child on the card layer and move it with the card bounds. Explicitly call `setPageActive(false)` during edits, drags, previews, camera takeover or page loss. Only the active page should supply a target. A launcher can keep off-screen cards attached, so focus alone is insufficient. Remove the listener and disconnect when permanently recycling a slot. Rebuild applications against the new JAR because the view now extends FrameLayout.

### How the simulator works

The simulator accepts one target at a time. Both ends check the test signing identity. A versioned Binder transaction transfers an owner token, generation, bounds and Android Surface. The producer posts synthetic frames directly to the surface. No bitmaps are polled or sent through Binder. Each new size or session gets a fresh texture. The first texture update signals visibility. Losing eligibility hides the texture, retires its generation and unbinds. An absent producer never silently switches to local simulation.

A missing, denied or disconnected producer leaves fallback visible. If the constantly animated simulator produces no updates for four seconds, the SDK retires the target. A busy producer or protocol mismatch can also cause this timeout. Targets must fit within 1920 × 1080 pixels. These timeout and same-signer rules apply only to this synthetic test setup. A production integration needs independent launcher authorization and vehicle safety checks.

## Handle events

The listener receives an initial immutable [snapshot](src/ev/homeroute/sdk/HomeRouteState.java) and subsequent state changes on the UI thread. Each snapshot includes the source, reason, effective source pixel dimensions and tap eligibility. A redraw alone emits no event. Pass `null` to stop observing.

| Availability | Example reason | What the host can do |
|---|---|---|
| `UNAVAILABLE` | `SIMULATION_DISABLED`, `PAGE_INACTIVE`, `HOST_HIDDEN` or `EMPTY_BOUNDS`, producer failures or `LIVE_UNAVAILABLE` | Keep fallback available. The view is transparent. |
| `WAITING` | `AWAITING_DRAW` or `AWAITING_PRODUCER` | Leave the view in the layout so it can draw, including after a resize. |
| `VISIBLE` | `SIMULATED_PICTURE` or `REMOTE_PICTURE` | The current slot drew locally or received a texture update. Hide any placeholder text. |

Keep callbacks short. Avoid changing the view hierarchy during a callback because the first visible event occurs inside the draw pass. Use `View.post` to defer layout changes.

In 1.2.3, `tapEligible` and `requestNavigation()` always return `false`. The host owns gestures and fallback. The host must yield to vehicle UI and remove any preview or recording path for live pixels.

## Live output on Gen5W

Use a hardware-accelerated native slot in the primary HOME Activity. Set your launcher as Android’s default Home and call `map.connectLive()` in place of `map.connectSimulator()`. No developer allowlist, production signing key exchange or simulator permission is needed for live output. Tell users that your launcher can see the map. Never record, store or forward its pixels.

The receiver verifies the selected component, foreground task, single-package app UID, signer, installation timestamp, screen and lock state. System and shared UIDs are ineligible. The SDK contacts the installed DiPO and GPM packages only while a selected page can display a map. No active picture, unavailable provider, or factory ownership leaves the fallback visible. The SDK checks CarPlay first. Each handoff gets a fresh surface after the preceding producer releases its grant.

Keep fallback visible during `AWAITING_LIVE_FRAME`. The view reports `LIVE_PICTURE` with `CARPLAY` or `ANDROID_AUTO` after a swap and a texture update for the same surface. This does not prove that the picture is moving or that guidance is active. Set `setPageActive(false)` for covered pages, launcher previews, camera, valet or emergency UI. Use `disconnect()` to stop discovery.

The live API is experimental. The ordinary example APK does not become your default Home. ccNC Home 2.1.2.2 uses its own MapHost v1 service for the built-in Map widget. HomeRoute speaks that protocol directly, so the theme does not need this SDK.
