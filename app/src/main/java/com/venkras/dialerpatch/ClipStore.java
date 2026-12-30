package com.venkras.dialerpatch;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Runs on FILE_WRITES, serialized with import, rename, delete and backup. */
final class ClipStore {
    private ClipStore() {}

    static int save(Context context, File source, File pcm, WavFile.Info info, long start, long end,
                    long originalSize, long modified, String copyLabel) {
        File temp = null;
        try {
            boolean replace = copyLabel == null;
            if (!FileOperations.padName(source.getName()) || !source.isFile()
                    || Files.isSymbolicLink(source.toPath()) || source.length() != originalSize
                    || source.lastModified() != modified || (replace && !source.equals(pcm))) {
                return R.string.clip_changed;
            }
            SharedPreferences prefs = context.getSharedPreferences("settings", 0);
            if (prefs.contains(LibraryBackup.PENDING)) return R.string.restore_recovery;
            File dir = source.getParentFile();
            String name = replace ? source.getName() : MainActivity.sanitizeName(copyLabel) + ".wav";
            if (!FileOperations.padName(name)) return R.string.pad_empty_name;
            File dest = new File(dir, name);
            if (!replace) {
                File[] files = dir.listFiles();
                if (files == null) return R.string.pad_local_error;
                for (File file : files) {
                    String other = file.getName();
                    String label = prefs.getString("pad_label_" + other, null);
                    if (label == null) {
                        int dot = other.lastIndexOf('.');
                        label = dot > 0 ? other.substring(0, dot) : other;
                        if (label.startsWith("pad_")) label = label.substring(4);
                    }
                    if (name.equalsIgnoreCase(other) || copyLabel.equalsIgnoreCase(label))
                        return R.string.pad_name_taken;
                }
            }

            temp = File.createTempFile(".clip-", ".wav", dir);
            try (WaveClip clip = new WaveClip(pcm, info, start, end)) { clip.write(temp); }
            String target = FileOperations.DIR + "/pad_" + name;
            String quoted = FileOperations.quote(target);
            String guard = replace
                ? "if [ -e \"$D/cmd\" ] || { grep -qx 'active=1' \"$D/state\" 2>/dev/null && grep -Fqx "
                    + FileOperations.quote("name=pad_" + name) + " \"$D/state\"; }; then echo BUSY; exit 0; fi; "
                : "if [ -e " + quoted + " ] || [ -L " + quoted + " ]; then echo EXISTS; exit 0; fi; ";
            RootExecutor.Result result = RootExecutor.run(context, FileOperations.directory() + guard
                + FileOperations.publish(temp.getAbsolutePath(), target, false));
            if (result.error != null) return R.string.clip_sync_failed;
            if (result.output.trim().endsWith("BUSY")) return R.string.clip_busy;
            if (result.output.trim().endsWith("EXISTS")) return R.string.pad_name_taken;
            try {
                if (replace) Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
                else Files.move(temp.toPath(), dest.toPath());
            } catch (IOException | SecurityException error) {
                String undo = replace ? FileOperations.directory()
                    + FileOperations.publish(source.getAbsolutePath(), target, false)
                    : "rm -f " + quoted + " && test ! -e " + quoted;
                return RootExecutor.run(context, undo).error == null
                    ? R.string.pad_local_error : R.string.pad_rollback_error;
            }
            if (!replace) {
                SharedPreferences.Editor change = prefs.edit().putString("pad_label_" + name, copyLabel);
                new PadCategories(prefs).copyGroup(change, source.getName(), name);
                change.apply();
            }
            return 0;
        } catch (Exception failed) {
            return R.string.pad_local_error;
        } finally {
            if (temp != null) temp.delete();
        }
    }
}
