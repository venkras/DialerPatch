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

    void restore() throws Exception {
        if (values == null || prefs.contains(PENDING)) throw new IOException();
        Map<String, ?> before = prefs.getAll();
        boolean prepared = false;
        try {
            String cmd = RestoreFiles.prepare(id, stage, values);
            if (RootExecutor.run(app, cmd, 180000).error != null) throw new IOException();
            prepared = true;
            if (!prefs.edit().putString(PENDING, id).commit()) throw new IOException();
            for (String dir : DIRS) {
                File current = new File(root, dir);
                if (Files.isSymbolicLink(current.toPath())) throw new IOException();
                if (!current.isDirectory() && !current.mkdir()) throw new IOException();
                Files.move(current.toPath(), new File(stage, "old-" + dir).toPath());
                Files.move(new File(stage, dir).toPath(), current.toPath());
            }
            if (RootExecutor.run(app, RestoreFiles.swap(id), 120000).error != null) throw new IOException();
            SharedPreferences.Editor change = prefs.edit().remove(PENDING);
            settings(prefs, change, values);
            if (!change.commit()) {
                // A failed commit also updates the process-local preferences.
                SharedPreferences.Editor revert = prefs.edit().putString(PENDING, id);
                settings(prefs, revert, before);
                revert.commit();
                throw new IOException();
            }
        } catch (Exception failure) {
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
        if (!id.matches("[0-9a-f-]{36}")) return false;
        File root = context.getFilesDir();
        File stage = new File(root, ".restore-" + id);
        try {
            if (!stage.isDirectory()) return false;
            for (String dir : DIRS) {
                File old = new File(stage, "old-" + dir);
                if (!old.isDirectory()) continue;
                File current = new File(root, dir);
                if (current.exists()) Files.move(current.toPath(), new File(stage, dir).toPath());
                Files.move(old.toPath(), current.toPath());
            }
            if (RootExecutor.run(context, RestoreFiles.rollback(id), 120000).error != null) return false;
            if (!prefs.edit().remove(PENDING).commit()) {
                prefs.edit().putString(PENDING, id).apply();
                return false;
            }
            RootExecutor.run(context, RestoreFiles.cleanup(id), 120000);
            remove(stage);
            return true;
        } catch (Exception failure) { return false; }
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
