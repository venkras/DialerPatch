package com.venkras.dialerpatch;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;

final class UwupadImport {
    // All network and codec work runs outside the soundpad writer.
    static File fetch(Context context, UwupadClient.Sound sound) throws Exception {
        File input = File.createTempFile("uw-", ".audio", context.getCacheDir());
        File wav = null;
        try {
            UwupadClient.download(UwupadKey.read(context), sound, input);
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            wav = File.createTempFile("uw-", ".wav", context.getCacheDir());
            try {
                WavConvert.convertToWav(input, wav, true, 32L << 20);
                long duration = WavFile.durationMs(wav);
                if (!UwupadClient.acceptsDecodedDuration(duration)) throw new IOException();
            } catch (Exception invalid) {
                throw new UwupadClient.Failure(R.string.uw_decode);
            }
            File done = wav;
            wav = null;
            return done;
        } finally {
            input.delete();
            if (wav != null) wav.delete();
        }
    }

    // Serialized with restore, local import and edit. Only generated file names enter su.
    static int save(Context context, File wav, UwupadClient.Sound sound, String group) {
        try {
            if (LibraryBackup.pending(context)) return R.string.restore_recovery;
            SharedPreferences prefs = context.getSharedPreferences("settings", 0);
            PadCategories categories = new PadCategories(prefs);
            if (!categories.exists(group)) return R.string.uw_category_lost;
            File pad = new File(context.getFilesDir(), "pad");
            if (Files.isSymbolicLink(pad.toPath()) || (!pad.isDirectory() && !pad.mkdir()))
                return R.string.pad_local_error;
            if (WavFile.read(wav) == null) return R.string.uw_decode;
            String base = MainActivity.sanitizeName(sound.title);
            if (!FileOperations.padName(base)) base = "uw_" + sound.id;
            String name = base + ".wav";
            int index = 1;
            while (Files.exists(new File(pad, name).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                name = base + "_" + (++index) + ".wav";
            }
            if (!FileOperations.padName(name)) return R.string.pad_local_error;
            File local = new File(pad, name);
            String remote = FileOperations.DIR + "/pad_" + name;
            String quoted = FileOperations.quote(remote);
            String command = FileOperations.directory()
                    + "if [ -e " + quoted + " ] || [ -L " + quoted + " ]; then echo EXISTS; exit 0; fi; "
                    + FileOperations.publish(wav.getAbsolutePath(), remote, false);
            RootExecutor.Result result = RootExecutor.run(context, command);
            if (result.error != null) return R.string.clip_sync_failed;
            if (result.output.trim().endsWith("EXISTS")) return R.string.pad_name_taken;
            try {
                Files.move(wav.toPath(), local.toPath());
            } catch (IOException | SecurityException error) {
                return RootExecutor.run(context, "rm -f " + quoted + " && test ! -e " + quoted).error == null
                        ? R.string.pad_local_error : R.string.pad_rollback_error;
            }
            String label = index == 1 ? sound.title : context.getString(R.string.uw_copy, sound.title, index);
            prefs.edit().putString("pad_label_" + name, label).apply();
            if (!group.isEmpty()) categories.assign(Collections.singleton(name), group);
            return R.string.uw_added;
        } catch (Exception failed) { return R.string.pad_local_error; }
        finally { wav.delete(); }
    }
}
