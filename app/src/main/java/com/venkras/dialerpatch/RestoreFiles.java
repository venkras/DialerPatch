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
        return "test ! -e \"$D/cmd\"; if [ -f \"$D/state\" ]; then "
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

    static String swap(String id) {
        return base(id) + idle() + "test -d \"$N\"; test -d \"$O\"; "
            + "for f in " + managed() + "; do test ! -L \"$f\"; [ -e \"$f\" ] || continue; "
            + "test -f \"$f\"; mv \"$f\" \"$O/\"; done; "
            + "touch \"$B/installing\"; for f in \"$N/\"*; do [ -f \"$f\" ] || continue; "
            + "mv \"$f\" \"$D/\"; done";
    }

    static String rollback(String id) {
        return base(id) + "test -d \"$O\"; if [ -f \"$B/installing\" ]; then "
            + "for f in " + managed() + "; do [ -f \"$f\" ] || continue; mv \"$f\" \"$N/\"; done; "
            + "rm \"$B/installing\"; fi; for f in \"$O/\"*; do [ -f \"$f\" ] || continue; mv \"$f\" \"$D/\"; done";
    }

    static String cleanup(String id) {
        return base(id) + "[ -d \"$B\" ] || exit 0; rm -f \"$B/installing\"; "
            + "for d in \"$N\" \"$O\"; do [ -d \"$d\" ] || continue; "
            + "for f in \"$d/\"*; do [ -f \"$f\" ] || continue; rm \"$f\"; done; rmdir \"$d\"; done; rmdir \"$B\"";
    }
}
