package com.venkras.dialerpatch;

import android.media.MediaMetadataRetriever;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.Future;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.callbacks.XCallback;

public class SoundpadHook {

    private static final String PLAY_ANCHOR = "playAllowingMutedCall(%s)";
    private static final String PLAYER_ANCHOR = "state change to blocking";
    private static final String SONIC_PLAY_ANCHOR = "playAudioForLocalOrRemoteInternal";

    private static final String CMD_STOP = "__stop__";
    private static final String CMD_PAUSE = "__pause__";
    private static final String CMD_RESUME = "__resume__";
    private static final String CMD_SEEK = "__seek__:";
    private static final String CMD_PLAY = "__play__:";

    private static final Object LOCK = new Object();

    private static final Object CAPTURE_LOCK = new Object();
    private static volatile Object player;
    private static volatile Object icd;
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
    private static long lastNotReadyLog;
    private static boolean loggedIcd;
    private static Class<?> playerType;
    private static final java.util.Set<String> SLOW = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static boolean loggedStateError;

    private static void log(String s) {
        XposedBridge.log("[Soundpad] " + s);
    }

    static void install(final XC_LoadPackage.LoadPackageParam lpparam, DexKitBridge bridge) {
        if (lpparam.appInfo == null || lpparam.appInfo.sourceDir == null || lpparam.appInfo.dataDir == null
                || bridge == null) {
            return;
        }
        soundsDir = new File(lpparam.appInfo.dataDir, "files/custom_sounds");
        stateFile = new File(soundsDir, "state");
        tmpDir = new File(soundsDir, "tmp");
        tmpDir.mkdirs();
        cleanTmp();
        ClassLoader cl = lpparam.classLoader;
        Method sonicPlay = null;
        try {
            List<MethodData> play = bridge.findMethod(FindMethod.create()
                .matcher(MethodMatcher.create().usingStrings(PLAY_ANCHOR)));
            List<MethodData> anchor = bridge.findMethod(FindMethod.create()
                .matcher(MethodMatcher.create().usingStrings(PLAYER_ANCHOR)));
            List<MethodData> sonic = bridge.findMethod(FindMethod.create()
                .matcher(MethodMatcher.create().usingStrings(SONIC_PLAY_ANCHOR)));
            playMethod = PlaybackUtils.unique(play, cl, m ->
                !java.lang.reflect.Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == String.class && Future.class.isAssignableFrom(m.getReturnType()));
            Method state = PlaybackUtils.unique(anchor, cl, PlaybackUtils::playerAnchor);
            if (playMethod == null || state == null) {
                log("missing/ambiguous: play=" + play.size() + " player=" + anchor.size());
                return;
            }
            playMethod.setAccessible(true);
            icdClass = playMethod.getDeclaringClass();
            Class<?> playerClass = state.getDeclaringClass();
            playerType = playerClass;
            sonicPlay = PlaybackUtils.unique(sonic, cl, PlaybackUtils::callable);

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
        Thread th = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "DialerPatch-soundpad");
        th.setDaemon(true);
        th.start();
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

    private static void capturePlayer(Object obj) {
        if (obj == null || obj == player) return;
        long start = SystemClock.elapsedRealtime();
        Object linked = PlaybackUtils.findNestedField(obj, icdClass);
        synchronized (CAPTURE_LOCK) {
            if (player != null && obj != player) {
                log("player changed");
                icd = null;
            }
            player = obj;
            if (linked != null) icd = linked;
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
            if (icd != null && icd != obj) {
                log("audio owner changed");
                player = null;
            }
            icd = obj;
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

    private static void loop() {
        File cmd = new File(soundsDir, "cmd");
        while (true) {
            try {
                Thread.sleep(250);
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
        writeStateLocked(false);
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
        String line = null;
        try (BufferedReader r = new BufferedReader(new FileReader(cmd))) {
            line = r.readLine();
        } catch (Throwable ignored) {
        }
        long age = System.currentTimeMillis() - cmd.lastModified();
        if (age < -2000 || age > 10000 || line == null) return;
        String command = line.trim();
        if (command.isEmpty()) {
            return;
        }
        if (CMD_STOP.equals(command)) {
            synchronized (LOCK) {
                stopLocked(true, true);
                writeStateLocked(true);
            }
            log("stop");
            return;
        }
        if (CMD_PAUSE.equals(command)) {
            synchronized (LOCK) {
                boolean ok = pauseLocked();
                writeStateLocked(true);
                if (ok) {
                    log("pause at " + currentPositionMs + "ms");
                }
            }
            return;
        }
        if (CMD_RESUME.equals(command)) {
            synchronized (LOCK) {
                boolean ok = resumeLocked();
                writeStateLocked(true);
                if (ok) {
                    log("resume at " + currentPositionMs + "ms");
                }
            }
            return;
        }
        if (command.startsWith(CMD_SEEK)) {
            long ms;
            try {
                ms = Long.parseLong(command.substring(CMD_SEEK.length()).trim());
            } catch (Throwable t) {
                log("bad seek command");
                return;
            }
            synchronized (LOCK) {
                boolean ok = seekLocked(ms);
                writeStateLocked(true);
                if (ok) {
                    log("seek to " + ms + "ms");
                }
            }
            return;
        }
        String name = command.startsWith(CMD_PLAY) ? command.substring(CMD_PLAY.length()) : command;
        name = name.trim();
        if (!validName(name)) {
            log("bad name");
            return;
        }
        synchronized (LOCK) {
            playLocked(name, 0);
            writeStateLocked(true);
        }
    }

    private static boolean validName(String name) {
        return FileOperations.padName(name);
    }

    private static boolean playLocked(String name, long fromMs) {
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
                if (ic != icd) {
                    if (temp != null) temp.delete();
                    return false;
                }
                selected = player;
            }
            stopLocked(true, true);
            if (selected != null && selected == player && ic == icd) {
                InterruptHook.cancelCurrent(selected);
                sleep(180);
            }
            if (ic != icd) {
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
                icd = PlaybackUtils.findNestedField(player, icdClass);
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
        long minGap = (currentActive || currentPlaying || currentPaused) ? 400 : 5000;
        if (!force && lastStateWrite != 0 && tick - lastStateWrite < minGap) {
            return;
        }
        long pos = positionLocked();
        StringBuilder sb = new StringBuilder(192);
        sb.append("ready=").append(resolveIcd() != null ? 1 : 0).append('\n');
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
