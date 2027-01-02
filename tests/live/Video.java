// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package ev.homeroutes;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

/** No codec in the discovery test. DecoderStartupTest covers real receiver draw/retire logic. */
final class Video {
    static Surface target;
    final Handler queue = new Handler(Looper.getMainLooper());
    boolean checkRenderer(Runnable callback) { return queue.post(callback); }
    boolean attachLiveTarget(Surface next, int w, int h, long session) {
        assert target == null;
        target = next;
        return queue.post(() -> Bridge.livePresented(next,session));
    }
    void retireLiveTarget(Surface previous, Runnable retired) {
        queue.post(() -> { previous.release(); target = null; retired.run(); });
    }
}
