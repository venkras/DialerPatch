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

    private static final Object LOCK = new Object();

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

    private static Future<?> currentFuture;
    private static Object currentHandle;
    private static Object playbackPlayer;
    private static String currentName;
    private static File currentTemp;
    private static long currentBaseMs;
    private static long currentStartElapsed;
    private static long currentDurationMs;
    private static long currentPositionMs;
    private static long currentStartWall;
    private static boolean currentActive;
    private static boolean currentPlaying;
    private static boolean currentPaused;

    private static long seq;
    private static long lastStateWrite;
    private static boolean lastReady;
    private static SoundpadCalls.Interval interval;
    private static final PadProtocol.Receiver protocol = new PadProtocol.Receiver();
    private static volatile CommandWatch watcher;

    static void callChanged() {
        CommandWatch w = watcher;
        if (w != null) w.wake.offer(false);
    }

    private static long lastNotReadyLog;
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
                        long start = SystemClock.elapsedRealtime();
                        stopForEmoji();
                        logSlow("emoji", start);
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
        private final ArrayBlockingQueue<Boolean> wake = new ArrayBlockingQueue<>(1);
        private volatile long lastEvent = -1;
        private boolean reported;

        @SuppressWarnings("deprecation") // String constructor supports Android 8 and 9.
        CommandWatch(File directory) {
            super(directory.getAbsolutePath(), MOVED_TO | DELETE_SELF | MOVE_SELF);
        }

        @Override public void onEvent(int event, String path) {
            if ((event & (DELETE_SELF | MOVE_SELF)) != 0) {
                lastEvent = -1;
                wake.offer(true);
            } else if ((event & MOVED_TO) != 0) {
                // Our own state heartbeat proves the watch works, even before the first command.
                if ("state".equals(path) || "cmd".equals(path)) {
                    lastEvent = SystemClock.elapsedRealtime();
                    if ("cmd".equals(path)) wake.offer(true);
                }
            }
        }

        void awaitCommand(boolean active) throws InterruptedException {
            long seen = lastEvent;
            boolean healthy = seen >= 0 && SystemClock.elapsedRealtime() - seen < 8000;
            HookReport.observer(healthy ? (reported ? 2 : 1) : 3);
            if (Boolean.TRUE.equals(wake.poll(!active && healthy ? 1000 : 250, TimeUnit.MILLISECONDS))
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
            watcher = watch;
            consumeCommands(watch);
        } finally {
            watcher = null;
            if (watch != null) {
                try { watch.stopWatching(); } catch (Throwable ignored) {}
            }
        }
    }

    private static void consumeCommands(CommandWatch watch) {
        File cmd = new File(soundsDir, "cmd");
        while (true) {
            try {
                boolean active;
                synchronized (LOCK) {
                    active = currentActive || currentPlaying || currentPaused;
                }
                if (watch == null) Thread.sleep(250);
                else watch.awaitCommand(active);
                synchronized (LOCK) {
                    updateLocked();
                }
                if (cmd.exists()) {
                    File claimed = File.createTempFile(".cmd-", ".read", soundsDir);
                    try {
                        if (cmd.renameTo(claimed)) {
                            long start = SystemClock.elapsedRealtime();
                            handle(claimed);
                            logSlow("command", start);
                        }
                    } finally {
                        claimed.delete();
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable t) {
                log("loop error: " + t.getClass().getSimpleName());
            }
        }
    }

    private static void updateLocked() {
        SoundpadCalls.Interval next = SoundpadCalls.current();
        boolean changed = next != interval;
        if (changed) {
            interval = next;
            protocol.changeCall(next != null);
            if (currentActive || currentName != null) {
                // A shared player may already belong to another call. Stop only our handle.
                playbackPlayer = null;
                stopLocked(true, true);
            }
            synchronized (CAPTURE_LOCK) {
                retainAudio = next != null;
                storeAudio(idlePlayer.get(), idleOwner.get());
            }
            log(next == null ? "call inactive" : "call active");
        }
        if (currentActive && currentPlaying) {
            long pos = positionLocked();
            if (!resolveHandleLocked()) {
                log("audio start failed or timed out");
                stopLocked(true, true);
            } else if (currentDurationMs > 0 && pos >= currentDurationMs && currentHandle != null) {
                currentPositionMs = currentDurationMs;
                currentPlaying = false;
                currentActive = false;
                currentFuture = null;
                currentHandle = null;
                playbackPlayer = null;
                if (currentTemp != null) currentTemp.delete();
                currentTemp = null;
            }
        }
        writeStateLocked(changed);
    }

    private static boolean resolveHandleLocked() {
        Future<?> f = currentFuture;
        if (currentHandle != null) return true;
        if (f == null || f.isCancelled()) return false;
        if (!f.isDone()) return SystemClock.elapsedRealtime() - currentStartElapsed < 10000;
        try {
            currentHandle = f.get();
            return currentHandle != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static long positionLocked() {
        if (!currentActive || !currentPlaying) {
            return currentPositionMs;
        }
        long pos = currentBaseMs + (SystemClock.elapsedRealtime() - currentStartElapsed);
        if (currentDurationMs > 0) {
            pos = Math.min(pos, currentDurationMs);
        }
        return Math.max(currentBaseMs, pos);
    }

    private static void handle(File cmd) throws Exception {
        if (cmd.length() > 2048) return;
        String line;
        try (BufferedReader r = new BufferedReader(new FileReader(cmd))) {
            line = r.readLine();
            if (line == null || r.readLine() != null) return;
        }
        boolean modern = line.startsWith(PadProtocol.PREFIX);
        PadProtocol.Command request = modern ? PadProtocol.Command.parse(line) : null;
        if (modern && request == null) return;
        synchronized (LOCK) {
            if (interval == null || interval != SoundpadCalls.current()) {
                updateLocked();
                return;
            }
            if (request == null) {
                // Older clients have no request ID or monotonic timestamp.
                long age = System.currentTimeMillis() - cmd.lastModified();
                if (age < -2000 || age > 10000 || cmd.lastModified() < interval.since) return;
            } else if (!protocol.begin(request, SystemClock.elapsedRealtimeNanos())) {
                writeStateLocked(true);
                return;
            }
            boolean ok = false;
            String text = request == null ? line.trim() : request.text;
            try {
                if (request != null) writeStateLocked(true);
                if (interval != SoundpadCalls.current()) return;
                ok = executeLocked(text, request == null);
                if (request == null && ok && (text.startsWith(CMD_PLAY) || text.startsWith("pad_"))) {
                    protocol.track = SystemClock.elapsedRealtimeNanos();
                }
            } finally {
                if (request != null) protocol.finish(request, ok);
                if (!currentActive) protocol.track = 0;
                if (interval != SoundpadCalls.current()) updateLocked();
                else writeStateLocked(true);
            }
        }
    }

    private static boolean executeLocked(String command, boolean legacy) {
        if (CMD_STOP.equals(command)) {
            stopLocked(true, true);
            log("stop");
            return true;
        }
        if (CMD_PAUSE.equals(command)) {
            if (!legacy && currentPaused) return true;
            if (!pauseLocked()) return false;
            log("pause at " + currentPositionMs + "ms");
            return true;
        }
        if (CMD_RESUME.equals(command)) {
            if (!legacy && currentPlaying) return true;
            if (!resumeLocked()) return false;
            log("resume at " + currentPositionMs + "ms");
            return true;
        }
        if (command.startsWith(CMD_SEEK)) {
            long ms;
            try { ms = Long.parseLong(command.substring(CMD_SEEK.length()).trim()); }
            catch (NumberFormatException invalid) { return false; }
            if (!seekLocked(ms)) return false;
            log("seek to " + ms + "ms");
            return true;
        }
        if (!legacy && !command.startsWith(CMD_PLAY)) return false;
        String name = command.startsWith(CMD_PLAY) ? command.substring(CMD_PLAY.length()) : command;
        name = name.trim();
        return validName(name) && playLocked(name, 0);
    }

    private static boolean validName(String name) {
        return FileOperations.padName(name);
    }

    private static boolean playLocked(String name, long fromMs) {
        if (interval == null || interval != SoundpadCalls.current()) return false;
        Object ic = resolveIcd();
        if (ic == null) {
            notReady("icd not captured yet");
            return false;
        }
        File original = new File(soundsDir, name);
        if (!original.isFile()) {
            log("missing audio");
            return false;
        }

        long duration = durationMs(original);
        if (duration <= 0) {
            log("duration unavailable");
            return false;
        }
        long start = Math.max(0, fromMs);
        if (duration > 0 && start >= duration) {
            start = Math.max(0, duration - 200);
        }
        File source = original;
        File temp = null;
        if (start > 0) {
            File candidate = new File(tmpDir, "trim_" + (++seq) + ".wav");
            long beforeTrim = SystemClock.elapsedRealtime();
            File trimmed = WavFile.trim(original, start, candidate);
            logSlow("trim", beforeTrim);
            if (trimmed != null) {
                source = trimmed;
                temp = trimmed;
            } else {
                log("cannot trim audio");
                return false;
            }
        }
        try {
            Object selected;
            synchronized (CAPTURE_LOCK) {
                if (ic != icd || interval != SoundpadCalls.current()) {
                    if (temp != null) temp.delete();
                    return false;
                }
                selected = player;
            }
            stopLocked(true, true);
            if (selected != null && selected == player && ic == icd && interval == SoundpadCalls.current()) {
                InterruptHook.cancelCurrent(selected);
                sleep(180);
            }
            if (ic != icd || interval != SoundpadCalls.current()) {
                if (temp != null) temp.delete();
                return false;
            }
            Object result = playMethod.invoke(ic, source.getAbsolutePath());
            if (!(result instanceof Future)) throw new IllegalStateException("No playback future");
            currentFuture = (Future<?>) result;
            playbackPlayer = selected;
            currentHandle = null;
            currentName = name;
            currentTemp = temp;
            currentBaseMs = start;
            currentStartElapsed = SystemClock.elapsedRealtime();
            currentStartWall = System.currentTimeMillis();
            currentDurationMs = duration;
            currentPositionMs = start;
            currentActive = true;
            currentPlaying = true;
            currentPaused = false;
            log("play");
            return true;
        } catch (Throwable t) {
            if (temp != null) {
                temp.delete();
            }
            log("play error: " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean pauseLocked() {
        if (!currentActive || !currentPlaying) {
            return false;
        }
        if (!canTrimLocked()) return false;
        long pos = positionLocked();
        stopLocked(true, false);
        currentPositionMs = pos;
        currentActive = true;
        currentPlaying = false;
        currentPaused = true;
        return true;
    }

    private static boolean resumeLocked() {
        if (!currentActive || !currentPaused || currentName == null) {
            return false;
        }
        return playLocked(currentName, currentPositionMs);
    }

    private static boolean canTrimLocked() {
        return currentName != null && WavFile.read(new File(soundsDir, currentName)) != null;
    }

    private static boolean seekLocked(long ms) {
        if (!currentActive || currentName == null) {
            return false;
        }
        long pos = Math.max(0, ms);
        if (currentDurationMs > 0) {
            pos = Math.min(pos, Math.max(0, currentDurationMs - 100));
        }
        if (!canTrimLocked()) return false;
        if (currentPaused) {
            currentPositionMs = pos;
            return true;
        }
        return playLocked(currentName, pos);
    }

    private static void stopLocked(boolean deleteTemp, boolean clearName) {
        long beforeStop = SystemClock.elapsedRealtime();
        Object selected = playbackPlayer;
        playbackPlayer = null;
        Future<?> future = currentFuture;
        Object handle = currentHandle;
        File temp = currentTemp;
        currentFuture = null;
        currentHandle = null;
        currentTemp = null;

        if (future != null && !future.isDone()) {
            // Give playback a moment to publish its handle, otherwise the
            // future is cancelled before we can stop the audio it started.
            waitDone(future, 350);
        }
        if (handle == null && future != null && future.isDone() && !future.isCancelled()) {
            try {
                handle = future.get();
            } catch (Throwable ignored) {
            }
        }
        boolean stopped = handle != null && PlaybackUtils.stopHandle(handle);
        if (!stopped && future != null && !future.isDone()) {
            future.cancel(true);
            waitDone(future, 300);
        }
        if (stopped) {
            sleep(120);
        } else if (selected != null && selected == player && currentActive) {
            InterruptHook.cancelCurrent(selected);
            sleep(120);
        }
        if (deleteTemp && temp != null) {
            temp.delete();
        }
        currentActive = false;
        currentPlaying = false;
        currentPaused = false;
        if (clearName) {
            currentName = null;
            currentPositionMs = 0;
            currentDurationMs = 0;
            currentStartWall = 0;
        }
        logSlow("stop", beforeStop);
    }

    private static void stopForEmoji() {
        synchronized (LOCK) {
            if (!currentActive) {
                return;
            }
            stopLocked(true, true);
            writeStateLocked(true);
        }
        log("stopped for emoji");
    }

    private static Object resolveIcd() {
        synchronized (CAPTURE_LOCK) {
            if (icd == null && player != null && icdClass != null) {
                storeAudio(player, PlaybackUtils.findNestedField(player, icdClass));
            }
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

    private static void waitDone(Future<?> f, long timeoutMs) {
        long end = SystemClock.elapsedRealtime() + timeoutMs;
        while (!f.isDone() && SystemClock.elapsedRealtime() < end) {
            sleep(20);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void notReady(String why) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastNotReadyLog > 5000) {
            lastNotReadyLog = now;
            log("not ready: " + why);
        }
    }

    private static void writeStateLocked(boolean force) {
        if (stateFile == null) {
            return;
        }
        long now = System.currentTimeMillis();
        long tick = SystemClock.elapsedRealtime();
        long minGap = (currentActive || currentPlaying || currentPaused) ? 400 : lastReady ? 1000 : 5000;
        boolean connected = interval != null && interval == SoundpadCalls.current();
        if (!force && lastStateWrite != 0 && tick - lastStateWrite < minGap
                && lastReady == (connected && icd != null)) {
            return;
        }
        long pos = positionLocked();
        StringBuilder sb = new StringBuilder(192);
        boolean ready = connected && resolveIcd() != null;
        if (!currentActive) protocol.track = 0;
        sb.append(protocol.state(tick));
        sb.append("ready=").append(ready ? 1 : 0).append('\n');
        sb.append("active=").append(currentActive ? 1 : 0).append('\n');
        sb.append("playing=").append(currentPlaying ? 1 : 0).append('\n');
        sb.append("paused=").append(currentPaused ? 1 : 0).append('\n');
        sb.append("name=").append(currentName == null ? "" : currentName).append('\n');
        sb.append("pos=").append(pos).append('\n');
        sb.append("dur=").append(currentDurationMs).append('\n');
        sb.append("start=").append(currentStartWall).append('\n');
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
