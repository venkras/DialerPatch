package com.venkras.dialerpatch;

import java.io.File;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Only the soundpad loop changes playback state. Preparation owns its own temporary file. */
final class PadPlayback {
    enum Phase { DISCONNECTED, READY, PREPARING, STARTING, PLAYING, PAUSED, STOPPING, ERROR }

    interface Backend {
        long duration(File source);
        void wake();
        boolean current();
        boolean interruptEmoji();
        Future<?> start(File source) throws Exception;
        boolean stopHandle(Object handle);
    }

    private final Backend backend;
    private final Executor io;
    private final File library, tempDir;
    private Phase phase = Phase.DISCONNECTED;
    private Job pending;
    private Output output, retiring;
    private long offset, started, deadline, startAfter;
    private boolean checkedEmoji;
    String name;
    long duration, startWall;

    PadPlayback(Backend backend, Executor io, File library, File tempDir) {
        this.backend = backend;
        this.io = io;
        this.library = library;
        this.tempDir = tempDir;
    }

    Phase phase() { return phase; }
    boolean starting() { return phase == Phase.PREPARING || phase == Phase.STARTING; }
    boolean stopping() { return retiring != null; }
    boolean playing() { return phase == Phase.PLAYING || starting(); }
    boolean paused() { return phase == Phase.PAUSED; }
    boolean active() { return playing() || paused(); }

    long position(long now) {
        long pos = offset;
        if (phase == Phase.PLAYING || phase == Phase.STARTING) pos += Math.max(0, now - started);
        return duration > 0 ? Math.min(duration, pos) : pos;
    }

    // The timer only schedules another pass. A command or call change wakes it immediately.
    long delay(long now) {
        if (retiring != null || phase == Phase.STARTING) return 20;
        if (phase == Phase.PREPARING && startAfter > now) return Math.min(250, startAfter - now);
        return active() ? 250 : 1000;
    }

    void reset(boolean connected, long now) {
        stop(now);
        phase = connected ? Phase.READY : Phase.DISCONNECTED;
    }

    boolean play(String next, long now) {
        if (phase == Phase.DISCONNECTED || !backend.current()
                || !FileOperations.padName(next) || !new File(library, next).isFile()) return false;
        prepare(next, 0, 0, now);
        return true;
    }

    boolean pause(long now) {
        if (!playing() || !seekable()) return false;
        offset = position(now);
        detach(now);
        phase = Phase.PAUSED;
        return true;
    }

    boolean resume(long now) {
        if (!paused()) return false;
        prepare(name, offset, duration, now);
        return true;
    }

    boolean seek(long ms, long now) {
        if (!active() || !seekable()) return false;
        long pos = Math.max(0, ms);
        if (duration > 0) pos = Math.min(pos, Math.max(0, duration - 100));
        if (paused()) offset = pos;
        else prepare(name, pos, duration, now);
        return true;
    }

    private boolean seekable() {
        return name != null && WavFile.read(new File(library, name)) != null;
    }

    private void prepare(String next, long pos, long length, long now) {
        detach(now);
        name = next;
        offset = pos;
        duration = length;
        startWall = 0;
        checkedEmoji = false;
        deadline = now + 5000;
        phase = Phase.PREPARING;
        pending = new Job(new File(library, name), pos, length);
        io.execute(pending.task);
    }

    void stop(long now) {
        detach(now);
        name = null;
        offset = duration = startWall = 0;
        phase = retiring == null ? Phase.READY : Phase.STOPPING;
    }

    void fail(long now) {
        stop(now);
        phase = Phase.ERROR;
    }

    private void detach(long now) {
        if (pending != null) {
            pending.discard();
            pending = null;
        }
        // A new output cannot start until its predecessor has been retired.
        if (output != null) {
            retiring = output;
            retiring.cancelAt = now + 350;
            output = null;
        }
    }

    private void retire(long now) {
        Output old = retiring;
        if (old == null) return;
        if (old.handle == null && !old.future.isDone()) {
            if (now < old.cancelAt) return;
            if (!old.cancelAttempted) {
                old.cancelAttempted = true;
                old.future.cancel(true);
            }
            // A non-cancellable Future can still deliver a handle. Keep checking
            // it without blocking the command loop.
            if (!old.future.isDone() && now < old.cancelAt + 10000) return;
        }
        try {
            if (old.handle == null && !old.future.isDone())
                throw new IllegalStateException("Audio cancellation timeout");
            if (old.handle == null && !old.future.isCancelled())
                old.handle = old.future.get(0, TimeUnit.MILLISECONDS);
            if (old.handle != null) {
                if (backend.stopHandle(old.handle)) startAfter = now + 120;
                else if (phase == Phase.STOPPING || phase == Phase.PAUSED || phase == Phase.PREPARING)
                    throw new IllegalStateException("Unable to stop playback");
            }
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException ignored) {
            // No handle was created.
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        } finally {
            old.release();
            retiring = null;
        }
    }

    void advance(long now, long wall) {
        try {
            retire(now);
            if (phase == Phase.STOPPING && retiring == null) phase = Phase.READY;
            if (starting() && now >= deadline) { fail(now); return; }
            if (phase == Phase.PREPARING) {
                Job job = pending;
                if (retiring != null || !job.finished || now < startAfter) return;
                if (job.source == null || !backend.current()) { fail(now); return; }
                if (!checkedEmoji) {
                    checkedEmoji = true;
                    if (backend.interruptEmoji()) {
                        startAfter = now + 180;
                        return;
                    }
                }
                if (!backend.current()) { fail(now); return; }
                Future<?> future = backend.start(job.source);
                if (future == null) { fail(now); return; }
                output = new Output(future, job.temp);
                pending = null;
                duration = job.length;
                offset = job.pos;
                startWall = wall;
                started = now;
                phase = Phase.STARTING;
            }
            if (phase == Phase.STARTING && output.future.isDone()) {
                output.handle = output.future.get(0, TimeUnit.MILLISECONDS);
                if (output.handle == null || !backend.current()) { fail(now); return; }
                phase = Phase.PLAYING;
            }
            if (phase == Phase.PLAYING && position(now) >= duration) {
                output.release();
                output = null;
                offset = duration;
                phase = Phase.READY;
            }
        } catch (Exception error) {
            fail(now);
        }
    }

    private static final class Output {
        final Future<?> future;
        final File temp;
        Object handle;
        long cancelAt;
        boolean cancelAttempted;
        Output(Future<?> future, File temp) { this.future = future; this.temp = temp; }
        void release() { if (temp != null) temp.delete(); }
    }

    private final class Job {
        final FutureTask<Void> task;
        final File original;
        long pos, length;
        volatile boolean finished;
        private boolean discarded;
        File source, temp;

        Job(File original, long pos, long length) {
            this.original = original;
            this.pos = pos;
            this.length = length;
            task = new FutureTask<>(this::run, null);
        }

        void run() {
            File candidate = null;
            try {
                if (length <= 0) length = backend.duration(original);
                if (length <= 0 || Thread.currentThread().isInterrupted()) return;
                if (pos >= length) pos = Math.max(0, length - 200);
                if (pos > 0) {
                    candidate = File.createTempFile("trim_", ".wav", tempDir);
                    source = WavFile.trim(original, pos, candidate);
                } else source = original;
            } catch (Exception failed) {
                source = null;
            } finally {
                synchronized (this) {
                    if (discarded || source == null) {
                        if (candidate != null) candidate.delete();
                    } else temp = candidate;
                    finished = true;
                }
                backend.wake();
            }
        }

        synchronized void discard() {
            discarded = true;
            task.cancel(true);
            if (finished && temp != null) temp.delete();
        }
    }
}
