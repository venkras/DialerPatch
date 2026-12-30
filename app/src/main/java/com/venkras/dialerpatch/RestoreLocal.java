package com.venkras.dialerpatch;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;

/** All paths are siblings on app-private storage. Never copy or replace a live tree. */
final class RestoreLocal {
    private RestoreLocal() {}

    private static boolean directory(File path) throws IOException {
        try {
            BasicFileAttributes attrs = Files.readAttributes(path.toPath(), BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isDirectory()) throw new IOException("unexpected entry");
            return true;
        } catch (java.nio.file.NoSuchFileException absent) {
            return false;
        }
    }

    private static void move(File from, File to) throws IOException {
        if (!directory(from) || directory(to)) throw new IOException("directory conflict");
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
    }

    static void swap(File root, File stage, String name) throws IOException {
        File live = new File(root, name);
        if (!directory(live) && !live.mkdir()) throw new IOException("mkdir");
        move(live, new File(stage, "old-" + name));
        move(new File(stage, name), live);
    }

    static void rollback(File root, File stage, String name) throws IOException {
        if (!directory(stage)) throw new IOException("missing stage");
        File old = new File(stage, "old-" + name);
        if (!directory(old)) return;
        File live = new File(root, name);
        if (directory(live)) {
            File saved = new File(stage, name);
            // After a failed second rename the catalog may recreate an empty
            // live directory. Never overwrite staged data or a new sound.
            if (directory(saved)) {
                Files.delete(live.toPath()); // succeeds only on an empty directory
            } else {
                move(live, saved);
            }
        }
        move(old, live);
    }
}
