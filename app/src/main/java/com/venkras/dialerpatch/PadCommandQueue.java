package com.venkras.dialerpatch;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** Only unpublished commands can be replaced. The worker never holds the lock during I/O. */
final class PadCommandQueue {
    private static final long TOGGLE_DELAY = TimeUnit.MILLISECONDS.toNanos(100);
    private final Executor worker;
    private final ArrayDeque<Entry> pending = new ArrayDeque<>();
    private boolean running;

    private static final class Entry {
        final String text;
        final String track;
        final Runnable write;
        final long created = System.nanoTime();

        Entry(String text, String track, Runnable write) {
            this.text = text;
            this.track = track;
            this.write = write;
        }

        boolean toggle() {
            return "__pause__".equals(text) || "__resume__".equals(text);
        }
    }

    PadCommandQueue(Executor worker) {
        this.worker = worker;
    }

    synchronized void submit(String text, String track, Runnable write) {
        Entry next = new Entry(text, track, write);
        if ("__stop__".equals(text)) {
            pending.clear();
        } else if (text.startsWith("__play__:")) {
            // Keep an explicit Stop ahead of a new Play, even if the new track fails.
            pending.removeIf(entry -> !"__stop__".equals(entry.text));
        } else {
            Entry tail = pending.peekLast();
            if (tail != null && tail.track.equals(track)
                    && ((tail.toggle() && next.toggle())
                    || (text.startsWith("__seek__:") && tail.text.startsWith("__seek__:")))) {
                pending.removeLast();
            }
        }
        pending.addLast(next);
        if (!running) {
            running = true;
            worker.execute(this::drain);
        }
        notifyAll();
    }

    private void drain() {
        try {
            while (true) {
                Entry next;
                synchronized (this) {
                    next = pending.peekFirst();
                    if (next == null) return;
                    // A Seek or track change ends the burst. Never delay Stop.
                    if (next.toggle() && pending.size() == 1) {
                        long left = TOGGLE_DELAY - (System.nanoTime() - next.created);
                        if (left > 0) {
                            TimeUnit.NANOSECONDS.timedWait(this, left);
                            continue;
                        }
                    }
                    pending.removeFirst();
                }
                next.write.run();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                running = !pending.isEmpty();
                if (running) worker.execute(this::drain);
            }
        }
    }
}
