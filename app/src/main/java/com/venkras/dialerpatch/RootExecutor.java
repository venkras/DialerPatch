package com.venkras.dialerpatch;

import android.content.Context;

/** Shared entry point for bounded su calls. Callers keep their own ordering per operation. */
final class RootExecutor {
    private static volatile String workingSu;

    private RootExecutor() {}

    static final class Result {
        final String output;
        final String error;

        Result(String output, String error) {
            this.output = output;
            this.error = error;
        }
    }

    static Result run(Context context, String cmd) {
        return run(context, cmd, 15000);
    }

    static Result run(Context context, String cmd, long timeoutMs) {
        String[] candidates = {
            workingSu, "/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su", "su"
        };
        if (android.os.Process.myUid() / 100000 != 0) {
            return new Result("", context.getString(R.string.profile_error));
        }
        for (String c : new java.util.LinkedHashSet<>(java.util.Arrays.asList(candidates))) {
            if (c == null) continue;
            if (Thread.currentThread().isInterrupted()) {
                return new Result("", context.getString(R.string.command_expired));
            }
            Process process;
            try {
                process = new ProcessBuilder(c, "-c", FileOperations.wrap(cmd))
                    .redirectErrorStream(true).start();
            } catch (java.io.IOException missing) {
                continue;
            } catch (SecurityException denied) {
                return new Result("", context.getString(R.string.permission_denied));
            }
            try {
                String output = FileOperations.output(process, timeoutMs);
                int code = process.exitValue();
                if (code == FileOperations.CONTEXT_ERROR) return new Result("", context.getString(R.string.context_error));
                if (code == 0) {
                    workingSu = c;
                    return new Result(output, null);
                }
                return new Result("", context.getString(R.string.su_exit, code));
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                return new Result("", context.getString(R.string.su_error, e.getClass().getSimpleName()));
            }
        }
        return new Result("", context.getString(R.string.no_su));
    }
}
