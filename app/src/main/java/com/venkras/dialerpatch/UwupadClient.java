package com.venkras.dialerpatch;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.*;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;

/** Personal tokens never leave the documented HTTPS origin, even on redirects. */
final class UwupadClient {
    private static final String API = "https://v0.uwupad.me/api/v1";
    static final int MAX_SECONDS = 120;

    static boolean acceptsDecodedDuration(long millis) {
        // Allow for rounding in the catalog and padding added by the codec.
        return millis > 0 && millis <= MAX_SECONDS * 1000L + 500;
    }

    private static final int LIMIT = 30;
    private static final int MAX_AUDIO = 12 * 1024 * 1024;
    private static volatile long retryAfter;

    static final class Failure extends IOException {
        final int message;
        Failure(int message) { this.message = message; }
    }

    static final class Sound {
        final long id;
        final String title, tags;
        final double seconds;
        final boolean loud, explicit;
        Sound(long id, String title, double seconds, boolean loud, boolean explicit, String tags) {
            this.tags = tags;
            this.loud = loud;
            this.explicit = explicit;
            this.id = id;
            this.title = title;
            this.seconds = seconds;
        }
    }

    static final class Page {
        final List<Sound> sounds = new ArrayList<>();
        boolean more;
        long pages;
    }

    static String query(String search, boolean newest, int page, String languages) throws IOException {
        if (!languages.isEmpty() && !languages.matches("[a-z]{2,5}(,[a-z]{2,5}){0,14}")) throw new IOException();
        if (page < 1 || search.length() > 160) throw new IOException();
        return "/sounds?category=all&order=desc&limit=" + LIMIT
                + "&page=" + page + "&sort=" + (newest ? "date" : "downloads")
                + (languages.isEmpty() ? "" : "&langs=" + languages)
                + (search.isEmpty() ? "" : "&q=" + URLEncoder.encode(search, "UTF-8"));
    }

    static Page search(String key, String search, boolean newest, int page, String languages) throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        long count = get(key, query(search, newest, page, languages), data, 1024 * 1024);
        return parse(data.toString("UTF-8"), page, count);
    }

    private static String tags(JSONArray tags) {
        if (tags == null) return "";
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (int i = 0; i < tags.length() && names.size() < 20; i++) {
            Object value = tags.opt(i);
            if (value instanceof JSONObject) value = ((JSONObject) value).opt("name");
            if (!(value instanceof String)) continue;
            String name = ((String) value).replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim()
                    .replaceFirst("^#+", "").trim();
            if (!name.isEmpty() && name.length() <= 80) names.add("#" + name);
        }
        return String.join("  ", names);
    }

    private static boolean flagged(JSONObject item, String field) {
        return item.optBoolean(field) || item.optInt(field, 0) == 1;
    }

    static Page parse(String json, int page, long headerTotal) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONArray array = root.getJSONArray("data");
        Page result = new Page();
        int limit = root.optInt("limit", LIMIT);
        if (limit < 1 || limit > 100 || array.length() > limit || root.optInt("page", page) != page)
            throw new IOException();
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null || !(item.opt("title") instanceof String)) continue;
            long id = item.optLong("id", -1);
            double duration = item.optDouble("dur", 0);
            String title = item.optString("title", "").replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
            if (id <= 0 || title.isEmpty() || duration < 0 || !Double.isFinite(duration)) continue;
            if (title.length() > 120) {
                int end = Character.isHighSurrogate(title.charAt(119)) ? 119 : 120;
                title = title.substring(0, end).trim();
            }
            result.sounds.add(new Sound(id, title, duration, flagged(item, "loud"), flagged(item, "expl"),
                    tags(item.optJSONArray("tags"))));
        }
        if (array.length() > 0 && result.sounds.isEmpty()) throw new IOException();
        long total = root.optLong("total", headerTotal);
        if (total > 0) result.pages = 1 + (total - 1) / limit;
        result.more = page < Integer.MAX_VALUE && array.length() > 0
                && (result.pages > 0 ? page < result.pages : array.length() == limit);
        return result;
    }

    static void download(String key, Sound sound, File target) throws Exception {
        if (sound.id <= 0) throw new IOException();
        try (FileOutputStream stream = new FileOutputStream(target)) {
            get(key, "/download/" + sound.id, stream, MAX_AUDIO);
        }
    }

    private static long get(String key, String path, OutputStream output, int limit) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        if (key == null || !key.matches("[!-~]{1,512}")) throw new Failure(R.string.uw_invalid);
        long retry = retryAfter;
        if (retry != 0 && System.nanoTime() - retry < 0) throw new Failure(R.string.uw_limit);
        HttpsURLConnection http = (HttpsURLConnection) new URL(API + path).openConnection();
        try {
            http.setConnectTimeout(10000);
            http.setReadTimeout(15000);
            http.setInstanceFollowRedirects(false);
            http.setUseCaches(false);
            if (path.startsWith("/sounds?")) http.setRequestProperty("Cache-Control", "no-cache");
            http.setRequestProperty("User-Agent", "DialerPatch/3.1 (Android)");
            http.setRequestProperty("X-API-Key", key);
            http.setRequestProperty("Accept-Encoding", "identity");
            int status = http.getResponseCode();
            if (status == 401 || status == 403) throw new Failure(R.string.uw_invalid);
            if (status == 429) {
                retryAfter = System.nanoTime() + 1_000_000_000L
                        * Math.max(1, Math.min(3600, http.getHeaderFieldInt("Retry-After", 60)));
                throw new Failure(R.string.uw_limit);
            }
            if (status != 200) throw new Failure(R.string.uw_network);
            long expected = http.getContentLengthLong();
            if (expected > limit) throw new Failure(R.string.uw_size);
            try (InputStream input = http.getInputStream()) {
                copy(input, output, limit, expected);
            }
            String total = http.getHeaderField("X-Total-Count");
            if (total == null) return -1;
            try { return Long.parseLong(total); }
            catch (NumberFormatException missing) { return -1; }
        } finally { http.disconnect(); }
    }

    static void copy(InputStream input, OutputStream output, int limit, long expected) throws IOException {
        byte[] buffer = new byte[16384];
        int total = 0;
        long start = System.nanoTime();
        for (int n; (n = input.read(buffer)) != -1;) {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() - start > 45000000000L)
                throw new InterruptedIOException();
            if (n > limit - total) throw new Failure(R.string.uw_size);
            output.write(buffer, 0, n);
            total += n;
        }
        if (total == 0 || expected >= 0 && total != expected) throw new IOException();
    }
}
