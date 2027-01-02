// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;

import android.content.Context;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ServiceManager;
import android.os.SystemProperties;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/** Real HomeSurface control flow; synthetic traversal is not Android graphics evidence. */
public final class HomeSurfaceTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static final class BroadcastContext extends Context {
        int attempts, sends;
        boolean denied;
        Intent last;
        @Override public void sendBroadcast(Intent intent) {
            attempts++;
            if (denied) throw new SecurityException("Test broadcast refused");
            sends++;
            last=intent;
        }
    }
    private static TextureView stockView(Context context) {
        return new TextureView(context) {
            @Override public Context getContext() { return context; }
        };
    }
    private static void fallsBack(TextureView stock, BroadcastContext context, String state) {
        fallsBack(stock, context, true, true, state);
    }
    private static void fallsBack(TextureView stock, BroadcastContext context, boolean carPlay, boolean aa, String state) {
        int attempts=context.attempts;
        check(!HomeSurface.openMaps(stock,carPlay,aa),state+" suppressed the stock tap");
        check(context.attempts == attempts,state+" attempted a broadcast");
    }
    private static void opensMaps(TextureView stock, BroadcastContext context) {
        opensMaps(stock, context, true, false, "com.hkmc.intent.action.DIPO_CUSTOM_SHORTCUT", "com.daudio.app.dipo");
    }
    private static void opensAaMaps(TextureView stock, BroadcastContext context) {
        opensMaps(stock, context, false, true, "com.hkmc.intent.action.GPM_CUSTOM_SHORTCUT", "com.google.android.projection.sink");
    }
    private static void opensMaps(TextureView stock, BroadcastContext context, boolean carPlay, boolean aa,
                                  String action, String target) {
        int attempts=context.attempts, sends=context.sends;
        check(HomeSurface.openMaps(stock,carPlay,aa),"Visible HomeRoute map did not suppress the stock tap");
        check(context.attempts == attempts+1 && context.sends == sends+1,"Tap did not send exactly one broadcast");
        check(action.equals(context.last.getAction()) && target.equals(context.last.getPackage())
            && context.last.getIntExtra("CarPlayMode",-1) == 1,"Tap did not send the visible source's OEM map shortcut");
    }
    private static final class Receiver extends Binder {
        IBinder owner;
        int serial, sends, disconnects, width, height;
        DeathRecipient death;
        boolean alive=true;
        @Override public boolean isBinderAlive() { return alive; }
        @Override public boolean pingBinder() { return alive; }
        @Override public void linkToDeath(DeathRecipient recipient, int flags) { death=recipient; }
        @Override public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
            check(death == recipient,"Unlinked a different receiver's death notification");
            death=null;
            return true;
        }
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            data.enforceInterface(HomeSurface.TOKEN);
            if (code == 1) {
                serial=data.readInt(); owner=data.readStrongBinder(); sends++;
                width=data.readInt(); height=data.readInt();
            } else if (code == 2) {
                check(data.readStrongBinder() == owner,"Unrelated owner disconnected"); disconnects++;
            } else throw new AssertionError("Unexpected transaction");
            return true;
        }
        void visibility(int generation, boolean visible) throws Exception {
            callback(HomeSurface.VISIBILITY,generation,visible);
        }
        void callback(int code, int generation, boolean visible) throws Exception {
            Parcel data=Parcel.obtain();
            try {
                data.writeInterfaceToken(HomeSurface.TOKEN); data.writeInt(generation); data.writeInt(visible ? 1 : 0);
                owner.transact(code,data,null,IBinder.FLAG_ONEWAY);
            } finally { data.recycle(); }
        }
    }
    private static void status(String value) {
        check(value.equals(SystemProperties.values.get("sys.ehr.home")),"Wrong retained Home stage");
        check("native-evidence".equals(SystemProperties.values.get("sys.ehr.status")),"Home masked native detail");
        check("java-evidence".equals(SystemProperties.values.get("sys.ehr.java")),"Home masked Java failure");
    }
    private static void replacementRearms(String event) throws Exception {
        Handler ui=new Handler(Looper.getMainLooper());
        Receiver receiver=new Receiver();
        ServiceManager.service=receiver;
        FrameLayout parent=new FrameLayout();
        TextureView stock=stockView(new BroadcastContext());
        parent.addView(stock,0,new FrameLayout.LayoutParams(new ViewGroup.MarginLayoutParams()));
        HomeSurface.install(stock);
        stock.attachment.onViewAttachedToWindow(stock); ui.runAll();
        TextureView overlay=(TextureView)parent.children.get(1);
        overlay.surface=new SurfaceTexture(1);
        overlay.listener.onSurfaceTextureAvailable(overlay.surface,800,480);
        receiver.callback(HomeSurface.REPLACE,receiver.serial,false); ui.runAll();
        if ("detach".equals(event)) {
            stock.attachment.onViewDetachedFromWindow(stock); ui.runDelayed();
            check(parent.children.size() == 1,"Detached Home recreated an overlay");
            stock.attachment.onViewAttachedToWindow(stock); ui.runAll();
        } else ui.runDelayed();
        overlay=(TextureView)parent.children.get(1);
        overlay.surface=new SurfaceTexture(2);
        overlay.listener.onSurfaceTextureAvailable(overlay.surface,800,480);
        if ("visible".equals(event)) {
            receiver.visibility(receiver.serial,true); ui.runAll();
        } else if ("texture".equals(event)) {
            overlay.listener.onSurfaceTextureDestroyed(overlay.surface);
            overlay.surface=null; ui.runAll();
            overlay.surface=new SurfaceTexture(3);
            overlay.listener.onSurfaceTextureAvailable(overlay.surface,800,480);
        } else if ("receiver".equals(event)) {
            receiver.death.binderDied();
            receiver=new Receiver(); ServiceManager.service=receiver;
            ui.runAll(); ui.runDelayed();
        }
        receiver.callback(HomeSurface.REPLACE,receiver.serial,false); ui.runAll(); ui.runDelayed();
        check(parent.children.size() == 2 && parent.children.get(1) != overlay && overlay.listener == null,
            "Recovery remained blocked after "+event);
        stock.attachment.onViewDetachedFromWindow(stock); ui.runAll();
    }
    private static void competingSources() throws Exception {
        Handler ui=new Handler(Looper.getMainLooper());
        Receiver cp=new Receiver(), aa=new Receiver();
        ServiceManager.service=cp; ServiceManager.aaService=aa;
        BroadcastContext context=new BroadcastContext();
        FrameLayout parent=new FrameLayout();
        TextureView stock=stockView(context), fade=new TextureView(context);
        FrameLayout.LayoutParams slot=new FrameLayout.LayoutParams(new ViewGroup.MarginLayoutParams());
        parent.addView(stock,0,slot); parent.addView(fade,1,slot);
        HomeSurface.install(stock);
        stock.attachment.onViewAttachedToWindow(stock); ui.runAll();
        check(parent.children.size() == 4 && parent.children.get(3) == fade,"Overlays disturbed the OEM fade order");
        TextureView cpView=(TextureView)parent.children.get(1), aaView=(TextureView)parent.children.get(2);
        cpView.surface=new SurfaceTexture(1); aaView.surface=new SurfaceTexture(2);
        cpView.listener.onSurfaceTextureAvailable(cpView.surface,800,480);
        check(cp.sends == 1 && aa.sends == 0,"CarPlay texture was offered to the AA renderer");
        aaView.listener.onSurfaceTextureAvailable(aaView.surface,800,480);
        check(cp.sends == 1 && aa.sends == 1,"AA texture was offered to the CarPlay renderer");
        aa.visibility(aa.serial,true); ui.runAll();
        check(cpView.getAlpha() == 0 && aaView.getAlpha() == 1,"AA did not fill the idle stock slot");
        opensAaMaps(stock,context);
        fallsBack(stock,context,false,false,"AA deactivated before its overlay cleared");
        fallsBack(stock,context,true,false,"CarPlay connected over stale AA output");
        stock.windowFocused=false;
        fallsBack(stock,context,false,true,"AA tap queued before Home lost focus");
        stock.windowFocused=true;
        aa.visibility(aa.serial,false); ui.runAll();
        fallsBack(stock,context,false,true,"Active AA with hidden output");
        aa.visibility(aa.serial,true); ui.runAll();
        cp.visibility(cp.serial,true); ui.runAll();
        check(cpView.getAlpha() == 1 && aaView.getAlpha() == 0,"CarPlay did not take priority over AA");
        opensMaps(stock,context,true,true,"com.hkmc.intent.action.DIPO_CUSTOM_SHORTCUT","com.daudio.app.dipo");
        fallsBack(stock,context,false,true,"AA connected under stale CarPlay output");
        cp.visibility(cp.serial,false); ui.runAll();
        check(cpView.getAlpha() == 0 && aaView.getAlpha() == 1,"CarPlay stop hid the still-live AA output");
        opensAaMaps(stock,context);
        aa.alive=false;
        fallsBack(stock,context,"Visible AA whose receiver died before notification");
        aa.death.binderDied(); ui.runAll();
        check(aaView.getAlpha() == 0 && aa.disconnects == 1 && cp.disconnects == 0,
            "AA disconnect left a visible texture or disturbed CarPlay");
        aa.visibility(aa.serial,true); ui.runAll();
        fallsBack(stock,context,"AA visibility queued for a disconnected receiver");
        stock.attachment.onViewDetachedFromWindow(stock); ui.runAll();
        check(parent.children.size() == 2 && parent.children.get(1) == fade,
            "Detach did not restore the OEM map and fade only");
        ServiceManager.aaService=null;
    }

    public static void main(String[] args) throws Exception {
        SystemProperties.values.put("sys.ehr.status","native-evidence");
        SystemProperties.values.put("sys.ehr.java","java-evidence");
        Receiver receiver=new Receiver(); ServiceManager.service=receiver;
        BroadcastContext context=new BroadcastContext();
        TextureView original=stockView(context); FrameLayout parent=new FrameLayout();
        FrameLayout.LayoutParams stock=new FrameLayout.LayoutParams(new ViewGroup.MarginLayoutParams());
        stock.leftMargin=722; stock.gravity=3;
        Object stockTag=new Object();
        original.setTag(stockTag);
        parent.addView(original,0,stock);
        fallsBack(original,context,"Stock map without an owner");
        HomeSurface.install(original);
        original.attachment.onViewAttachedToWindow(original);
        Handler ui=new Handler(Looper.getMainLooper()); ui.runAll();
        check(parent.children.size() == 2 && parent.children.get(0) == original,"Stock map was replaced instead of preserved");
        TextureView overlay=(TextureView)parent.children.get(1);
        FrameLayout.LayoutParams overlayParams=(FrameLayout.LayoutParams)overlay.getLayoutParams();
        check(overlayParams != stock && overlayParams.leftMargin == 722 && overlayParams.gravity == 3,
            "Overlay did not copy the stock placement independently");
        check(original.getAlpha() == 1 && parent.getAlpha() == 1 && overlay.getAlpha() == 0,
            "Startup hid stock content or showed an unready overlay");
        check(receiver.sends == 0,"Unavailable Surface was handed off");
        overlay.surface=new SurfaceTexture(1);
        overlay.listener.onSurfaceTextureAvailable(overlay.surface,800,480);
        check(receiver.sends == 1,"Available Surface was not handed off"); status("surface-sent");
        fallsBack(original,context,"Hidden overlay awaiting its first frame");
        receiver.visibility(receiver.serial,true); ui.runAll();
        check(overlay.getAlpha() == 1,"Matching successful output did not show overlay"); status("visible");
        check(original.getTag() == stockTag,"HomeRoute replaced the stock map tag");
        opensMaps(original,context);
        context.denied=true;
        int attempts=context.attempts, broadcasts=context.sends;
        check(!HomeSurface.openMaps(original,true,false),"Denied broadcast suppressed the stock tap");
        check(context.attempts == attempts+1 && context.sends == broadcasts,"Denied tap did not fail a single broadcast");
        context.denied=false;

        TextureView other=stockView(context);
        parent.addView(other,1,new FrameLayout.LayoutParams(stock));
        fallsBack(other,context,"Stock view beside another owner's visible overlay");
        fallsBack(original,context,"Stock map whose overlay is no longer its next sibling");
        parent.removeView(other);

        int writes=SystemProperties.writes.get("sys.ehr.home").size();
        receiver.visibility(receiver.serial,true); ui.runAll();
        check(SystemProperties.writes.get("sys.ehr.home").size() == writes,"Repeated visibility spammed diagnostics");
        int oldSerial=receiver.serial;
        overlay.listener.onSurfaceTextureSizeChanged(overlay.surface,0,480);
        overlay.listener.onSurfaceTextureSizeChanged(overlay.surface,1921,480);
        check(receiver.serial == oldSerial && overlay.getAlpha() == 1,"Invalid size hid a valid map");
        overlay.listener.onSurfaceTextureSizeChanged(overlay.surface,900,500);
        check(receiver.width == 900 && receiver.height == 500,"Handoff ignored callback dimensions");
        check(overlay.getAlpha() == 0,"Resized overlay showed stale buffer"); status("surface-sent");
        receiver.visibility(oldSerial,true); ui.runAll();
        check(overlay.getAlpha() == 0,"Old generation revealed new target"); status("surface-sent");
        fallsBack(original,context,"Visible callback for the retired generation");
        receiver.visibility(receiver.serial,true); ui.runAll(); status("visible");
        receiver.visibility(receiver.serial,false); ui.runAll(); status("hidden");
        check(overlay.getAlpha() == 0,"Hidden callback left overlay covering map");
        fallsBack(original,context,"Previously visible overlay hidden by the receiver");
        receiver.visibility(receiver.serial,true); // Queued immediately before detach.
        TextureView.SurfaceTextureListener staleListener=overlay.listener;
        SurfaceTexture staleTexture=overlay.surface;
        original.attachment.onViewDetachedFromWindow(original); ui.runAll();
        check(overlay.listener == null,"Detached overlay retained its listener");
        status("disconnected");
        check(receiver.disconnects == 1 && parent.children.size() == 1 && parent.children.get(0) == original,
            "Detach retained overlay or failed to release ownership");
        check(original.getAlpha() == 1 && parent.getAlpha() == 1,"Fallback modified stock map visibility");
        fallsBack(original,context,"Detached overlay after its queued callback");
        original.attachment.onViewAttachedToWindow(original); ui.runAll();
        overlay=(TextureView)parent.children.get(1);
        overlay.surface=new SurfaceTexture(2);
        overlay.listener.onSurfaceTextureAvailable(overlay.surface,800,480);
        fallsBack(original,context,"Replacement overlay before its own visible callback");
        receiver.visibility(receiver.serial,true); ui.runAll();
        int beforeStale=receiver.sends;
        staleListener.onSurfaceTextureSizeChanged(staleTexture,900,500);
        staleListener.onSurfaceTextureDestroyed(staleTexture);
        ui.runAll();
        check(receiver.sends == beforeStale && receiver.disconnects == 1 && overlay.getAlpha() == 1,
            "Retired texture disturbed the active overlay");
        opensMaps(original,context);
        IBinder.DeathRecipient oldDeath=receiver.death;

        // The old receiver death can arrive after recovery has found a new receiver.
        ServiceManager.service=null;
        overlay.listener.onSurfaceTextureDestroyed(overlay.surface);
        overlay.surface=null;
        ui.runAll();
        // Surface recreation/destroy while lookup is pending must not fork a polling loop.
        overlay.surface=new SurfaceTexture(3);
        overlay.listener.onSurfaceTextureAvailable(overlay.surface,800,480);
        overlay.listener.onSurfaceTextureDestroyed(overlay.surface);
        overlay.surface=null;
        ui.runAll();
        int lookups=ServiceManager.lookups;
        ui.runDelayed();
        check(ServiceManager.lookups == lookups+1,"Surface recreation duplicated service polling");

        Receiver replacement=new Receiver();
        ServiceManager.service=replacement;
        overlay.surface=new SurfaceTexture(4);
        ui.runDelayed();
        check(replacement.sends == 1,"Replacement receiver did not get recreated surface");
        replacement.visibility(replacement.serial,true); ui.runAll();
        status("visible");
        oldDeath.binderDied();
        ui.runAll();
        check(replacement.disconnects == 0 && overlay.getAlpha() == 1,"Old receiver death hid the replacement");
        status("visible");

        replacement.callback(HomeSurface.REPLACE,replacement.serial-1,false);
        ui.runAll(); ui.runDelayed();
        check(parent.children.get(1) == overlay && overlay.getAlpha() == 1,"Stale failure replaced live map");
        replacement.callback(HomeSurface.REPLACE,replacement.serial,false);
        ui.runAll();
        check(parent.children.size() == 1 && parent.children.get(0) == original && overlay.listener == null,
            "Allocation failure did not return to stock Home");
        ui.runDelayed();
        TextureView fresh=(TextureView)parent.children.get(1);
        check(fresh != overlay && fresh.getAlpha() == 0,"Recovery reused failed window or showed stale map");
        fresh.surface=new SurfaceTexture(5);
        fresh.listener.onSurfaceTextureAvailable(fresh.surface,800,480);
        check(replacement.sends == 2,"Fresh window never reached receiver");
        replacement.callback(HomeSurface.REPLACE,replacement.serial,false);
        ui.runAll(); ui.runDelayed();
        check(parent.children.get(1) == fresh && replacement.disconnects == 1,"Persistent failure looped");
        fallsBack(original,context,"Persistent allocation failure");
        replacement.visibility(replacement.serial,true); ui.runAll();
        opensMaps(original,context);
        overlay=fresh;
        replacement.alive=false;
        fallsBack(original,context,"Visible overlay whose receiver died before notification");
        replacement.death.binderDied(); ui.runAll();
        check(replacement.disconnects == 2 && overlay.getAlpha() == 0,"Current receiver death did not reveal stock map");
        status("disconnected");
        original.attachment.onViewDetachedFromWindow(original); ui.runAll();
        lookups=ServiceManager.lookups;
        ui.runDelayed();
        check(ServiceManager.lookups == lookups,"Detached Home kept polling");
        for (String event : new String[]{"visible","texture","receiver","detach"}) replacementRearms(event);
        competingSources();
        System.out.println("Home diagnostics/ownership: passed (host boundary doubles)");
    }
}
