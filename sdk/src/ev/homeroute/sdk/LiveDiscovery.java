// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;

/** Only an eligible live slot looks up receiver endpoints. No service is started. */
final class LiveDiscovery implements Runnable {
    private static final String CAR = "com.daudio.app.dipo", AUTO = "com.google.android.projection.sink";
    private static final String ACTION = "ev.homeroute.live.DISCOVER_V1";
    private static final String ENDPOINT = "ev.homeroute.live.endpoint";
    private static final String OPEN = "ev.homeroute.live.open.v1";
    private static final long RETRY_MS = 2000, LEASE_MS = 5000;
    private final HomeRouteView view;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean stopped, usingAuto;
    private int request;

    LiveDiscovery(HomeRouteView view) { this.view = view; }

    void start() {
        // Don't poll privileged receivers from a demo activity or a software-rendered slot.
        // The receiver checks the real caller independently before making any offer.
        try {
            Context context = view.getContext();
            ResolveInfo home = context.getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                    PackageManager.MATCH_DEFAULT_ONLY);
            if (view.isHardwareAccelerated() && home != null && home.activityInfo != null &&
                    context.getPackageName().equals(home.activityInfo.packageName)) ui.post(this);
        } catch (RuntimeException unavailable) {
            // A slot cannot request live output until the system has a selected Home.
        }
    }
    void stop() { stopped = true; ui.removeCallbacks(this); }

    @Override public void run() {
        if (stopped || (!usingAuto && !view.needsLive())) return;
        query(false);
    }

    private void query(boolean aa) {
        int id = ++request;
        String name = aa ? AUTO : CAR;
        Context context = view.getContext();
        // Order and package scope matter. No endpoint is taken from an unsolicited intent.
        try {
            ApplicationInfo app = context.getPackageManager().getApplicationInfo(name, 0);
            if (app.uid != 1000 || (app.flags & ApplicationInfo.FLAG_SYSTEM) == 0 || !app.enabled) {
                missing(aa);
                return;
            }
            Intent intent = new Intent(ACTION).setPackage(name)
                    .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY);
            context.sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override public void onReceive(Context unused, Intent result) {
                    if (stopped || request != id) return;
                    Bundle extras = getResultExtras(false);
                    IBinder endpoint = extras == null ? null : extras.getBinder(ENDPOINT);
                    if (endpoint == null || !endpoint.isBinderAlive()) { missing(aa); return; }
                    if (usingAuto && !aa) {
                        // Withdraw first. Either receiver can win only after confirmed retirement.
                        view.connectLive();
                    } else if (view.needsLive()) {
                        connect(endpoint, aa, app.uid);
                    }
                }
            }, ui, 0, null, null);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            missing(aa);
        }
    }

    private void missing(boolean aa) {
        if (stopped) return;
        if (!aa && !usingAuto) query(true);
        else ui.postDelayed(this, RETRY_MS);
    }

    private void connect(IBinder endpoint, boolean aa, int expectedUid) {
        usingAuto = aa;
        // Only the endpoint returned by the targeted system package receives this capability.
        LiveChannel channel = new LiveChannel(view,
                uid -> uid == expectedUid && endpoint.isBinderAlive(), LEASE_MS);
        if (aa) ui.postDelayed(this, RETRY_MS);
        AsyncTask.SERIAL_EXECUTOR.execute(() -> {
            Parcel p = Parcel.obtain();
            try {
                p.writeInterfaceToken(OPEN);
                p.writeStrongBinder(channel);
                if (endpoint.transact(IBinder.FIRST_CALL_TRANSACTION, p, null, IBinder.FLAG_ONEWAY)) return;
            } catch (RemoteException | RuntimeException gone) {
                // Retire this generation and retry only if the page is still eligible.
            } finally {
                p.recycle();
            }
            ui.post(() -> view.endLive(channel));
        });
    }
}
