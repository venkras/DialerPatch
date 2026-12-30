package com.venkras.dialerpatch;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

final class RestoreSmoke {
    private static final String ID = UUID.randomUUID().toString();

    static void run(Path tmp) throws Exception {
        Path live = Files.createDirectory(tmp.resolve("library"));
        RestoreJournal journal = new RestoreJournal(live.toFile());
        journal.begin(ID);
        assert new RestoreJournal(live.toFile()).read().local;
        try {
            journal.begin(UUID.randomUUID().toString());
            throw new AssertionError("Replaced an active restore");
        } catch (IOException expected) { }
        journal.beforeDialer(ID);
        assert !journal.read().local;
        assert journal.publishedId() == null;
        Map<String, Object> prefs = Map.of("pad_label_звук.wav", "Мой звук", "pad_local", true);
        journal.publish(ID, prefs);
        RestoreJournal restarted = new RestoreJournal(live.toFile());
        assert restarted.publishedId().equals(restarted.read().id);
        assert restarted.settings().equals(prefs);
        restarted.finish(ID);
        assert !journal.pending();
        assert journal.settings().equals(prefs);
        // An unconfirmed restore must not pin subsequent edits to the ZIP.
        journal.saveLocal(ID, prefs);
        journal.clearSnapshot();
        Map<String, Object> edited = Map.of("theme", "amoled", "lang", "en",
                "pad_label_звук.wav", "Новое имя", "pad_local", false);
        restarted.saveLocal(ID, edited);
        RestoreJournal cold = new RestoreJournal(live.toFile());
        assert cold.localId().equals(ID) && cold.localSettings().equals(edited);
        assert !cold.hasSnapshot();
        try {
            cold.saveLocal(ID, Map.of("theme", "unknown"));
            throw new AssertionError("Invalid local preferences accepted");
        } catch (IOException expected) { }
        assert cold.localSettings().equals(edited);
        journal.finishLegacy(ID);
        assert restarted.legacyDone(ID);
        assert !restarted.legacyDone(UUID.randomUUID().toString());
        Path stage = Files.createDirectory(live.resolve(".restore-" + ID));
        Path track = Files.createDirectory(live.resolve("pad")).resolve("звук.wav");
        Path incoming = Files.createDirectory(stage.resolve("pad")).resolve("звук.wav");
        Files.writeString(track, "old");
        Files.writeString(incoming, "new");
        Files.createDirectory(stage.resolve("sounds"));
        for (String dir : List.of("pad", "sounds"))
            RestoreLocal.swap(live.toFile(), stage.toFile(), dir);
        assert Files.readString(track).equals("new");
        for (int attempt = 0; attempt < 2; attempt++)
            for (String dir : List.of("pad", "sounds"))
                RestoreLocal.rollback(live.toFile(), stage.toFile(), dir);
        assert Files.readString(track).equals("old");
        assert Files.readString(incoming).equals("new");

        // A crash between renames with a recreated library directory.
        Files.move(track.getParent(), stage.resolve("old-pad"));
        Files.createDirectory(track.getParent());
        Files.writeString(track, "unrelated");
        try {
            RestoreLocal.rollback(live.toFile(), stage.toFile(), "pad");
            throw new AssertionError("Overwrote new library");
        } catch (DirectoryNotEmptyException expected) { }
        assert Files.readString(track).equals("unrelated");
        Files.delete(track);
        RestoreLocal.rollback(live.toFile(), stage.toFile(), "pad");
        assert Files.readString(track).equals("old");

        Path dialer = Files.createDirectory(tmp.resolve("fake dialer"));
        Path pad = dialer.resolve("pad_звук.wav");
        Path state = dialer.resolve("state");
        Path work = dialer.resolve(".restore-" + ID);
        Files.writeString(pad, "old");
        Files.writeString(state, "active=0\n");
        Files.writeString(dialer.resolve("mode"), "original");
        String prepare = RestoreFiles.prepare(ID, stage.toFile(), Map.of());
        shell(dialer, prepare, 0);
        Files.writeString(state, "active=1\n");
        shell(dialer, RestoreFiles.swap(ID), 78);
        assert Files.readString(pad).equals("old");
        Files.writeString(state, "active=0\n");
        shell(dialer, RestoreFiles.swap(ID), 0);
        assert Files.readString(pad).equals("new");
        // Interrupt rollback after moving a single replacement.
        Files.move(pad, work.resolve("new").resolve(pad.getFileName()));
        shell(dialer, RestoreFiles.rollback(ID), 0);
        shell(dialer, RestoreFiles.rollback(ID), 0);
        assert Files.readString(pad).equals("old");
        assert Files.readString(dialer.resolve("mode")).equals("original");
        shell(dialer, RestoreFiles.cleanup(ID), 0);
        assert Files.notExists(work);
        shell(dialer, prepare, 0);
        Files.move(pad, work.resolve("old").resolve(pad.getFileName()));
        shell(dialer, RestoreFiles.rollback(ID), 0);
        assert Files.readString(pad).equals("old");
        shell(dialer, RestoreFiles.cleanup(ID), 0);
        assert Files.readString(state).equals("active=0\n");
        System.out.println("Local and dialer restore checks passed");
    }

    private static void shell(Path dialer, String script, int expected) throws Exception {
        // Only a private temp tree. No su, Android ownership changes or SELinux tools.
        String test = script.replace(FileOperations.DIR, dialer.toString())
                .replace(FileOperations.FILES, dialer.getParent().toString());
        if (test.contains("/data/") || !test.contains(dialer.toString())) throw new IOException();
        String sh = System.getenv().getOrDefault("TEST_SHELL", "/bin/sh");
        int status = new ProcessBuilder(sh, "-c",
                "restorecon() { :; }; chown() { :; }; " + test).inheritIO().start().waitFor();
        if (status != expected) throw new AssertionError("exit " + status + ", expected " + expected);
    }
}
