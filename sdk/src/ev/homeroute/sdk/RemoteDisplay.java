// Copyright 2026 distantsoil
// SPDX-License-Identifier: Apache-2.0
package ev.homeroute.sdk;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.os.AsyncTask;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.widget.FrameLayout;

import static ev.homeroute.sdk.HomeRouteState.Reason.*;

/** A new instance and texture for every target. All ownership decisions run on the UI thread. */
final class RemoteDisplay implements ServiceConnection, TextureView.SurfaceTextureListener {
    interface Listener {
        void frame();
        void failed(HomeRouteState.Reason reason);
    }

    // The synthetic producer continuously animates. This timeout does not apply to phone maps.
    private static final long TIMEOUT_MS = 4000;
    private static final ComponentName SERVICE = new ComponentName(SimulatorProtocol.PACKAGE,
            SimulatorProtocol.SERVICE);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final IBinder owner = new Binder();
    private final HomeRouteView host;
    private final MapSession.Picture picture;
    private final long generation;
    private final Listener listener;
    private final Context context;
    private TextureView texture;
    private final IBinder live;
    private final IBinder.DeathRecipient death = () -> ui.post(() -> fail(PRODUCER_LOST));
    private boolean linked, swapped, updated;
    private IBinder producer;
    private boolean bound, sent, presented;
    private volatile boolean closed;
    private long lastUpdate;

    RemoteDisplay(HomeRouteView host, MapSession.Picture picture, long generation, IBinder live, Listener listener) {
        this.host = host;
        this.live = live;
        this.picture = picture;
        this.generation = generation;
        this.listener = listener;
        context = host.getContext();
    }

    void start() {
        // Avoid modifying the child list in layout or during a visibility dispatch.
        ui.post(this::open);
    }

    private void open() {
        if (closed) return;
        if (!host.isHardwareAccelerated() || picture.width > 1920 || picture.height > 1080) {
            fail(SURFACE_UNAVAILABLE);
            return;
        }
        if (live != null) {
            try {
                live.linkToDeath(death, 0);
                linked = true;
                producer = live;
            } catch (RemoteException lost) {
                fail(PRODUCER_LOST);
                return;
            }
        } else {
            try {
                PackageManager pm = context.getPackageManager();
                int signature = pm.checkSignatures(context.getPackageName(), SERVICE.getPackageName());
                if (signature != PackageManager.SIGNATURE_MATCH) {
                    fail(signature == PackageManager.SIGNATURE_UNKNOWN_PACKAGE ? PRODUCER_MISSING : PRODUCER_UNTRUSTED);
                    return;
                }
                bound = context.bindService(new Intent().setComponent(SERVICE), this, Context.BIND_AUTO_CREATE);
                if (!bound) {
                    fail(PRODUCER_MISSING);
                    return;
                }
            } catch (SecurityException denied) {
                fail(PRODUCER_UNTRUSTED);
                return;
            }
        }
        texture = new TextureView(context);
        texture.setOpaque(false);
        if (live != null) texture.setAlpha(0f);
        texture.setClickable(false);
        texture.setSurfaceTextureListener(this);
        host.addView(texture, new FrameLayout.LayoutParams(picture.width, picture.height, Gravity.CENTER));
        lastUpdate = SystemClock.uptimeMillis();
        if (live == null) ui.postDelayed(watch, TIMEOUT_MS);
    }

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (closed) return;
            long remaining = TIMEOUT_MS - (SystemClock.uptimeMillis() - lastUpdate);
            if (remaining <= 0) fail(PRODUCER_TIMEOUT);
            else ui.postDelayed(this, remaining);
        }
    };

    @Override public void onServiceConnected(ComponentName name, IBinder service) {
        if (closed) return;
        if (!SERVICE.equals(name) || producer != null ||
                context.getPackageManager().checkSignatures(context.getPackageName(), name.getPackageName())
                        != PackageManager.SIGNATURE_MATCH) {
            fail(PRODUCER_UNTRUSTED);
            return;
        }
        producer = service;
        offer();
    }

    @Override public void onServiceDisconnected(ComponentName name) { fail(PRODUCER_LOST); }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int w, int h) { offer(); }

    private void offer() {
        if (closed || sent || producer == null || texture == null || !texture.isAvailable()) return;
        SurfaceTexture target = texture.getSurfaceTexture();
        if (target == null) return;
        sent = true;
        send(new Surface(target));
    }

    private void send(final Surface surface) {
        // Serialize attach and detach, including across replacements. Keep Binder off the UI thread.
        final IBinder remote = producer;
        AsyncTask.SERIAL_EXECUTOR.execute(() -> {
            try {
                if (closed && surface != null) return;
                boolean ok = live != null
                        ? LiveChannel.send(live, surface, picture.width, picture.height)
                        : SimulatorProtocol.send(remote, owner, generation, surface, picture.width, picture.height);
                if (!ok) ui.post(() -> fail(PRODUCER_LOST));
            } catch (RemoteException | RuntimeException error) {
                ui.post(() -> fail(PRODUCER_LOST));
            } finally {
                if (surface != null) surface.release();
            }
        });
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {
        if (closed || !sent || surface != texture.getSurfaceTexture()) return;
        lastUpdate = SystemClock.uptimeMillis();
        updated = true;
        present();
    }

    void swapped() {
        if (closed || !sent || live == null) return;
        swapped = true;
        // A fully transparent TextureView may skip updates until it is drawn.
        texture.setAlpha(1f);
        present();
    }

    private void present() {
        if (updated && (live == null || swapped) && !presented) {
            presented = true;
            listener.frame();
        }
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int w, int h) {
        if (w != picture.width || h != picture.height) fail(SURFACE_UNAVAILABLE);
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        // A normal detach may be in progress. Let the parent retire its generation first.
        ui.post(() -> fail(SURFACE_UNAVAILABLE));
        return true;
    }

    private void fail(HomeRouteState.Reason reason) {
        if (!closed) listener.failed(reason);
    }

    void close() {
        if (closed) return;
        closed = true;
        ui.removeCallbacks(watch);
        if (texture != null) {
            texture.setAlpha(0f);
            texture.setSurfaceTextureListener(null);
            ui.post(() -> host.removeView(texture));
        }
        if (sent || live != null) send(null);
        if (linked) live.unlinkToDeath(death, 0);
        if (bound) context.unbindService(this);
    }
}
