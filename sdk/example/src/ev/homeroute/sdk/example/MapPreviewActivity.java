// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk.example;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ToggleButton;
import ev.homeroute.sdk.HomeRouteState;
import ev.homeroute.sdk.HomeRouteView;

public final class MapPreviewActivity extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private int mode;
    private ToggleButton page, square;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff0d141b);
        int padding = dp(12);
        root.setPadding(padding, padding, padding, padding);

        TextView title = text("HomeRoute preview", 24);
        root.addView(title, MATCH, WRAP);
        LinearLayout controls = new LinearLayout(this);
        root.addView(controls, MATCH, WRAP);
        Button source = new Button(this);
        source.setAllCaps(false);
        controls.addView(source, new LinearLayout.LayoutParams(0, WRAP, 1));
        page = toggle(controls, "Page selected", "Page inactive");
        square = toggle(controls, "Square slot", "Fill slot");

        FrameLayout panel = new FrameLayout(this);
        root.addView(panel, new LinearLayout.LayoutParams(MATCH, 0, 1));
        FrameLayout slot = new FrameLayout(this);
        panel.addView(slot, new FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER));
        TextView fallback = text("Launcher fallback", 19);
        fallback.setGravity(Gravity.CENTER);
        fallback.setBackgroundColor(0xff1a2a36);
        slot.addView(fallback, new FrameLayout.LayoutParams(MATCH, MATCH));
        HomeRouteView map = new HomeRouteView(this);
        slot.addView(map, new FrameLayout.LayoutParams(MATCH, MATCH));

        TextView status = text("", 15);
        status.setLines(2); // Keep the map bounds stable when a status line wraps.
        status.setPadding(0, dp(8), 0, 0);
        root.addView(status, MATCH, WRAP);
        map.setListener(state -> status.setText(statusText(state)));
        source.setOnClickListener(view -> {
            mode = (mode + 1) % 4;
            selectSource(source, map);
        });
        page.setOnCheckedChangeListener((button, checked) -> map.setPageActive(checked));
        square.setOnCheckedChangeListener((button, checked) -> fitSlot(panel, slot, checked));
        panel.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) ->
                fitSlot(panel, slot, square.isChecked()));
        mode = savedInstanceState == null ? 0 : savedInstanceState.getInt("source");
        page.setChecked(savedInstanceState == null || savedInstanceState.getBoolean("page", true));
        square.setChecked(savedInstanceState != null && savedInstanceState.getBoolean("square"));
        selectSource(source, map);
        setContentView(root);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("source", mode);
        out.putBoolean("page", page.isChecked());
        out.putBoolean("square", square.isChecked());
    }

    private void selectSource(Button source, HomeRouteView map) {
        switch (mode) {
            case 0: source.setText("Source: local"); map.setSimulationEnabled(true); break;
            case 1: source.setText("Source: remote"); map.connectSimulator(); break;
            case 2: source.setText("Source: live"); map.connectLive(); break;
            case 3: source.setText("Source: off"); map.disconnect(); break;
        }
    }

    private void fitSlot(FrameLayout panel, FrameLayout slot, boolean square) {
        FrameLayout.LayoutParams size = (FrameLayout.LayoutParams) slot.getLayoutParams();
        int edge = square ? Math.min(panel.getWidth(), panel.getHeight()) : MATCH;
        if (size.width == edge && size.height == edge) return;
        size.width = size.height = edge;
        slot.setLayoutParams(size);
    }

    private ToggleButton toggle(LinearLayout parent, String on, String off) {
        ToggleButton button = new ToggleButton(this);
        button.setTextOn(on);
        button.setTextOff(off);
        button.setText(off);
        button.setAllCaps(false);
        parent.addView(button, new LinearLayout.LayoutParams(0, WRAP, 1));
        return button;
    }

    private TextView text(String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(0xffe6f4f7);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String statusText(HomeRouteState state) {
        switch (state.reason) {
            case SIMULATION_DISABLED: return "Simulation off";
            case PAGE_INACTIVE: return "Page inactive";
            case HOST_HIDDEN: return "Waiting for the preview window";
            case EMPTY_BOUNDS: return "Waiting for panel layout";
            case AWAITING_DRAW: return "Waiting for the first simulated frame";
            case AWAITING_PRODUCER: return "Waiting for simulator frames";
            case REMOTE_PICTURE: return "Remote simulator visible · 832 × 720";
            case PRODUCER_MISSING: return "Install the simulator APK and retry";
            case PRODUCER_UNTRUSTED: return "Check app signatures and simulator permission";
            case PRODUCER_LOST: return "Simulator disconnected";
            case PRODUCER_TIMEOUT: return "Simulator busy or no frames received";
            case SURFACE_UNAVAILABLE: return "Graphics surface unavailable";
            case AWAITING_LIVE_FRAME: return "Waiting for an authorized picture";
            case LIVE_PICTURE: return "Map visible";
            case LIVE_UNAVAILABLE: return "Waiting for a compatible default Home app and phone map";
            case SIMULATED_PICTURE: return "Simulated map visible · " + state.pictureWidth + " × " + state.pictureHeight;
            default: throw new AssertionError(state.reason);
        }
    }
}
