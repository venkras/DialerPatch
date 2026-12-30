package com.venkras.dialerpatch;

import java.io.File;
import java.util.Map;

/** Prepare copies first. Only the short swap touches live files. All shell variables are quoted. */
final class RestoreFiles {
    private RestoreFiles() {}

    private static String base(String id) {
        if (!id.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException();
        return "set -e; umask 077; D=" + FileOperations.quote(FileOperations.DIR)
            + "; B=\"$D/.restore-" + id + "\"; N=\"$B/new\"; O=\"$B/old\"; ";
    }

    private static String managed() {
        StringBuilder paths = new StringBuilder("\"$D\"/pad_* \"$D/mode\" \"$D/hide_company_chip\"");
        for (String emoji : LibraryArchive.EMOJI) paths.append(" \"$D/").append(emoji).append(".ogg\"");
        return paths.toString();
    }

    private static String idle() {
        return "test ! -e \"$D/cmd\" || exit 78; if [ -f \"$D/state\" ]; then "
            + "if grep -Eq '^(active|ready)=1$' \"$D/state\"; then exit 78; fi; fi; ";
    }

    static String prepare(String id, File stage, Map<String, Object> values) {
        String[] pad = new File(stage, "pad").list(), sounds = new File(stage, "sounds").list();
        if (pad == null || sounds == null) throw new IllegalStateException();
        int expected = pad.length + sounds.length;
        return FileOperations.directory() + base(id) + idle()
            + "mkdir \"$B\"; mkdir \"$N\" \"$O\"; S=" + FileOperations.quote(stage.getAbsolutePath()) + "; "
            + "count=0; for f in \"$S/pad/\"*; do [ -f \"$f\" ] || continue; "
            + "cp \"$f\" \"$N/pad_${f##*/}\"; count=$((count+1)); done; "
            + "for f in \"$S/sounds/\"*; do [ -f \"$f\" ] || continue; "
            + "cp \"$f\" \"$N/${f##*/}.ogg\"; count=$((count+1)); done; "
            + "test \"$count\" = " + expected + "; "
            + (Boolean.FALSE.equals(values.get("interrupt")) ? "" : "printf 'interrupt\\n' > \"$N/mode\"; ")
            + (Boolean.TRUE.equals(values.get("hide_company_chip")) ? "printf '1\\n' > \"$N/hide_company_chip\"; " : "")
            + "for f in \"$N/\"*; do [ -f \"$f\" ] || continue; test -s \"$f\"; "
            + "chown \"$U\" \"$f\"; chmod 600 \"$f\"; restorecon \"$f\"; "
            + "test \"$(stat -c %u:%g:%a \"$f\")\" = \"$U:600\"; done";
    }

    // Explicit destinations work with both toybox and BusyBox. Refuse collisions
    // and check the result before advancing to the next phase.
    private static String moveTo(String dir, int error) {
        return "t=\"" + dir + "/${f##*/}\"; "
            + "test ! -L \"$f\" && test -f \"$f\" && test ! -e \"$t\" && test ! -L \"$t\" "
            + "&& mv \"$f\" \"$t\" && test -f \"$t\" && test ! -e \"$f\" || exit " + error + "; ";
    }

    static String swap(String id) {
        return base(id) + idle() + "test -d \"$N\" && test -d \"$O\" || exit 80; "
            + "for f in " + managed() + "; do test ! -L \"$f\" || exit 81; [ -e \"$f\" ] || continue; "
            + moveTo("$O", 81) + "done; "
            + "touch \"$B/installing\" || exit 82; for f in \"$N/\"*; do [ -f \"$f\" ] || continue; "
            + moveTo("$D", 83) + "done; exit 0";
    }

    static String rollback(String id) {
        return base(id) + "test -d \"$O\" || exit 84; if [ -f \"$B/installing\" ]; then "
            + "test -d \"$N\" || exit 85; "
            + "for f in " + managed() + "; do [ -f \"$f\" ] || continue; " + moveTo("$N", 85) + "done; "
            + "rm \"$B/installing\" || exit 86; fi; "
            + "for f in \"$O/\"*; do [ -f \"$f\" ] || continue; " + moveTo("$D", 87) + "done; exit 0";
    }

    static String cleanup(String id) {
        return base(id) + "[ -d \"$B\" ] || exit 0; rm -f \"$B/installing\"; "
            + "for d in \"$N\" \"$O\"; do [ -d \"$d\" ] || continue; "
            + "for f in \"$d/\"*; do [ -f \"$f\" ] || continue; rm \"$f\"; done; rmdir \"$d\"; done; rmdir \"$B\"";
    }
}
