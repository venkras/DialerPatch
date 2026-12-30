package com.venkras.dialerpatch;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Helpers for the existing file protocol. No user-provided command text. */
final class FileOperations {
    static final String FILES = "/data/user/0/com.google.android.dialer/files";
    static final String DIR = FILES + "/custom_sounds";
    static final int CONTEXT_ERROR = 76;
    private static final java.util.regex.Pattern PAD_NAME =
        java.util.regex.Pattern.compile("[\\p{L}\\p{N}._-]+");

    static boolean padName(String name) {
        return name != null && !name.startsWith(".") && !name.contains("..")
            && PAD_NAME.matcher(name).matches();
    }

    private FileOperations() {}

    static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    static String wrap(String script) {
        String inner = "sh -c " + quote(script);
        return "if command -v nsenter >/dev/null 2>&1; then nsenter -t 1 -m -- " + inner
            + "; else " + inner + "; fi";
    }

    static String directory() {
        return "set -e; umask 077; D=" + quote(DIR) + "; U=$(stat -c %u:%g " + quote(FILES) + "); "
            + "mkdir -p \"$D\"; chown \"$U\" \"$D\"; chmod 700 \"$D\"; restorecon \"$D\" || exit "
            + CONTEXT_ERROR + "; test \"$(stat -c %u:%g:%a \"$D\")\" = \"$U:700\"; ";
    }

    // Temp and destination are siblings. Never expose a half-written file.
    static String publish(String source, String destination, boolean literal) {
        return "T=$(mktemp \"$D/.incoming.XXXXXXXX\"); "
            + "trap 'rm -f \"$T\"' EXIT; "
            + (literal ? "printf '%s\\n' " : "cat ") + quote(source) + " > \"$T\"; "
            + finishPublication(quote(destination), destination.equals(DIR + "/cmd"));
    }

    static String finishPadPublication() {
        return finishPublication("\"$D/pad_$b\"", false);
    }

    private static String finishPublication(String target, boolean command) {
        // A consumer may already have taken cmd by the time mv returns.
        return "test -s \"$T\"; chown \"$U\" \"$T\"; chmod 600 \"$T\"; restorecon \"$T\" || exit "
            + CONTEXT_ERROR + "; test \"$(stat -c %u:%g:%a \"$T\")\" = \"$U:600\"; "
            + "test ! -d " + target + "; mv -f \"$T\" " + target + "; trap - EXIT; "
            + (command ? "" : "test -s " + target + "; test \"$(stat -c %u:%g:%a "
                + target + ")\" = \"$U:600\"; ");
    }

    static String setting(String name, String value, boolean enabled) {
        String path = DIR + "/" + name;
        return enabled ? directory() + publish(value, path, true) : "rm -f " + quote(path);
    }

    static String syncSetting(String name, String value, boolean enabled) {
        String path = quote(DIR + "/" + name);
        return enabled ? "if [ \"$(cat " + path + " 2>/dev/null)\" != " + quote(value) + " ]; then "
            + setting(name, value, true) + "fi" : setting(name, value, false);
    }

    // Read concurrently so neither a full pipe nor a process holding stdout open can hang a worker.
    static String output(Process process, long timeoutMs) throws Exception {
        FutureTask<String> reader = new FutureTask<>(() -> {
            try (InputStream stream = process.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = stream.read(buffer)) != -1; ) {
                    if (out.size() + n > 65536) throw new IOException("Output limit");
                    out.write(buffer, 0, n);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        });
        Thread thread = new Thread(reader, "DialerPatch-output");
        thread.setDaemon(true);
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        try {
            thread.start();
            process.getOutputStream().close();
            if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw new java.util.concurrent.TimeoutException();
            }
            return reader.get(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            reader.cancel(true);
            try { process.getInputStream().close(); } catch (IOException ignored) {}
            try { process.getErrorStream().close(); } catch (IOException ignored) {}
        }
    }
}
