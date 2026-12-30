package com.venkras.dialerpatch;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/** The presence of the journal protects both old libraries, independently of preferences. */
final class RestoreJournal {
    private final File root;
    private final File active;

    RestoreJournal(File root) {
        this.root = root;
        active = new File(root, ".restore-active");
    }

    boolean pending() { return active.exists(); }

    static boolean valid(String id) {
        try { return id != null && id.length() == 36 && UUID.fromString(id).toString().equals(id); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    static final class Entry {
        final String id;
        final boolean local;
        Entry(String id, boolean local) { this.id = id; this.local = local; }
    }

    Entry read() throws IOException {
        if (active.length() != 37 || Files.isSymbolicLink(active.toPath())) throw new IOException();
        String data = new String(Files.readAllBytes(active.toPath()), StandardCharsets.US_ASCII);
        if (data.length() != 37 || !valid(data.substring(1))
                || !(data.startsWith("L") || data.startsWith("D"))) throw new IOException();
        return new Entry(data.substring(1), data.startsWith("L"));
    }

    private void write(File target, String data) throws IOException {
        write(target, data.getBytes(StandardCharsets.US_ASCII));
    }

    private void write(File target, byte[] bytes) throws IOException {
        File tmp = File.createTempFile(".journal-", ".tmp", root);
        try {
            try (FileOutputStream stream = new FileOutputStream(tmp)) {
                stream.write(bytes);
                stream.getFD().sync();
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally { tmp.delete(); }
    }

    void begin(String id) throws IOException {
        if (!valid(id) || pending()) throw new IOException();
        write(active, "L" + id);
    }

    void beforeDialer(String id) throws IOException {
        Entry entry = read();
        if (!entry.local || !entry.id.equals(id)) throw new IOException();
        write(active, "D" + id);
    }

    void finish(String id) throws IOException {
        if (!read().id.equals(id)) throw new IOException();
        Files.delete(active.toPath());
    }

    // The restore snapshot is temporary. The fallback file tracks subsequent edits.
    private File snapshot() { return new File(root, ".restore-settings"); }

    private File local() { return new File(root, ".settings-local"); }

    boolean hasLocalSettings() { return local().exists(); }
    String localId() throws IOException { return readId(local()); }
    java.util.Map<String, Object> localSettings() throws IOException { return readSettings(local()); }

    void saveLocal(String id, java.util.Map<String, ?> values) throws IOException {
        if (!valid(id)) throw new IOException();
        writeSettings(local(), id, values);
    }

    void publish(String id, java.util.Map<String, ?> values) throws IOException {
        Entry entry = read();
        if (entry.local || !entry.id.equals(id)) throw new IOException();
        writeSettings(snapshot(), id, values);
    }

    private void writeSettings(File target, String id, java.util.Map<String, ?> values) throws IOException {
        byte[] settings = LibraryArchive.encodeSettings(values);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.write(id.getBytes(StandardCharsets.US_ASCII));
        data.write(settings);
        write(target, data.toByteArray());
    }

    boolean hasSnapshot() { return snapshot().exists(); }

    String publishedId() throws IOException {
        return hasSnapshot() ? readId(snapshot()) : null;
    }

    private String readId(File source) throws IOException {
        byte[] bytes = new byte[36];
        try (DataInputStream in = new DataInputStream(new FileInputStream(source))) {
            in.readFully(bytes);
        }
        String id = new String(bytes, StandardCharsets.US_ASCII);
        if (!valid(id)) throw new IOException();
        return id;
    }

    java.util.Map<String, Object> settings() throws IOException {
        return readSettings(snapshot());
    }

    private java.util.Map<String, Object> readSettings(File source) throws IOException {
        if (source.length() > (4 << 20) + 36) throw new IOException();
        byte[] raw = Files.readAllBytes(source.toPath());
        if (raw.length <= 36) throw new IOException();
        return LibraryArchive.decodeSettings(java.util.Arrays.copyOfRange(raw, 36, raw.length));
    }

    void clearSnapshot() throws IOException {
        if (pending()) throw new IOException();
        Files.deleteIfExists(snapshot().toPath());
    }

    // Only mark an RC1/RC2 restore resolved AFTER the necessary rollbacks.
    // A stale preference left on disk must not roll back a later library.
    void finishLegacy(String id) throws IOException {
        if (!valid(id)) throw new IOException();
        write(new File(root, ".restore-legacy-done"), id);
    }

    boolean legacyDone(String id) throws IOException {
        File receipt = new File(root, ".restore-legacy-done");
        return valid(id) && receipt.length() == 36 && id.equals(
                new String(Files.readAllBytes(receipt.toPath()), StandardCharsets.US_ASCII));
    }
}
