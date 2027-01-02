// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

import static ev.homeroute.sdk.HomeRouteState.Availability.*;
import static ev.homeroute.sdk.HomeRouteState.Reason.*;

public final class HomeRouteViewTest {
    public static void main(String[] args) {
        new ViewScenario().remoteSession();
        new ViewScenario().drawOnlyEligiblePage();
        new ViewScenario().retireOnHostLoss();
        new ViewScenario().retireAnimationWhenListenerHidesPage();
    }

    private static final class ViewScenario {
        final HomeRouteView map = new HomeRouteView(new Context());
        final List<HomeRouteState> events = new ArrayList<>();

        ViewScenario() {
            map.setListener(events::add);
            map.setSimulationEnabled(true);
            map.setPageActive(true);
            map.layout(480, 480);
        }

        void remoteSession() {
            map.attach();
            map.focus(true);
            map.connectSimulator();
            RemoteDisplay a = RemoteDisplay.latest;
            assert a != null && last().reason == AWAITING_PRODUCER;
            assert !map.draw().hasDrawing && map.pendingFrame == null;
            a.listener.frame();
            assert last().availability == VISIBLE && !last().tapEligible;
            map.layout(800,480);
            RemoteDisplay b = RemoteDisplay.latest;
            assert a.closed && b != a;
            a.listener.frame();
            a.listener.failed(PRODUCER_LOST);
            assert last().availability == WAITING;
            b.listener.failed(PRODUCER_MISSING);
            assert b.closed && last().reason == PRODUCER_MISSING;
            map.connectSimulator();
            RemoteDisplay c = RemoteDisplay.latest;
            map.focus(false);
            assert c.closed;
            c.listener.frame();
            assertHidden(HOST_HIDDEN);
            map.focus(true);
            assert RemoteDisplay.latest != c;
            map.connectLive();
            assert RemoteDisplay.latest.closed;
            assertHidden(LIVE_UNAVAILABLE);
            map.setSimulationEnabled(true);
            assert map.draw().hasDrawing;
            map.disconnect();
            assertHidden(SIMULATION_DISABLED);
        }

        void drawOnlyEligiblePage() {
            assert !map.isClickable() : "The texture intercepted the host's gesture";
            map.attach();
            assertHidden(HOST_HIDDEN);
            map.focus(true);
            assert last().availability == WAITING;
            Canvas visible = map.draw();
            assert visible.text.contains("SIMULATED MAP");
            for (String label : new String[]{"TL", "TR", "BL", "BR"}) assert visible.text.contains(label);
            assert last().availability == VISIBLE && !map.requestNavigation();
            assert map.pendingFrame != null;

            int eventsAfterPresentation = events.size();
            map.draw();
            assert events.size() == eventsAfterPresentation : "A redraw duplicated the visible event";
            map.setPageActive(false);
            assertHidden(PAGE_INACTIVE);
            map.setPageActive(true);
            assert last().availability == WAITING;
            map.draw();
            map.layout(0, 480);
            assertHidden(EMPTY_BOUNDS);
            map.layout(480, 480);
            assert last().availability == WAITING;
            map.draw();
            map.setSimulationEnabled(false);
            assertHidden(SIMULATION_DISABLED);
        }

        void retireOnHostLoss() {
            map.attach();
            map.focus(true);
            map.draw();
            map.focus(false);
            assertHidden(HOST_HIDDEN);
            map.focus(true);
            map.draw();
            map.shown(false);
            assertHidden(HOST_HIDDEN);
            map.shown(true);
            map.draw();
            map.windowVisibility(View.GONE);
            assertHidden(HOST_HIDDEN);
            map.windowVisibility(View.VISIBLE);
            map.draw();
            map.detach();
            assertHidden(HOST_HIDDEN);
            int beforeRemoval = events.size();
            map.setListener(null);
            map.attach();
            map.draw();
            assert events.size() == beforeRemoval : "Retired listener still received state";
        }

        void retireAnimationWhenListenerHidesPage() {
            map.attach();
            map.focus(true);
            map.setListener(state -> {
                events.add(state);
                if (state.availability == VISIBLE) map.setPageActive(false);
            });
            map.draw();
            assertHidden(PAGE_INACTIVE);
        }

        private HomeRouteState last() {
            return events.get(events.size() - 1);
        }

        private void assertHidden(HomeRouteState.Reason reason) {
            assert last().availability == UNAVAILABLE && last().reason == reason;
            assert !map.draw().hasDrawing : "Map drew over the fallback";
            assert map.pendingFrame == null : "A hidden slot retained an animation callback";
            assert !map.requestNavigation();
        }
    }
}
