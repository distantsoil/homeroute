// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup.MarginLayoutParams;
import android.widget.FrameLayout;

/** Per-source texture siblings of the stock map, below the stock fade and vehicle artwork. */
public final class HomeSurface implements View.OnAttachStateChangeListener,
        TextureView.SurfaceTextureListener, Runnable {
    // Launcher receives this class without Bridge, so it carries its own copy.
    static final String ORIGIN =
            "HomeRoute by distantsoil, AGPL-3.0-only, https://github.com/distantsoil/homeroute";
    static final String SERVICE = "homeroutes", AA_SERVICE = "homeroutes.aa";
    static final String TOKEN = "homeroutes.Surface";
    static final int VISIBILITY = 1, REPLACE = 2;
    private final TextureView original;
    private final HomeSurface carPlay, androidAuto;
    private final Handler ui;
    private TextureView overlay;
    private IBinder receiver;
    private IBinder.DeathRecipient receiverDeath;
    private boolean attached, replacementPending, ready;
    private int generation;
    private String status;

    private final Binder callback = new Binder() {
        @Override protected boolean onTransact(final int code, Parcel data, Parcel reply, int flags) {
            if (Binder.getCallingUid() != 1000 || (code != VISIBILITY && code != REPLACE)) return false;
            data.enforceInterface(TOKEN);
            final int serial = data.readInt();
            final boolean visible = data.readInt() != 0;
            ui.post(new Runnable() { public void run() {
                if (serial == generation && overlay != null && receiver != null) {
                    if (code == REPLACE) {
                        // Only one automatic replacement per uninterrupted failure.
                        if (!replacementPending) {
                            removeOverlay();
                            replacementPending = true;
                            retry();
                        }
                        return;
                    }
                    if (visible) replacementPending = false;
                    setReady(visible);
                    status(visible ? "visible" : "hidden");
                }
            }});
            return true;
        }
    };

    private HomeSurface(TextureView view, HomeSurface primary) {
        original = view;
        carPlay = primary == null ? this : primary;
        ui = isCarPlay() ? new Handler(Looper.getMainLooper()) : primary.ui;
        androidAuto = isCarPlay() ? new HomeSurface(view, this) : this;
    }

    private boolean isCarPlay() { return carPlay == this; }

    public static void install(TextureView view) {
        view.addOnAttachStateChangeListener(new HomeSurface(view, null));
    }

    public static boolean openMaps(View stock, boolean carPlayConnected, boolean androidAutoConnected) {
        if (!carPlayConnected && !androidAutoConnected) return false;
        if (stock == null || !(stock.getParent() instanceof FrameLayout)) return false;
        FrameLayout parent = (FrameLayout) stock.getParent();
        int index = parent.indexOfChild(stock);
        if (index < 0) return false;
        for (int i=index+1; ; i++) {
            View sibling = parent.getChildAt(i);
            Object tag = sibling == null ? null : sibling.getTag();
            if (!(tag instanceof HomeSurface)) return false;
            HomeSurface owner = (HomeSurface) tag;
            if (owner.original != stock) return false;
            if (owner.overlay != sibling || !owner.canShow() || !sibling.isShown() || !(sibling.getAlpha() > 0f)) continue;

            boolean dipo = owner.isCarPlay();
            if (dipo ? !carPlayConnected : !androidAutoConnected || !stock.hasWindowFocus()) return false;

            // Both OEM receivers use CarPlayMode=1 for navigation and retain their display guards.
            Intent intent = new Intent(dipo ? "com.hkmc.intent.action.DIPO_CUSTOM_SHORTCUT"
                                            : "com.hkmc.intent.action.GPM_CUSTOM_SHORTCUT")
                    .setPackage(dipo ? "com.daudio.app.dipo" : "com.google.android.projection.sink")
                    .putExtra("CarPlayMode", 1);
            try {
                stock.getContext().sendBroadcast(intent);
                return true;
            } catch (SecurityException denied) {
                return false;
            }
        }
    }

    @Override public void onViewAttachedToWindow(View view) {
        attached = androidAuto.attached = true;
        ui.post(this);
        ui.post(androidAuto);
    }

    @Override public void onViewDetachedFromWindow(View view) {
        attached = androidAuto.attached = false;
        ui.removeCallbacks(this);
        ui.removeCallbacks(androidAuto);
        removeOverlay();
        androidAuto.removeOverlay();
    }

    private boolean canShow() {
        return ready && attached && overlay != null && receiver != null && receiver.isBinderAlive();
    }

    private void setReady(boolean visible) {
        ready=visible;
        if (carPlay.canShow()) {
            androidAuto.show(false);
            carPlay.show(true);
        } else {
            carPlay.show(false);
            androidAuto.show(androidAuto.canShow());
        }
    }

    private void show(boolean visible) {
        if (overlay != null) overlay.setAlpha(visible ? 1f : 0f);
    }

    private void removeOverlay() {
        disconnect();
        final TextureView old = overlay;
        overlay = null;
        if (old != null) {
            old.setSurfaceTextureListener(null);
            old.setAlpha(0f);
            ui.post(new Runnable() { public void run() {
                if (old.getParent() instanceof FrameLayout) ((FrameLayout) old.getParent()).removeView(old);
            }});
        }
    }

    @Override public void run() {
        if (!attached) return;
        ui.removeCallbacks(this);
        if (overlay == null && (isCarPlay() || receiver != null) && original.getParent() instanceof FrameLayout
                && original.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout parent = (FrameLayout) original.getParent();
            FrameLayout.LayoutParams stock = (FrameLayout.LayoutParams) original.getLayoutParams();
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams((MarginLayoutParams) stock);
            params.gravity = stock.gravity;
            overlay = new TextureView(original.getContext());
            overlay.setTag(this);
            overlay.setAlpha(0f);
            overlay.setOpaque(true);
            overlay.setClickable(false);
            overlay.setFocusable(false);
            overlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            overlay.setSurfaceTextureListener(this);
            int index = parent.indexOfChild(original) + 1;
            if (!isCarPlay() && carPlay.overlay != null && parent.getChildAt(index) == carPlay.overlay) index++;
            parent.addView(overlay, index, params);
        }
        if (receiver == null) {
            try {
                final IBinder found = (IBinder) Class.forName("android.os.ServiceManager")
                        .getMethod(isCarPlay() ? "getService" : "checkService", String.class)
                        .invoke(null, isCarPlay() ? SERVICE : AA_SERVICE);
                if (found != null) {
                    IBinder.DeathRecipient death = new IBinder.DeathRecipient() {
                        public void binderDied() {
                            ui.post(new Runnable() { public void run() {
                                if (receiver == found) reconnect();
                            }});
                        }
                    };
                    found.linkToDeath(death, 0);
                    receiverDeath = death;
                    receiver = found;
                    if (!isCarPlay() && overlay == null) ui.post(this);
                    else if (overlay != null && overlay.isAvailable())
                        sendSurface(overlay.getSurfaceTexture(), overlay.getWidth(), overlay.getHeight());
                }
            } catch (ReflectiveOperationException e) {
                android.util.Log.e("HomeRoutes", "Surface service lookup failed", e);
                return;
            } catch (RemoteException e) { receiver = null; }
        }
        if (receiver == null) retry();
    }

    private boolean current(SurfaceTexture texture) {
        return texture != null && overlay != null && overlay.getSurfaceTexture() == texture;
    }

    private void sendSurface(SurfaceTexture texture, int width, int height) {
        if (receiver == null || !current(texture) || !validSize(width,height)) return;
        setReady(false);
        Parcel data = Parcel.obtain();
        Surface surface = new Surface(texture);
        try {
            data.writeInterfaceToken(TOKEN);
            data.writeInt(++generation);
            data.writeStrongBinder(callback);
            data.writeInt(width); data.writeInt(height);
            data.writeInt(1); surface.writeToParcel(data, 0);
            receiver.transact(1, data, null, IBinder.FLAG_ONEWAY);
            status("surface-sent");
        } catch (RemoteException e) { reconnect(); }
        finally { surface.release(); data.recycle(); }
    }

    private void status(String value) {
        if (value.equals(status)) return;
        status=value;
        try {
            Class.forName("android.os.SystemProperties").getMethod("set",String.class,String.class)
                    .invoke(null,isCarPlay() ? "sys.ehr.home" : "sys.ehr.aa.home",value);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            android.util.Log.e("HomeRoutes","Home status unavailable",e);
        }
    }

    private void disconnect() {
        ++generation;
        replacementPending = false;
        setReady(false);
        if (isCarPlay() || overlay != null) status("disconnected");
        if (receiver != null) {
            Parcel data = Parcel.obtain();
            try {
                data.writeInterfaceToken(TOKEN); data.writeStrongBinder(callback);
                receiver.transact(2, data, null, IBinder.FLAG_ONEWAY);
            } catch (RemoteException ignored) { /* The stock map is already visible. */ }
            finally {
                data.recycle();
                receiver.unlinkToDeath(receiverDeath, 0);
                receiver = null;
                receiverDeath = null;
            }
        }
    }

    private void retry() {
        ui.removeCallbacks(this);
        ui.postDelayed(this, 1000);
    }
    private void reconnect() {
        disconnect();
        if (attached) retry();
    }
    private static boolean validSize(int width, int height) {
        return width >= 1 && width <= 1920 && height >= 1 && height <= 1080;
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { sendSurface(s,w,h); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { sendSurface(s,w,h); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) {
        if (current(s)) { disconnect(); if (attached) ui.post(this); }
        return true;
    }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s) {}
}
