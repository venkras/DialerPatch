package com.venkras.dialerpatch;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Last primary-process installation. No method names, paths, call data or audio labels. */
final class HookReport {
    enum Target {
        PixelFeatureHook, AudioEmoji, SonicHook, SonicButtonHook, InterruptHook,
        SoundpadHook, SoundpadCalls, NoLockHook, CanRecord, Geofence, TtsFallbackHook,
        SilenceAudioHook, HideCompanyChipHook
    }
    private static final AtomicInteger flags = new AtomicInteger();
    private static final AtomicBoolean writing = new AtomicBoolean();
    private static volatile int watch;
    private static volatile File directory;
    private static long installed, millis;
    private static String cache;
    private HookReport() {}

    static void installed(Target target) {
        flags.getAndUpdate(value -> value | (1 << target.ordinal()));
    }

    static void finish(String dataDir, String summary, long elapsed) {
        installed = System.currentTimeMillis();
        millis = elapsed;
        cache = summary.startsWith("HIT ") ? "hit" : summary.contains("saved=true") ? "saved"
            : summary.contains("saved=false") ? "unsaved" : "unknown";
        directory = new File(dataDir, "files");
        publish();
    }

    static void observer(int status) {
        if (watch == status) return;
        watch = status;
        publish();
    }

    private static void publish() {
        if (directory == null || !writing.compareAndSet(false, true)) return;
        try {
            Thread writer = new Thread(() -> {
                int snapshot = watch;
                File tmp = null;
                try {
                    Properties p = new Properties();
                    p.setProperty("installed", Long.toString(installed));
                    p.setProperty("time", Long.toString(millis));
                    p.setProperty("cache", cache);
                    p.setProperty("watch", Integer.toString(snapshot));
                    for (Target t : Target.values()) {
                        p.setProperty(t.name(), (flags.get() & (1 << t.ordinal())) == 0 ? "0" : "1");
                    }
                    tmp = File.createTempFile(".dp-report-", ".tmp", directory);
                    try (FileOutputStream stream = new FileOutputStream(tmp)) { p.store(stream, null); }
                    if (!tmp.renameTo(new File(directory, "dialerpatch-report"))) tmp.delete();
                } catch (Throwable ignored) {
                    if (tmp != null) tmp.delete();
                } finally {
                    writing.set(false);
                    if (snapshot != watch) publish();
                }
            }, "DialerPatch-report");
            writer.setDaemon(true);
            writer.start();
        } catch (Throwable ignored) { writing.set(false); }
    }
}
