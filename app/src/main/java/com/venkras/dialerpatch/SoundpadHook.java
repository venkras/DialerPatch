package com.venkras.dialerpatch;

import android.media.MediaMetadataRetriever;
import android.os.FileObserver;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.callbacks.XCallback;

public class SoundpadHook {

    private static final String CMD_STOP = "__stop__";
    private static final String CMD_PAUSE = "__pause__";
    private static final String CMD_RESUME = "__resume__";
    private static final String CMD_SEEK = "__seek__:";
    private static final String CMD_PLAY = "__play__:";


    private static final Object CAPTURE_LOCK = new Object();
    private static volatile Object player;
    private static volatile Object icd;
    // The dialer may reuse these objects across calls. Keep them alive only while active.
    private static WeakReference<Object> idlePlayer = new WeakReference<>(null);
    private static WeakReference<Object> idleOwner = new WeakReference<>(null);
    private static boolean retainAudio;
    private static Method playMethod;
    private static Class<?> icdClass;
    private static File soundsDir;
    private static File stateFile;
    private static File tmpDir;

    private static PadPlayback audio;
    private static PadProtocol.Command waiting;
    private static volatile long lastEmoji;
    private static long seenEmoji;
    private static final ArrayBlockingQueue<Boolean> signals = new ArrayBlockingQueue<>(1);
    private static long lastStateWrite;
    private static boolean lastReady;
    private static SoundpadCalls.Interval interval;
    private static final PadProtocol.Receiver protocol = new PadProtocol.Receiver();
    static void callChanged() { signals.offer(false); }

    private static boolean loggedIcd;
    private static Class<?> playerType;
    private static final java.util.Set<String> SLOW = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static boolean loggedStateError;

    private static void log(String s) {
        XposedBridge.log("[Soundpad] " + s);
    }

    static void install(final XC_LoadPackage.LoadPackageParam lpparam, HookIndex index) {
        if (lpparam.appInfo == null || lpparam.appInfo.sourceDir == null || lpparam.appInfo.dataDir == null
                || index == null) {
            return;
        }
        if (lpparam.processName != null && !lpparam.processName.equals(lpparam.packageName)) {
            log("secondary process=" + lpparam.processName);
        }
        soundsDir = new File(lpparam.appInfo.dataDir, "files/custom_sounds");
        stateFile = new File(soundsDir, "state");
        tmpDir = new File(soundsDir, "tmp");
        tmpDir.mkdirs();
        cleanTmp();
        Method sonicPlay = null;
        try {
            List<Method> play = index.methods(HookIndex.Target.PLAY);
            List<Method> anchor = index.methods(HookIndex.Target.PLAYER);
            List<Method> sonic = index.methods(HookIndex.Target.SONIC);
            playMethod = PlaybackUtils.unique(play, m ->
                !java.lang.reflect.Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == String.class && Future.class.isAssignableFrom(m.getReturnType()));
            Method state = PlaybackUtils.unique(anchor, PlaybackUtils::playerAnchor);
            if (playMethod == null || state == null) {
                log("missing/ambiguous: play=" + play.size() + " player=" + anchor.size());
                return;
            }
            playMethod.setAccessible(true);
            icdClass = playMethod.getDeclaringClass();
            Class<?> playerClass = state.getDeclaringClass();
            playerType = playerClass;
            sonicPlay = PlaybackUtils.unique(sonic, PlaybackUtils::callable);

            hookPlayerClass(playerClass);
            hookIcdClass();
            hookPlayMethod();
            if (sonicPlay != null) {
                hookSonicPlay(sonicPlay);
            }
            log("ready: play=" + icdClass.getName() + "." + playMethod.getName()
                + " player=" + playerClass.getName()
                + " sonic=" + (sonicPlay == null ? "none" : sonicPlay.getDeclaringClass().getName()));
        } catch (Throwable t) {
            log("install error: " + t);
            return;
        }
        audio = new PadPlayback(new DialerAudio(), java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread worker = new Thread(r, "DialerPatch-prepare");
            worker.setDaemon(true);
            return worker;
        }), soundsDir, tmpDir);
        SoundpadCalls.install(lpparam.classLoader);
        Thread th = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "DialerPatch-soundpad");
        th.setDaemon(true);
        th.start();
        HookReport.installed(HookReport.Target.SoundpadHook);
    }

    private static void hookPlayerClass(Class<?> playerClass) {
        XC_MethodHook capture = new XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable()) capturePlayer(p.thisObject);
            }
        };
        for (Constructor<?> k : playerClass.getDeclaredConstructors()) {
            XposedBridge.hookMethod(k, capture);
        }
        for (Method m : playerClass.getDeclaredMethods()) {
            if (m.getParameterTypes().length == 0 && m.getReturnType() == boolean.class) {
                XposedBridge.hookMethod(m, capture);
            }
        }
    }

    // Called under CAPTURE_LOCK. Telecom, not reference liveness, controls readiness.
    private static void storeAudio(Object selected, Object owner) {
        if (idlePlayer.get() != selected) idlePlayer = new WeakReference<>(selected);
        if (idleOwner.get() != owner) idleOwner = new WeakReference<>(owner);
        player = retainAudio ? selected : null;
        icd = retainAudio ? owner : null;
    }

    private static void capturePlayer(Object obj) {
        if (obj == null || obj == player) return;
        long start = SystemClock.elapsedRealtime();
        Object linked = PlaybackUtils.findNestedField(obj, icdClass);
        synchronized (CAPTURE_LOCK) {
            Object previous = idlePlayer.get();
            if (previous != null && previous != obj) log("player changed");
            else if (linked == null) linked = idleOwner.get();
            storeAudio(obj, linked);
        }
        logSlow("capture", start);
    }

    private static void hookIcdClass() {
        XC_MethodHook watch = new XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable()) setIcd(p.thisObject);
            }
        };
        for (Constructor<?> k : icdClass.getDeclaredConstructors()) {
            XposedBridge.hookMethod(k, watch);
        }
    }

    private static void hookPlayMethod() {
        XposedBridge.hookMethod(playMethod, new XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable()) setIcd(p.thisObject);
            }
        });
    }

    private static void setIcd(Object obj) {
        if (obj == null) {
            return;
        }
        synchronized (CAPTURE_LOCK) {
            Object previous = idleOwner.get();
            boolean changed = previous != null && previous != obj;
            if (changed) log("audio owner changed");
            storeAudio(changed ? null : idlePlayer.get(), obj);
            if (!loggedIcd) {
                loggedIcd = true;
                log("audio owner captured");
            }
        }
    }

    private static void hookSonicPlay(Method sonicPlay) {
        XposedBridge.hookMethod(sonicPlay, new XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (PlaybackUtils.sonicBranch(p.thisObject)
                            && PlaybackUtils.findDirectField(p.thisObject, playerType) != null) {
                        lastEmoji = SystemClock.elapsedRealtimeNanos();
                        signals.offer(false);
                    }
                } catch (Throwable t) {
                    log("emoji stop: " + t.getClass().getSimpleName());
                }
            }
        });
    }

    private static void logSlow(String action, long start) {
        long elapsed = SystemClock.elapsedRealtime() - start;
        if (elapsed > 300 && SLOW.add(action)) {
            log("slow " + action + " ms=" + elapsed);
        }
    }

    private static void cleanTmp() {
        File[] old = tmpDir.listFiles();
        if (old == null) {
            return;
        }
        for (File f : old) {
            f.delete();
        }
    }

    // Both cmd and state are published by rename. Watch their parent across replacements.
    private static final class CommandWatch extends FileObserver {
        private volatile long lastEvent = -1;
        private boolean reported;

        @SuppressWarnings("deprecation") // String constructor supports Android 8 and 9.
        CommandWatch(File directory) {
            super(directory.getAbsolutePath(), MOVED_TO | DELETE_SELF | MOVE_SELF);
        }

        @Override public void onEvent(int event, String path) {
            if ((event & (DELETE_SELF | MOVE_SELF)) != 0) {
                lastEvent = -1;
                signals.offer(true);
            } else if ((event & MOVED_TO) != 0) {
                // Our own state heartbeat proves the watch works, even before the first command.
                if ("state".equals(path) || "cmd".equals(path)) {
                    lastEvent = SystemClock.elapsedRealtime();
                    if ("cmd".equals(path)) signals.offer(true);
                }
            }
        }

        void awaitCommand(long delay) throws InterruptedException {
            long seen = lastEvent;
            boolean healthy = seen >= 0 && SystemClock.elapsedRealtime() - seen < 8000;
            HookReport.observer(healthy ? (reported ? 2 : 1) : 3);
            if (Boolean.TRUE.equals(signals.poll(healthy ? delay : Math.min(delay, 250), TimeUnit.MILLISECONDS))
                    && !reported && lastEvent >= 0) {
                reported = true;
                HookReport.observer(2);
                log("command watch active");
            }
        }
    }

    private static void loop() {
        CommandWatch watch = null;
        try {
            watch = new CommandWatch(soundsDir);
            watch.startWatching();
        } catch (Throwable t) {
            watch = null;
            HookReport.observer(3);
            log("command watch unavailable, polling: " + t.getClass().getSimpleName());
        }
        try {
            consumeCommands(watch);
        } finally {
            if (watch != null) {
                try { watch.stopWatching(); } catch (Throwable ignored) {}
            }
        }
    }

    // All playback, acknowledgements and state publication belong to this loop.
    private static void consumeCommands(CommandWatch watch) {
        File cmd = new File(soundsDir, "cmd");
        while (true) {
            try {
                boolean changed = updateSession();
                PadPlayback.Phase before = audio.phase();
                if (cmd.exists()) {
                    File claimed = File.createTempFile(".cmd-", ".read", soundsDir);
                    try {
                        if (cmd.renameTo(claimed)) {
                            handle(claimed);
                            changed = true;
                        }
                    } finally {
                        claimed.delete();
                    }
                }
                changed |= updateSession();
                audio.advance(SystemClock.elapsedRealtime(), System.currentTimeMillis());
                changed |= updateSession();
                if (before != audio.phase() && audio.phase() == PadPlayback.Phase.ERROR)
                    log("audio start failed or timed out");
                if (waiting != null && !audio.starting() && !audio.stopping()) {
                    protocol.finish(waiting, audio.phase() != PadPlayback.Phase.ERROR);
                    waiting = null;
                    changed = true;
                }
                writeState(changed || before != audio.phase());
                long delay = audio.delay(SystemClock.elapsedRealtime());
                if (watch != null) watch.awaitCommand(delay);
                else signals.poll(Math.min(delay, 250), TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable failure) {
                log("loop error: " + failure.getClass().getSimpleName());
                try {
                    audio.fail(SystemClock.elapsedRealtime());
                    signals.poll(100, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    private static boolean updateSession() {
        SoundpadCalls.Interval next = SoundpadCalls.current();
        boolean changed = next != interval;
        if (changed) {
            interval = next;
            waiting = null;
            protocol.changeCall(next != null);
            audio.reset(next != null, SystemClock.elapsedRealtime());
            synchronized (CAPTURE_LOCK) {
                retainAudio = next != null;
                storeAudio(idlePlayer.get(), idleOwner.get());
            }
            log(next == null ? "call inactive" : "call active");
        }
        long emoji = lastEmoji;
        if (emoji != seenEmoji) {
            seenEmoji = emoji;
            if (audio.active()) {
                audio.stop(SystemClock.elapsedRealtime());
                if (waiting != null) protocol.finish(waiting, false);
                waiting = null;
                changed = true;
                log("stopped for emoji");
            }
        }
        return changed;
    }

    private static void handle(File cmd) throws Exception {
        if (cmd.length() > 2048) return;
        String line;
        try (BufferedReader r = new BufferedReader(new FileReader(cmd))) {
            line = r.readLine();
            if (line == null || r.readLine() != null) return;
        }
        if (interval == null || interval != SoundpadCalls.current()) return;
        boolean modern = line.startsWith(PadProtocol.PREFIX);
        PadProtocol.Command request = modern ? PadProtocol.Command.parse(line) : null;
        if (modern) {
            if (request == null || !protocol.begin(request, SystemClock.elapsedRealtimeNanos())) return;
        } else {
            long age = System.currentTimeMillis() - cmd.lastModified();
            if (age < -2000 || age > 10000 || cmd.lastModified() < interval.since) return;
        }
        waiting = null;
        String text = modern ? request.text : line.trim();
        long now = SystemClock.elapsedRealtime();
        boolean ok = false;
        try {
            if (modern && request.id <= lastEmoji && !CMD_STOP.equals(text)) return;
            if (CMD_STOP.equals(text)) {
                audio.stop(now);
                log("stop");
                ok = true;
            } else if (CMD_PAUSE.equals(text)) {
                ok = (modern && audio.paused()) || audio.pause(now);
                if (ok) log("pause at " + audio.position(now) + "ms");
            } else if (CMD_RESUME.equals(text)) {
                ok = (modern && audio.playing()) || audio.resume(now);
                if (ok) log("resume at " + audio.position(now) + "ms");
            } else if (text.startsWith(CMD_SEEK)) {
                long ms;
                try { ms = Long.parseLong(text.substring(CMD_SEEK.length()).trim()); }
                catch (NumberFormatException invalid) { return; }
                ok = audio.seek(ms, now);
                if (ok) log("seek to " + ms + "ms");
            } else if (!modern || text.startsWith(CMD_PLAY)) {
                String name = text.startsWith(CMD_PLAY) ? text.substring(CMD_PLAY.length()).trim() : text;
                ok = audio.play(name, now);
                if (ok) protocol.track = modern ? request.id : SystemClock.elapsedRealtimeNanos();
            }
        } finally {
            if (modern) {
                if (ok && (audio.starting() || audio.stopping())) waiting = request;
                else protocol.finish(request, ok);
            }
        }
    }

    private static final class DialerAudio implements PadPlayback.Backend {
        @Override public long duration(File source) { return durationMs(source); }
        @Override public void wake() { signals.offer(false); }

        @Override public boolean current() {
            return interval != null && interval == SoundpadCalls.current() && lastEmoji == seenEmoji;
        }

        @Override public boolean interruptEmoji() {
            Object selected = player;
            return selected != null && current() && selected == player && InterruptHook.cancelCurrent(selected);
        }

        @Override public Future<?> start(File source) throws Exception {
            Object owner = resolveIcd();
            if (owner == null || owner != icd || !current()) return null;
            Object result = playMethod.invoke(owner, source.getAbsolutePath());
            if (!(result instanceof Future)) return null;
            log("play");
            return (Future<?>) result;
        }

        @Override public boolean stopHandle(Object handle) {
            boolean ok = PlaybackUtils.stopHandle(handle);
            if (!ok) log("cannot stop playback handle");
            return ok;
        }
    }

    private static Object resolveIcd() {
        Object owner = icd;
        Object selected = player;
        if (owner != null || selected == null || icdClass == null) return owner;
        Object linked = PlaybackUtils.findNestedField(selected, icdClass);
        synchronized (CAPTURE_LOCK) {
            if (icd == null && selected == player && retainAudio) storeAudio(selected, linked);
            return icd;
        }
    }

    private static long durationMs(File file) {
        long wav = WavFile.durationMs(file);
        if (wav > 0) {
            return wav;
        }
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(file.getAbsolutePath());
            String value = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (value != null) {
                return Long.parseLong(value);
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                mmr.release();
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    private static void writeState(boolean force) {
        if (stateFile == null) {
            return;
        }
        long now = System.currentTimeMillis();
        long tick = SystemClock.elapsedRealtime();
        long minGap = audio.active() ? 400 : lastReady ? 1000 : 5000;
        boolean connected = interval != null && interval == SoundpadCalls.current();
        if (!force && lastStateWrite != 0 && tick - lastStateWrite < minGap
                && lastReady == (connected && icd != null)) {
            return;
        }
        long pos = audio.position(tick);
        StringBuilder sb = new StringBuilder(192);
        boolean ready = connected && resolveIcd() != null;
        if (!audio.active()) protocol.track = 0;
        sb.append(protocol.state(tick));
        sb.append("ready=").append(ready ? 1 : 0).append('\n');
        sb.append("active=").append(audio.active() ? 1 : 0).append('\n');
        sb.append("playing=").append(audio.playing() ? 1 : 0).append('\n');
        sb.append("paused=").append(audio.paused() ? 1 : 0).append('\n');
        sb.append("name=").append(audio.name == null ? "" : audio.name).append('\n');
        sb.append("pos=").append(pos).append('\n');
        sb.append("dur=").append(audio.duration).append('\n');
        sb.append("start=").append(audio.startWall).append('\n');
        sb.append("updated=").append(now).append('\n');
        File temp = null;
        try {
            temp = File.createTempFile(".state-", ".tmp", soundsDir);
            try (FileOutputStream fos = new FileOutputStream(temp)) {
                fos.write(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            if (!temp.renameTo(stateFile)) throw new java.io.IOException();
            lastReady = ready;
            lastStateWrite = tick;
        } catch (Throwable t) {
            if (temp != null) temp.delete();
            if (!loggedStateError) {
                loggedStateError = true;
                log("state publish failed: " + t.getClass().getSimpleName());
            }
        }
    }
}
