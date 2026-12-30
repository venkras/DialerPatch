package com.venkras.dialerpatch;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** GitHub release tags. Build metadata never affects update precedence. */
final class ReleaseVersion {
    private static final Pattern TAG = Pattern.compile(
        "[vV]?([0-9]+(?:[.][0-9]+)*)(?:-([0-9A-Za-z-]+(?:[.][0-9A-Za-z-]+)*))?"
        + "(?:[+][0-9A-Za-z-]+(?:[.][0-9A-Za-z-]+)*)?");
    private static final Pattern NUMBER = Pattern.compile("[0-9]+");

    private ReleaseVersion() {}

    static boolean valid(String tag) {
        return tag != null && tag.length() <= 128 && TAG.matcher(tag.trim()).matches();
    }

    private static int numeric(String left, String right) {
        return new java.math.BigInteger(left).compareTo(new java.math.BigInteger(right));
    }

    static int compare(String left, String right) {
        if (!valid(left) || !valid(right)) return 0;
        Matcher a = TAG.matcher(left.trim()), b = TAG.matcher(right.trim());
        if (!a.matches() || !b.matches()) return 0;
        String[] x = a.group(1).split("[.]"), y = b.group(1).split("[.]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int diff = numeric(i < x.length ? x[i] : "0", i < y.length ? y[i] : "0");
            if (diff != 0) return diff;
        }
        String pre = a.group(2), other = b.group(2);
        if (pre == null || other == null) return Boolean.compare(pre == null, other == null);
        x = pre.split("[.]");
        y = other.split("[.]");
        for (int i = 0; i < Math.min(x.length, y.length); i++) {
            boolean nx = NUMBER.matcher(x[i]).matches(), ny = NUMBER.matcher(y[i]).matches();
            if (nx != ny) return nx ? -1 : 1;
            int diff = nx ? numeric(x[i], y[i]) : x[i].compareTo(y[i]);
            if (diff != 0) return diff;
        }
        return Integer.compare(x.length, y.length);
    }
}
