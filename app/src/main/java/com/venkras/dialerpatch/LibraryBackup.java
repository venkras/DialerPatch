package com.venkras.dialerpatch;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;

/** Run on FILE_WRITES. A pending ID survives process death between directory swaps. */
final class LibraryBackup {
    // A missing phase flag means RC1, where a dialer swap may already have started.
    private static final String LOCAL_ONLY = "restore_local_id";
    private static final String FAILURE = "restore_failure";
    private static final String ROLLBACK = "rollback_failure";
    private static final String PENDING = "restore_pending";
    private static final String[] DIRS = {"pad", "sounds"};
    private final String id = UUID.randomUUID().toString();
    private final File stage;
    private final File root;
    private final Context app;
    private final SharedPreferences prefs;
    private Map<String, Object> values;
    int sounds, emoji;

    LibraryBackup(Context context) {
        app = context.getApplicationContext();
        root = app.getFilesDir();
        stage = new File(root, ".restore-" + id);
        prefs = app.getSharedPreferences("settings", 0);
    }

    void exportTo(Uri uri) throws Exception {
        File tmp = File.createTempFile("export-", ".zip", app.getCacheDir());
        try {
            try (OutputStream out = new FileOutputStream(tmp)) {
                LibraryArchive.write(root, prefs.getAll(), out);
            }
            try (InputStream input = new FileInputStream(tmp);
                 OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException();
                LibraryArchive.copy(input, out, LibraryArchive.LIMIT + (16L << 20), null);
            }
        } finally { tmp.delete(); }
    }

    void inspect(Uri uri) throws Exception {
        if (!stage.mkdir()) throw new IOException();
        File zip = new File(stage, "incoming.zip");
        try {
            try (InputStream input = app.getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(zip)) {
                if (input == null) throw new IOException();
                LibraryArchive.copy(input, out, LibraryArchive.LIMIT + (16L << 20), null);
            }
            values = LibraryArchive.read(zip, stage);
            sounds = count(new File(stage, "pad"));
            emoji = count(new File(stage, "sounds"));
        } finally { zip.delete(); }
    }

    private static int count(File dir) throws IOException {
        String[] names = dir.list();
        if (names == null) throw new IOException();
        return names.length;
    }

    private static void settings(SharedPreferences prefs, SharedPreferences.Editor change, Map<String, ?> map) {
        for (String key : prefs.getAll().keySet()) if (LibraryArchive.managed(key)) change.remove(key);
        for (Map.Entry<String, ?> e : map.entrySet()) {
            if (!LibraryArchive.managed(e.getKey())) continue;
            if (e.getValue() instanceof Boolean) change.putBoolean(e.getKey(), (Boolean) e.getValue());
            else change.putString(e.getKey(), (String) e.getValue());
        }
    }

    static String details(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("settings", 0);
        String error = prefs.getString(FAILURE, "");
        String rollback = prefs.getString(ROLLBACK, "");
        if (!rollback.isEmpty()) error += (error.isEmpty() ? "" : " / ") + rollback;
        if (error.isEmpty() && !pending(context)) {
            return unconfirmed == null ? "" : context.getString(R.string.restore_settings_unconfirmed);
        }
        return context.getString(pending(context) ? R.string.restore_pending_code
            : R.string.restore_last_error, error);
    }

    private static final class RootFailure extends IOException {
        RootFailure(String safeReason) { super(safeReason); }
    }

    private static void run(Context context, String command, long timeout) throws IOException {
        RootExecutor.Result result = RootExecutor.run(context, command, timeout);
        if (result.error != null) throw new RootFailure(result.error);
    }

    private static void record(SharedPreferences prefs, String key, String phase, Exception error) {
        // Only RootExecutor's fixed messages and class names. Filesystem errors can include paths.
        String reason = error instanceof RootFailure ? error.getMessage() : error.getClass().getSimpleName();
        String summary = phase + " · " + reason;
        prefs.edit().putString(key, summary).apply();
        android.util.Log.w("DialerPatchApp", summary);
    }

    private static final String APPLIED = "restore_applied_id";
    private static volatile String unconfirmed;
    private static volatile String checked;

    static boolean pending(Context c) {
        RestoreJournal journal = new RestoreJournal(c.getFilesDir());
        return journal.pending() || c.getSharedPreferences("settings", 0).contains(PENDING)
                || (journal.hasSnapshot() && checked == null);
    }

    private static void replay(SharedPreferences prefs, RestoreJournal journal) throws IOException {
        String id = journal.publishedId();
        if (id == null) return;
        if (!id.equals(prefs.getString(APPLIED, null))) {
            SharedPreferences.Editor change = prefs.edit().putString(APPLIED, id)
                    .remove(FAILURE).remove(ROLLBACK);
            settings(prefs, change, journal.settings());
            // A false result can still update the in-memory map. Keep the durable
            // snapshot until a cold process sees the marker or commit succeeds.
            unconfirmed = id;
            if (change.commit()) unconfirmed = null;
            else {
                if (!id.equals(prefs.getString(APPLIED, null))) throw new IOException();
                android.util.Log.w("DialerPatchApp", "restore-settings · awaiting disk confirmation");
            }
        }
        checked = id;
        if (!journal.pending()) clearConfirmed(journal, id);
    }

    private static void clearConfirmed(RestoreJournal journal, String id) {
        if (id.equals(unconfirmed)) return;
        try { journal.clearSnapshot(); }
        catch (IOException cleanup) {
            // The applied ID prevents a leftover snapshot from replacing later edits.
            android.util.Log.w("DialerPatchApp", "restore-settings · cleanup deferred");
        }
    }

    void restore() throws Exception {
        if (values == null || pending(app)) throw new IOException();
        RestoreJournal journal = new RestoreJournal(root);
        String phase = "prepare";
        try {
            run(app, RestoreFiles.prepare(id, stage, values), 180000);
            phase = "journal";
            journal.begin(id);
            for (String dir : DIRS) {
                phase = "local-" + dir;
                RestoreLocal.swap(root, stage, dir);
            }
            phase = "journal-swap";
            journal.beforeDialer(id);
            phase = "dialer-swap";
            run(app, RestoreFiles.swap(id), 120000);
            phase = "settings";
            journal.publish(id, values);
            replay(prefs, journal);
            journal.finish(id);
            clearConfirmed(journal, id);
        } catch (Exception failure) {
            record(prefs, FAILURE, phase, failure);
            if (journal.pending() && recover(app) && id.equals(prefs.getString(APPLIED, null))) return;
            throw failure;
        } finally {
            if (!journal.pending()) {
                if (stage.exists()) RootExecutor.run(app, RestoreFiles.cleanup(id), 120000);
                discard();
            }
        }
    }

    static boolean recover(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("settings", 0);
        File root = context.getFilesDir();
        RestoreJournal journal = new RestoreJournal(root);
        String phase = "rollback-journal";
        try {
            String legacy = prefs.getString(PENDING, null);
            if (legacy != null) {
                if (!RestoreJournal.valid(legacy)) throw new IOException();
                if (!journal.legacyDone(legacy)) {
                    File stage = new File(root, ".restore-" + legacy);
                    for (String dir : DIRS) {
                        phase = "rollback-" + dir;
                        RestoreLocal.rollback(root, stage, dir);
                    }
                    if (!legacy.equals(prefs.getString(LOCAL_ONLY, null))) {
                        phase = "rollback-dialer";
                        run(context, RestoreFiles.rollback(legacy), 120000);
                    }
                    phase = "rollback-receipt";
                    journal.finishLegacy(legacy);
                    RootExecutor.run(context, RestoreFiles.cleanup(legacy), 120000);
                    remove(stage);
                }
                prefs.edit().remove(PENDING).remove(LOCAL_ONLY).remove(ROLLBACK).remove(FAILURE).apply();
            }
            phase = "restore-settings";
            replay(prefs, journal);
            if (!journal.pending()) return true;
            phase = "rollback-journal";
            RestoreJournal.Entry entry = journal.read();
            String id = entry.id;
            File stage = new File(root, ".restore-" + id);
            boolean published = id.equals(journal.publishedId());
            if (!published) {
                for (String dir : DIRS) {
                    phase = "rollback-" + dir;
                    RestoreLocal.rollback(root, stage, dir);
                }
                if (!entry.local) {
                    phase = "rollback-dialer";
                    run(context, RestoreFiles.rollback(id), 120000);
                }
            }
            phase = "journal-finish";
            journal.finish(id);
            prefs.edit().remove(ROLLBACK).apply();
            RootExecutor.run(context, RestoreFiles.cleanup(id), 120000);
            remove(stage);
            return true;
        } catch (Exception failure) {
            record(prefs, ROLLBACK, phase, failure);
            return false;
        }
    }

    void discard() {
        RestoreJournal journal = new RestoreJournal(root);
        try {
            if (journal.pending() && id.equals(journal.read().id)) return;
        } catch (IOException unknown) { return; }
        remove(stage);
    }

    private static void remove(File file) {
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory()) {
            File[] files = file.listFiles();
            if (files != null) for (File child : files) remove(child);
        }
        file.delete();
    }
}
