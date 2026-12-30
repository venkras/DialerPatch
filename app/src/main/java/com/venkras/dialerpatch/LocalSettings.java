package com.venkras.dialerpatch;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Used only after a restore could not confirm a SharedPreferences write. */
final class LocalSettings {
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean scheduled = new AtomicBoolean();
    private static final Object DISK = new Object();
    private static volatile boolean failed;
    private static volatile boolean enabled;
    private static boolean initialized;
    private static RestoreJournal store;

    // SharedPreferences keeps listeners weakly. Keep this one alive for the process.
    private static final SharedPreferences.OnSharedPreferenceChangeListener LISTENER = (prefs, key) -> {
        if (key != null && !LibraryArchive.managed(key)) return;
        if (!scheduled.compareAndSet(false, true)) return;
        WRITER.execute(() -> {
            synchronized (DISK) {
                scheduled.set(false);
                try {
                    save(prefs);
                } catch (IOException | RuntimeException error) {
                    report(error);
                }
            }
        });
    };

    private LocalSettings() {}

    // Called before resolving the language or theme of any Activity.
    static synchronized void init(Context context) {
        if (initialized) return;
        initialized = true;
        store = new RestoreJournal(context.getFilesDir());
        if (!store.hasLocalSettings()) return;
        SharedPreferences prefs = context.getSharedPreferences("settings", 0);
        try {
            String id = store.localId();
            SharedPreferences.Editor change = prefs.edit().putString(LibraryBackup.APPLIED, id);
            LibraryBackup.settings(prefs, change, store.localSettings());
            change.apply();
            watch(prefs);
        } catch (IOException | RuntimeException error) {
            // Keep an unreadable copy intact. Do not overwrite it with defaults.
            report(error);
        }
    }

    private static void watch(SharedPreferences prefs) {
        if (enabled) return;
        prefs.registerOnSharedPreferenceChangeListener(LISTENER);
        enabled = true;
    }

    private static void save(SharedPreferences prefs) throws IOException {
        // Read inside the writer lock so a queued edit cannot overwrite a newer restore.
        java.util.Map<String, ?> values = prefs.getAll();
        store.saveLocal((String) values.get(LibraryBackup.APPLIED), values);
        failed = false;
    }

    // Runs on FILE_WRITES. Keep the restore journal until the first copy is durable.
    static void persistRestore(SharedPreferences prefs) throws IOException {
        synchronized (DISK) {
            watch(prefs);
            try {
                save(prefs);
            } catch (IOException | RuntimeException error) {
                report(error);
                throw error;
            }
        }
    }

    private static void report(Exception error) {
        failed = true;
        android.util.Log.w("DialerPatchApp", "settings-local · " + error.getClass().getSimpleName());
    }

    static boolean active() { return enabled; }
    static boolean failed() { return failed; }
}
