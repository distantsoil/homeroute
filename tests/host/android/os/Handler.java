// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
package android.os;
/** Test-only manually driven queue; timeout is a deadlock guard, not scheduling. */
public final class Handler {
    private final Looper looper;
    static long now;
    private static final class Delayed implements Runnable {
        final Runnable work;
        final long when;
        Delayed(Runnable work, long when) { this.work=work; this.when=when; }
        public void run() { work.run(); }
    }
    public Handler(Looper looper) { this.looper = looper; }
    public boolean rejecting;
    public boolean post(Runnable work) {
        if (rejecting) return false;
        synchronized (looper.queue) {
            looper.queue.addLast(work); looper.queue.notifyAll(); return true;
        }
    }
    public boolean postDelayed(Runnable work, long delay) {
        synchronized (looper.queue) { looper.delayed.addLast(new Delayed(work,now+delay)); }
        return true;
    }
    public void removeCallbacks(Runnable work) {
        synchronized (looper.queue) {
            looper.queue.removeIf(item -> item == work);
            looper.delayed.removeIf(item -> ((Delayed)item).work == work);
        }
    }
    public boolean hasDelayed() {
        synchronized (looper.queue) { return !looper.delayed.isEmpty(); }
    }
    public void advance(long millis) {
        now+=millis;
        synchronized (looper.queue) {
            looper.delayed.removeIf(item -> {
                Delayed delayed=(Delayed)item;
                if (delayed.when>now) return false;
                looper.queue.addLast(delayed.work);
                return true;
            });
        }
        runAll();
    }
    public void runDelayed() {
        long last=now;
        synchronized (looper.queue) {
            for (Runnable item : looper.delayed) last=Math.max(last,((Delayed)item).when);
        }
        advance(last-now);
    }
    public Runnable take() throws InterruptedException {
        synchronized (looper.queue) {
            long deadline = System.nanoTime() + 5000000000L;
            while (looper.queue.isEmpty()) {
                long left = deadline - System.nanoTime();
                if (left <= 0) throw new AssertionError("No queued work within five seconds");
                looper.queue.wait(Math.max(1, left / 1000000));
            }
            return looper.queue.removeFirst();
        }
    }
    public void runAll() {
        for (int count = 0; count < 100; count++) {
            Runnable work;
            synchronized (looper.queue) { work = looper.queue.pollFirst(); }
            if (work == null) return;
            work.run();
        }
        throw new AssertionError("Unexpected unbounded queue");
    }
}
