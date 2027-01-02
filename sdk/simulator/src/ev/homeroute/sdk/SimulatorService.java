// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.view.Surface;

/** Separate test APK. Only runs while bound, with one synthetic output at a time. */
public final class SimulatorService extends Service {
    private final HandlerThread thread = new HandlerThread("HomeRouteSimulator");
    private final OutputLease lease = new OutputLease();
    private final SimulatedMap map = new SimulatedMap();
    private Handler render;
    private Target active;
    private volatile boolean stopping;

    @Override public void onCreate() {
        super.onCreate();
        thread.start();
        render = new Handler(thread.getLooper());
    }

    @Override public IBinder onBind(Intent intent) { return endpoint; }

    private final Binder endpoint = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != SimulatorProtocol.ATTACH && code != SimulatorProtocol.DETACH)
                return super.onTransact(code, data, reply, flags);
            if (stopping || getPackageManager().checkSignatures(Binder.getCallingUid(), Process.myUid())
                    != PackageManager.SIGNATURE_MATCH) return false;
            data.enforceInterface(SimulatorProtocol.TOKEN);
            IBinder owner = data.readStrongBinder();
            long serial = data.readLong();
            if (owner == null || serial <= 0) return false;
            if (code == SimulatorProtocol.DETACH)
                return render.post(() -> retire(owner, serial));
            int width = data.readInt(), height = data.readInt();
            Surface surface = Surface.CREATOR.createFromParcel(data);
            if (surface == null) return false;
            if (render.post(() -> attach(owner, serial, surface, width, height))) return true;
            surface.release();
            return false;
        }
    };

    private void attach(IBinder owner, long serial, Surface surface, int width, int height) {
        if (stopping || !surface.isValid() || !lease.claim(owner, serial, width, height)) {
            surface.release();
            return;
        }
        active = new Target(owner, serial, surface);
        try {
            owner.linkToDeath(active, 0);
            active.linked = true;
            render.post(active);
        } catch (RemoteException gone) {
            retire(owner, serial);
        }
    }

    private void retire(IBinder owner, long serial) {
        if (!lease.retire(owner, serial)) return;
        Target old = active;
        active = null;
        render.removeCallbacks(old);
        if (old.linked) old.owner.unlinkToDeath(old, 0);
        old.surface.release();
    }

    private final class Target implements IBinder.DeathRecipient, Runnable {
        final IBinder owner;
        final long serial;
        final Surface surface;
        final long start = System.nanoTime();
        boolean linked;

        Target(IBinder owner, long serial, Surface surface) {
            this.owner = owner;
            this.serial = serial;
            this.surface = surface;
        }

        @Override public void binderDied() {
            render.post(() -> retire(owner, serial));
        }

        @Override public void run() {
            if (active != this || stopping) return;
            try {
                Canvas canvas = surface.lockCanvas(null);
                try {
                    canvas.scale((float) canvas.getWidth() / MapSession.SOURCE_WIDTH,
                            (float) canvas.getHeight() / MapSession.SOURCE_HEIGHT);
                    map.draw(canvas, (System.nanoTime() - start) / 1_000_000_000.0);
                } finally {
                    surface.unlockCanvasAndPost(canvas);
                }
                render.postDelayed(this, 80);
            } catch (RuntimeException unavailable) {
                retire(owner, serial);
            }
        }
    }

    @Override public void onDestroy() {
        stopping = true;
        render.post(() -> {
            if (active != null) retire(active.owner, active.serial);
            thread.quitSafely();
        });
        super.onDestroy();
    }
}
