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
    static final String PENDING = "restore_pending";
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
        if (error.isEmpty() && !prefs.contains(PENDING)) return "";
        return context.getString(prefs.contains(PENDING) ? R.string.restore_pending_code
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

    void restore() throws Exception {
        if (values == null || prefs.contains(PENDING)) throw new IOException();
        Map<String, ?> before = prefs.getAll();
        boolean prepared = false;
        String phase = "prepare";
        try {
            String cmd = RestoreFiles.prepare(id, stage, values);
            run(app, cmd, 180000);
            prepared = true;
            phase = "journal";
            if (!prefs.edit().putString(PENDING, id).putString(LOCAL_ONLY, id).commit()) throw new IOException();
            for (String dir : DIRS) {
                phase = "local-" + dir;
                RestoreLocal.swap(root, stage, dir);
            }
            phase = "journal-swap";
            if (!prefs.edit().remove(LOCAL_ONLY).commit()) throw new IOException();
            phase = "dialer-swap";
            run(app, RestoreFiles.swap(id), 120000);
            phase = "settings";
            SharedPreferences.Editor change = prefs.edit().remove(PENDING).remove(FAILURE).remove(ROLLBACK);
            settings(prefs, change, values);
            if (!change.commit()) {
                // A failed commit also updates the process-local preferences.
                SharedPreferences.Editor revert = prefs.edit().putString(PENDING, id);
                settings(prefs, revert, before);
                if (!revert.commit()) {
                    android.util.Log.w("DialerPatchApp", "rollback-settings · commit failed");
                }
                throw new IOException();
            }
        } catch (Exception failure) {
            record(prefs, FAILURE, phase, failure);
            if (prepared && prefs.contains(PENDING)) recover(app);
            throw failure;
        } finally {
            if (!prefs.contains(PENDING)) {
                if (stage.exists()) RootExecutor.run(app, RestoreFiles.cleanup(id), 120000);
                discard();
            }
        }
    }

    static boolean recover(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("settings", 0);
        String id = prefs.getString(PENDING, null);
        if (id == null) return true;
        String phase = "rollback-journal";
        try {
            if (!id.matches("[0-9a-f-]{36}")) throw new IOException();
            File root = context.getFilesDir();
            File stage = new File(root, ".restore-" + id);
            for (String dir : DIRS) {
                phase = "rollback-" + dir;
                RestoreLocal.rollback(root, stage, dir);
            }
            if (!id.equals(prefs.getString(LOCAL_ONLY, null))) {
                phase = "rollback-dialer";
                run(context, RestoreFiles.rollback(id), 120000);
            }
            phase = "rollback-settings";
            if (!prefs.edit().remove(PENDING).remove(LOCAL_ONLY).remove(ROLLBACK).commit()) {
                prefs.edit().putString(PENDING, id).apply();
                throw new IOException();
            }
            RootExecutor.run(context, RestoreFiles.cleanup(id), 120000);
            remove(stage);
            return true;
        } catch (Exception failure) {
            record(prefs, ROLLBACK, phase, failure);
            return false;
        }
    }

    void discard() {
        if (!id.equals(prefs.getString(PENDING, null))) remove(stage);
    }

    private static void remove(File file) {
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory()) {
            File[] files = file.listFiles();
            if (files != null) for (File child : files) remove(child);
        }
        file.delete();
    }
}
