package com.venkras.dialerpatch;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Local library metadata. Category names never become paths or commands. */
final class PadCategories {
    private static final String TITLE = "pad_group_title_";
    private static final String MEMBER = "pad_group_file_";
    static final String UNASSIGNED = "";
    private final SharedPreferences prefs;

    PadCategories(SharedPreferences prefs) { this.prefs = prefs; }

    List<String> ids(java.text.Collator collator) {
        List<String> ids = new ArrayList<>();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(TITLE)) ids.add(key.substring(TITLE.length()));
        }
        ids.sort((a, b) -> collator.compare(title(a), title(b)));
        return ids;
    }

    String title(String id) { return prefs.getString(TITLE + id, ""); }

    boolean exists(String id) {
        return id != null && (id.isEmpty() || prefs.contains(TITLE + id));
    }

    boolean matches(String file, String filter) {
        if (filter == null) return true;
        String id = prefs.getString(MEMBER + file, UNASSIGNED);
        return filter.equals(exists(id) ? id : UNASSIGNED);
    }

    String save(String id, String name) {
        name = name.trim();
        if (name.isEmpty() || (id != null && (id.isEmpty() || !exists(id)))) return null;
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            String key = entry.getKey();
            if (key.startsWith(TITLE) && !key.equals(TITLE + id)
                    && name.equalsIgnoreCase(String.valueOf(entry.getValue()))) return null;
        }
        if (id == null) id = UUID.randomUUID().toString();
        prefs.edit().putString(TITLE + id, name).apply();
        return id;
    }

    void delete(String id) {
        if (!exists(id) || id.isEmpty()) return;
        SharedPreferences.Editor change = prefs.edit().remove(TITLE + id);
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (entry.getKey().startsWith(MEMBER) && id.equals(entry.getValue())) {
                change.remove(entry.getKey());
            }
        }
        change.apply();
    }

    void assign(Iterable<String> files, String id) {
        if (!exists(id)) return;
        SharedPreferences.Editor change = prefs.edit();
        for (String file : files) {
            if (id.isEmpty()) change.remove(MEMBER + file);
            else change.putString(MEMBER + file, id);
        }
        change.apply();
    }

    void copyGroup(SharedPreferences.Editor change, String source, String dest) {
        String id = prefs.getString(MEMBER + source, null);
        if (exists(id)) change.putString(MEMBER + dest, id);
    }

    void onFileEdited(SharedPreferences.Editor change, String file, String newName) {
        String id = prefs.getString(MEMBER + file, null);
        change.remove(MEMBER + file);
        if (newName != null && exists(id)) change.putString(MEMBER + newName, id);
    }
}
