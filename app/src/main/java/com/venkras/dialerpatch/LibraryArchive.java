package com.venkras.dialerpatch;

import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Versioned, streaming ZIP. Only app-owned settings and flat audio entries are allowed. */
final class LibraryArchive {
    static final String[] EMOJI = {"applause", "party_popper", "sad", "cry_laugh", "poop", "drumroll"};
    static final long LIMIT = 1L << 30;
    private static final int SETTINGS_LIMIT = 4 << 20;
    private static final int MAX_ENTRIES = 4098;
    private static final String SETTINGS = "settings.properties";
    private static final String INDEX = "DialerPatch-v1.sha256";
    private static final List<String> TOGGLES = Arrays.asList("interrupt", "hide_company_chip", "monet", "pad_local");
    private static final List<String> TEXT = Arrays.asList("theme", "lang", "accent", "pad_sort", "pad_order");

    private LibraryArchive() {}

    static boolean managed(String key) {
        return TOGGLES.contains(key) || TEXT.contains(key)
            || key.startsWith("pad_label_") || key.startsWith("pad_favorite_")
            || key.startsWith("pad_group_title_") || key.startsWith("pad_group_file_")
            || key.startsWith("name_") && Arrays.asList(EMOJI).contains(key.substring(5));
    }

    private static void validate(String key, Object value) throws IOException {
        boolean toggle = TOGGLES.contains(key) || key.startsWith("pad_favorite_");
        if (!managed(key) || toggle && !(value instanceof Boolean) || !toggle && !(value instanceof String))
            throw new IOException();
        String text = value.toString();
        // pad_order is produced from sanitized file names. Reject nested or oversized JSON.
        if (key.equals("pad_order")) {
            if (!text.startsWith("[") || !text.endsWith("]")) throw new IOException();
            if (text.length() != 2) {
                String[] items = text.substring(1, text.length() - 1).split(",", MAX_ENTRIES);
                if (items.length > MAX_ENTRIES - 2) throw new IOException();
                for (String item : items) {
                    if (item.length() < 3 || item.length() > 253 || item.charAt(0) != '"'
                            || item.charAt(item.length() - 1) != '"'
                            || !FileOperations.padName(item.substring(1, item.length() - 1))) throw new IOException();
                }
            }
        }
        if (key.length() > 300 || (!key.equals("pad_order") && text.length() > 1024)
                || key.equals("lang") && !text.matches("ru|en")
                || key.equals("theme") && !text.matches("system|light|dark|amoled")
                || key.equals("accent") && !text.matches("#[0-9a-fA-F]{6}")
                || key.equals("pad_sort") && !text.matches("manual|name_asc|name_desc|newest|oldest|duration")
                || key.startsWith("pad_group_title_") && (text.trim().isEmpty() || text.length() > 32))
            throw new IOException();
        for (String prefix : new String[]{"pad_label_", "pad_favorite_", "pad_group_file_"}) {
            if (key.startsWith(prefix) && !FileOperations.padName(key.substring(prefix.length()))) throw new IOException();
        }
    }

    private static byte[] encode(Properties p) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        p.store(data, null);
        if (data.size() > SETTINGS_LIMIT) throw new IOException();
        return data.toByteArray();
    }

    private static Properties decode(byte[] raw) throws IOException {
        Properties p = new Properties();
        p.load(new ByteArrayInputStream(raw));
        return p;
    }

    private static String hash(MessageDigest hash) {
        return Base64.getEncoder().encodeToString(hash.digest());
    }

    static long copy(InputStream input, OutputStream output, long max, MessageDigest digest) throws IOException {
        byte[] buffer = new byte[32768];
        long count = 0;
        for (int n; (n = input.read(buffer)) != -1;) {
            count += n;
            if (count > max || Thread.currentThread().isInterrupted()) throw new IOException();
            if (digest != null) digest.update(buffer, 0, n);
            output.write(buffer, 0, n);
        }
        return count;
    }

    private static void checkPath(String entry) throws IOException {
        if (entry.startsWith("pad/") && FileOperations.padName(entry.substring(4))
                && entry.substring(4).getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 251) return;
        if (entry.startsWith("sounds/") && Arrays.asList(EMOJI).contains(entry.substring(7))) return;
        throw new IOException();
    }

    static byte[] encodeSettings(Map<String, ?> settings) throws IOException {
        Properties p = new Properties();
        for (Map.Entry<String, ?> item : settings.entrySet()) {
            String key = item.getKey();
            if (!managed(key)) continue;
            validate(key, item.getValue());
            p.setProperty(key, item.getValue().toString());
        }
        return encode(p);
    }

    static void write(File root, Map<String, ?> settings, OutputStream dest) throws Exception {
        Properties index = new Properties();
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] raw = encodeSettings(settings);
        long left = LIMIT - raw.length;
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(dest))) {
            zip.putNextEntry(new ZipEntry(SETTINGS));
            zip.write(raw);
            sha.update(raw);
            index.setProperty(SETTINGS, hash(sha));
            for (String folder : new String[]{"pad", "sounds"}) {
                File dir = new File(root, folder);
                if (Files.isSymbolicLink(dir.toPath())) throw new IOException();
                if (!dir.exists()) continue;
                File[] files = dir.listFiles();
                if (files == null) throw new IOException();
                for (File file : files) {
                    if (file.getName().startsWith(".")) continue;
                    String path = folder + "/" + file.getName();
                    checkPath(path);
                    if (index.size() >= MAX_ENTRIES - 1 || Files.isSymbolicLink(file.toPath())
                            || !file.isFile() || file.length() == 0) throw new IOException();
                    zip.putNextEntry(new ZipEntry(path));
                    try (InputStream in = new FileInputStream(file)) {
                        long written = copy(in, zip, left, sha);
                        if (written != file.length()) throw new IOException();
                        left -= written;
                    }
                    index.setProperty(path, hash(sha));
                }
            }
            zip.putNextEntry(new ZipEntry(INDEX));
            zip.write(encode(index));
        }
    }

    // The destination is a newly created private directory, never the active library.
    static Map<String, Object> read(File archive, File stage) throws Exception {
        if (!new File(stage, "pad").mkdir() || !new File(stage, "sounds").mkdir()) throw new IOException();
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        Properties hashes = new Properties(), expected = null, settings = null;
        long left = LIMIT;
        Set<String> seen = new HashSet<>();
        try (ZipFile zip = new ZipFile(archive)) {
            if (zip.size() > MAX_ENTRIES) throw new IOException();
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String key = entry.getName();
                if (entry.isDirectory() || !seen.add(key) || entry.getSize() <= 0) throw new IOException();
                boolean meta = SETTINGS.equals(key) || INDEX.equals(key);
                if (!meta) checkPath(key);
                long limit = INDEX.equals(key) ? SETTINGS_LIMIT : meta ? Math.min(SETTINGS_LIMIT, left) : left;
                if (entry.getSize() > limit) throw new IOException();
                ByteArrayOutputStream bytes = meta ? new ByteArrayOutputStream() : null;
                CRC32 crc = new CRC32();
                try (InputStream in = new CheckedInputStream(zip.getInputStream(entry), crc);
                     OutputStream out = meta ? bytes : Files.newOutputStream(new File(stage, key).toPath(),
                         java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
                    long count = copy(in, out, limit, sha);
                    if (count != entry.getSize() || crc.getValue() != entry.getCrc()) throw new IOException();
                    if (!INDEX.equals(key)) left -= count;
                }
                String digest = hash(sha);
                if (INDEX.equals(key)) expected = decode(bytes.toByteArray());
                else {
                    hashes.setProperty(key, digest);
                    if (SETTINGS.equals(key)) settings = decode(bytes.toByteArray());
                }
            }
        }
        if (settings == null || !hashes.equals(expected)) throw new IOException();
        return settingsMap(settings);
    }

    static Map<String, Object> decodeSettings(byte[] raw) throws IOException {
        if (raw.length > SETTINGS_LIMIT) throw new IOException();
        return settingsMap(decode(raw));
    }

    private static Map<String, Object> settingsMap(Properties settings) throws IOException {
        Map<String, Object> values = new HashMap<>();
        for (String key : settings.stringPropertyNames()) {
            String text = settings.getProperty(key);
            Object value = text;
            if (TOGGLES.contains(key) || key.startsWith("pad_favorite_")) {
                if (!"true".equals(text) && !"false".equals(text)) throw new IOException();
                value = Boolean.valueOf(text);
            }
            validate(key, value);
            values.put(key, value);
        }
        return values;
    }
}
