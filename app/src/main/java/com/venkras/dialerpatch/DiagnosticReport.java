package com.venkras.dialerpatch;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.StringReader;
import java.text.DateFormat;
import java.util.Date;
import java.util.Properties;

final class DiagnosticReport {
    private DiagnosticReport() {}

    private static String version(Context c, String name) {
        try {
            PackageInfo p = c.getPackageManager().getPackageInfo(name, 0);
            long code = Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
            return c.getString(R.string.version_label, p.versionName, code);
        } catch (Exception unknown) {
            return c.getString(R.string.diag_unknown);
        }
    }

    private static long number(Properties data, String key) {
        try { return Long.parseLong(data.getProperty(key)); }
        catch (RuntimeException invalid) { return -1; }
    }

    static String read(Context c) {
        StringBuilder text = new StringBuilder(c.getString(R.string.diag_system,
            version(c, c.getPackageName()), version(c, "com.google.android.dialer"),
            Build.VERSION.RELEASE, Build.VERSION.SDK_INT));
        String restore = LibraryBackup.details(c);
        if (!restore.isEmpty()) text.append("\n").append(restore);
        // Read only protocol metadata and timestamp, never copy a state dump, command or shell output to the UI.
        String script = "test \"$(id -u)\" = 0 || exit 1; echo root=1; "
            + "head -c 4096 " + FileOperations.quote(FileOperations.FILES + "/dialerpatch-report")
            + " 2>/dev/null; echo; grep -E '^(updated=[0-9]+|dp2=[-a-zA-Z0-9.|]+)$' "
            + FileOperations.quote(FileOperations.DIR + "/state") + " 2>/dev/null || :";
        RootExecutor.Result r = RootExecutor.run(c, script);
        Properties p = new Properties();
        try { p.load(new StringReader(r.output)); }
        catch (Exception invalid) { p.clear(); }
        boolean root = r.error == null && "1".equals(p.getProperty("root"));
        text.append(c.getString(R.string.diag_root, c.getString(root ? R.string.diag_ok : R.string.diag_unknown)));
        if (!root) return text.append("\n").append(r.error == null ? c.getString(R.string.diag_unknown) : r.error).toString();
        long now = System.currentTimeMillis();
        PadProtocol.State wire = PadProtocol.State.parse(p.getProperty("dp2", ""));
        long age = wire == null ? now - number(p, "updated")
                : android.os.SystemClock.elapsedRealtime() - wire.elapsed;
        text.append(c.getString(R.string.diag_link, c.getString(age >= -1000 && age <= 12000
            ? R.string.diag_recent : R.string.diag_no_link)));
        if (age >= -1000 && age <= 12000) {
            text.append(c.getString(R.string.diag_protocol, wire == null ? 1 : 2));
        }
        long installed = number(p, "installed");
        long updated = 0;
        for (String pkg : new String[]{c.getPackageName(), "com.google.android.dialer"}) {
            try { updated = Math.max(updated, c.getPackageManager().getPackageInfo(pkg, 0).lastUpdateTime); }
            catch (Exception ignored) {}
        }
        if (installed <= 0 || installed < updated || installed > now + 1000) return text.append(c.getString(R.string.diag_missing)).toString();
        String when = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(new Date(installed));
        int cache;
        switch (p.getProperty("cache", "")) {
            case "hit": cache = R.string.diag_hit; break;
            case "saved": cache = R.string.diag_saved; break;
            case "unsaved": cache = R.string.diag_unsaved; break;
            default: cache = R.string.diag_unknown;
        }
        int watch;
        switch (p.getProperty("watch", "")) {
            case "1": watch = R.string.diag_wait; break;
            case "2": watch = R.string.diag_watch; break;
            case "3": watch = R.string.diag_poll; break;
            default: watch = R.string.diag_unknown;
        }
        text.append(c.getString(R.string.diag_install, when, number(p, "time"), c.getString(cache), c.getString(watch)));
        for (HookReport.Target t : HookReport.Target.values()) {
            text.append(c.getString(R.string.diag_hook, t.name(), c.getString(
                "1".equals(p.getProperty(t.name())) ? R.string.diag_ok : R.string.diag_unknown)));
        }
        return text.toString();
    }
}
