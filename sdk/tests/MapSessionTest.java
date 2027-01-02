// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import java.util.ArrayList;
import java.util.List;

import static ev.homeroute.sdk.HomeRouteState.Availability.*;
import static ev.homeroute.sdk.HomeRouteState.Reason.*;
import static ev.homeroute.sdk.HomeRouteState.Source.*;

public final class MapSessionTest {
    public static void main(String[] args) {
        stateTransitions();
        listenerReplacement();
        aspectFit();
        switchSources();
        authorizedSurface();
    }

    private static void authorizedSurface() {
        MapSession s = selected();
        List<HomeRouteState> events = new ArrayList<>();
        s.setListener(events::add);
        assert !s.offerLive(false, 624, 540);
        s.connectLive();
        assert !s.offerLive(false, 0, 540);
        assert s.offerLive(false, 624, 540);
        long car = s.generation();
        assert last(events).source == CARPLAY && last(events).availability == WAITING;
        assert last(events).pictureWidth == 624;
        assertBounds(s.picture(), 0, 32, 480, 415);
        s.markPresented(car);
        assert last(events).availability == VISIBLE && !last(events).tapEligible;
        s.setPageActive(false);
        assert s.picture() == null && !s.offerLive(true, 832, 720);
        s.setPageActive(true);
        assert last(events).reason == LIVE_UNAVAILABLE;
        assert s.offerLive(true, 832, 720);
        s.markPresented(car);
        assert last(events).availability == WAITING && last(events).source == ANDROID_AUTO;
        s.markPresented(s.generation());
        assert last(events).reason == LIVE_PICTURE;
        s.setBounds(900, 540);
        assert s.picture() == null && last(events).reason == LIVE_UNAVAILABLE;
    }

    private static void switchSources() {
        MapSession s = selected();
        List<HomeRouteState> events = new ArrayList<>();
        s.setListener(events::add);
        long local = s.generation();
        s.connectSimulator();
        long remote = s.generation();
        s.markPresented(local);
        assert last(events).source == REMOTE_SIMULATION && last(events).availability == WAITING;
        s.markPresented(remote);
        assert last(events).availability == VISIBLE && last(events).source == REMOTE_SIMULATION;
        s.setBounds(700, 400);
        s.remoteFailure(remote, PRODUCER_LOST);
        assert last(events).availability == WAITING;
        s.remoteFailure(s.generation(), PRODUCER_LOST);
        assert last(events).reason == PRODUCER_LOST && s.picture() == null;
        s.connectSimulator();
        assert last(events).availability == WAITING;
        s.connectLive();
        s.markPresented(remote);
        assert last(events).reason == LIVE_UNAVAILABLE && s.picture() == null;
        assert last(events).source == NONE && !last(events).tapEligible;
        s.setHostVisible(false);
        s.setHostVisible(true);
        assert last(events).reason == LIVE_UNAVAILABLE;
    }

    private static MapSession selected() {
        MapSession session = new MapSession();
        session.setHostVisible(true);
        session.setPageActive(true);
        session.setBounds(480, 480);
        session.setSimulationEnabled(true);
        return session;
    }

    private static void stateTransitions() {
        MapSession session = new MapSession();
        List<HomeRouteState> events = new ArrayList<>();
        session.setListener(events::add);
        assert events.size() == 1 : "A new listener must receive the initial snapshot";
        assert events.get(0).availability == UNAVAILABLE;
        assert events.get(0).reason == SIMULATION_DISABLED;
        assert events.get(0).source == NONE;
        assert events.get(0).pictureWidth == 0 && events.get(0).pictureHeight == 0;
        assert session.picture() == null;

        session.setHostVisible(true);
        session.setBounds(480, 480);
        session.setSimulationEnabled(true);
        assert last(events).reason == PAGE_INACTIVE;
        session.setPageActive(true);
        long first = session.generation();
        assert last(events).availability == WAITING && last(events).reason == AWAITING_DRAW;
        assert last(events).source == SIMULATION;
        assert last(events).pictureWidth == 832 && last(events).pictureHeight == 720;
        session.markPresented(first);
        assert last(events).availability == VISIBLE && last(events).reason == SIMULATED_PICTURE;

        session.setBounds(960, 450);
        assert session.generation() != first;
        session.markPresented(first);
        assert last(events).availability == WAITING : "An old draw revealed a resized target";
        session.markPresented(session.generation());
        assert last(events).availability == VISIBLE;

        long beforeDisconnect = session.generation();
        session.setSimulationEnabled(false);
        assert last(events).availability == UNAVAILABLE && session.picture() == null;
        session.markPresented(beforeDisconnect);
        assert last(events).availability == UNAVAILABLE : "An old draw revealed a disconnected target";
        session.setSimulationEnabled(true);
        session.markPresented(beforeDisconnect);
        assert last(events).availability == WAITING : "A new connection reused the old draw";
        session.markPresented(session.generation());
        assert last(events).availability == VISIBLE;
        session.setPageActive(false);
        assert last(events).reason == PAGE_INACTIVE && session.picture() == null;
        session.setPageActive(true);
        assert last(events).availability == WAITING;
        for (HomeRouteState state : events) assert !state.tapEligible;
        assert events.get(0).reason == SIMULATION_DISABLED : "A snapshot changed after delivery";
    }

    private static void listenerReplacement() {
        MapSession session = selected();
        List<HomeRouteState> old = new ArrayList<>();
        List<HomeRouteState> replacement = new ArrayList<>();
        HomeRouteState.Listener first = old::add;
        session.setListener(first);
        session.setListener(first);
        session.markPresented(session.generation());
        session.markPresented(session.generation());
        session.setPageActive(true);
        session.setBounds(480, 480);
        assert old.size() == 2 : "Repeated selection, drawing, or observation flooded the listener";
        session.setListener(replacement::add);
        assert replacement.size() == 1 && last(replacement).availability == VISIBLE;
        session.setHostVisible(false);
        assert old.size() == 2 && replacement.size() == 2;
        assert last(replacement).reason == HOST_HIDDEN && session.picture() == null;
        session.setListener(null);
        session.setHostVisible(true);
        session.markPresented(session.generation());
        assert replacement.size() == 2 : "A removed listener still received events";
    }

    private static void aspectFit() {
        MapSession session = selected();
        assertBounds(session.picture(), 0, 32, 480, 415);
        session.setBounds(960, 450);
        assertBounds(session.picture(), 220, 0, 520, 450);
        session.setBounds(1, 3);
        assertBounds(session.picture(), 0, 1, 1, 1);
        session.setBounds(3, 1);
        assertBounds(session.picture(), 1, 0, 1, 1);
        session.setBounds(0, 400);
        List<HomeRouteState> events = new ArrayList<>();
        session.setListener(events::add);
        assert session.picture() == null && last(events).reason == EMPTY_BOUNDS;
    }

    private static HomeRouteState last(List<HomeRouteState> states) {
        return states.get(states.size() - 1);
    }

    private static void assertBounds(MapSession.Picture picture, int left, int top, int width, int height) {
        assert picture.left == left && picture.top == top;
        assert picture.width == width && picture.height == height;
    }
}
