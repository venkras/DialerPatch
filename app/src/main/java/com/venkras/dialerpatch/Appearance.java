package com.venkras.dialerpatch;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.snackbar.Snackbar;

/** Resolve colors before inflation, including menus, dialogs and state lists. */
final class Appearance {

    static final String KEY_MONET = "monet";
    static final String KEY_ACCENT = "accent";
    static final String KEY_THEME = "theme";

    static final String THEME_SYSTEM = "system";
    static final String THEME_LIGHT = "light";
    static final String THEME_DARK = "dark";
    static final String THEME_AMOLED = "amoled";


    static final String DEFAULT_ACCENT = "#6750A4";

    /** Eight seeds that keep a WCAG contrast above 4.5 in both schemes. */
    private static final String[] PRESET_HEX = {
        "#6750A4", // purple
        "#3F51B5", // indigo
        "#0061A4", // blue
        "#006A6A", // teal
        "#2E6B3A", // green
        "#8B5000", // amber
        "#B3261E", // red
        "#984061"  // pink
    };

    private static final int[] PRESET_COLORS = new int[PRESET_HEX.length];
    static {
        for (int i = 0; i < PRESET_HEX.length; i++) {
            PRESET_COLORS[i] = Color.parseColor(PRESET_HEX[i]);
        }
    }

    static int presetColor(int index) {
        return PRESET_COLORS[index];
    }

    private static final int[] THEMES = {
        R.style.Accent0, R.style.Accent1, R.style.Accent2, R.style.Accent3,
        R.style.Accent4, R.style.Accent5, R.style.Accent6, R.style.Accent7
    };

    private Appearance() {}

    static android.content.Context localized(android.content.Context base) {
        LocalSettings.init(base);
        String lang = base.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
            .getString("lang", "en");
        Configuration config = new Configuration();
        config.setLocale("ru".equals(lang) ? new java.util.Locale("ru") : java.util.Locale.ENGLISH);
        return base.createConfigurationContext(config);
    }

    static void applyNightMode(SharedPreferences prefs) {
        AppCompatDelegate.setDefaultNightMode(nightModeFor(
            prefs.getString(KEY_THEME, THEME_SYSTEM)));
    }

    /** The AppCompat night mode a theme maps to. */
    static int nightModeFor(String theme) {
        if (THEME_LIGHT.equals(theme)) {
            return AppCompatDelegate.MODE_NIGHT_NO;
        }
        if (THEME_DARK.equals(theme) || THEME_AMOLED.equals(theme)) {
            return AppCompatDelegate.MODE_NIGHT_YES;
        }
        return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
    }

    static boolean dynamicAvailable() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            && DynamicColors.isDynamicColorAvailable();
    }

    static void applyBeforeContent(Activity activity, SharedPreferences prefs) {
        migrateAccent(prefs);
        boolean monet = dynamicAvailable() && prefs.getBoolean(KEY_MONET, true);
        if (monet) {
            try {
                DynamicColors.applyToActivityIfAvailable(activity);
            } catch (RuntimeException unavailable) {
                monet = false;
            }
        }
        if (!monet) {
            String selected = prefs.getString(KEY_ACCENT, DEFAULT_ACCENT);
            for (int i = 0; i < PRESET_HEX.length; i++) {
                if (PRESET_HEX[i].equalsIgnoreCase(selected)) {
                    activity.getTheme().applyStyle(THEMES[i], true);
                    break;
                }
            }
        }
        if (THEME_AMOLED.equals(prefs.getString(KEY_THEME, THEME_SYSTEM))) {
            activity.getTheme().applyStyle(R.style.Amoled, true);
        }
        Window window = activity.getWindow();
        WindowCompat.setDecorFitsSystemWindows(window, false);
        int surface = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorSurface, Color.BLACK);
        window.setBackgroundDrawable(new ColorDrawable(surface));
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, window.getDecorView());
        boolean light = MaterialColors.isColorLight(surface);
        controller.setAppearanceLightStatusBars(light);
        controller.setAppearanceLightNavigationBars(light);
    }

    static void applyInsets(Activity activity) {
        View content = activity.findViewById(android.R.id.content);
        int left = content.getPaddingLeft(), top = content.getPaddingTop();
        int right = content.getPaddingRight(), bottom = content.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(content, (v, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(left + safe.left, top + safe.top, right + safe.right, bottom + safe.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(content);
    }

    static void message(Activity activity, String message, View anchor) {
        if (activity.isDestroyed() || activity.isFinishing()) return;
        Snackbar bar = Snackbar.make(activity.findViewById(android.R.id.content), message, Snackbar.LENGTH_LONG);
        if (anchor != null && anchor.isShown()) bar.setAnchorView(anchor);
        bar.setTextMaxLines(5);
        bar.show();
    }

    /**
     * Whether a theme would be dark if selected from the current state. Used
     * to predict whether AppCompat will recreate the activity on its own.
     */
    static boolean isDarkFor(String theme) {
        if (THEME_LIGHT.equals(theme)) {
            return false;
        }
        if (THEME_DARK.equals(theme) || THEME_AMOLED.equals(theme)) {
            return true;
        }
        // The activity resources already reflect the delegate override, so use
        // the system resources to know what "follow system" would resolve to.
        int mode = android.content.res.Resources.getSystem()
            .getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    static String signature(SharedPreferences prefs) {
        return (prefs.getBoolean(KEY_MONET, true) ? "1" : "0")
            + "|" + prefs.getString(KEY_ACCENT, DEFAULT_ACCENT)
            + "|" + prefs.getString(KEY_THEME, THEME_SYSTEM)
            + "|" + prefs.getString("lang", "en");
    }

    /**
     * Returns the selected accent and makes sure the stored value belongs to
     * the fixed palette. A color saved by an older build is replaced with the
     * closest preset (squared RGB distance), so nothing invalid can reach the
     * color scheme.
     */
    static int accentColor(SharedPreferences prefs) {
        String saved = prefs.getString(KEY_ACCENT, DEFAULT_ACCENT);
        for (int i = 0; i < PRESET_HEX.length; i++) {
            if (PRESET_HEX[i].equalsIgnoreCase(saved)) return PRESET_COLORS[i];
        }
        Integer parsed = parseHex(saved);
        int color = parsed == null ? PRESET_COLORS[0] : parsed;
        String preset = nearestPreset(color);
        if (!preset.equalsIgnoreCase(saved)) {
            prefs.edit().putString(KEY_ACCENT, preset).apply();
        }
        Integer snapped = parseHex(preset);
        return snapped == null ? color : snapped;
    }

    /** Replaces a legacy custom HEX accent with the closest palette color. */
    static void migrateAccent(SharedPreferences prefs) {
        accentColor(prefs);
    }

    /** Closest of the eight readable presets by squared RGB distance. */
    static String nearestPreset(int color) {
        int r = (color >> 16) & 0xFF;
        int g = (color >> 8) & 0xFF;
        int b = color & 0xFF;
        String best = DEFAULT_ACCENT;
        long bestDistance = Long.MAX_VALUE;
        for (int i = 0; i < PRESET_COLORS.length; i++) {
            int value = PRESET_COLORS[i];
            if (value == color) return PRESET_HEX[i];
            int pr = (value >> 16) & 0xFF;
            int pg = (value >> 8) & 0xFF;
            int pb = value & 0xFF;
            long distance = (long) (r - pr) * (r - pr)
                + (long) (g - pg) * (g - pg)
                + (long) (b - pb) * (b - pb);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = PRESET_HEX[i];
            }
        }
        return best;
    }

    static Integer parseHex(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (!text.startsWith("#")) {
            text = "#" + text;
        }
        if (text.length() != 7 && text.length() != 9) {
            return null;
        }
        try {
            return Color.parseColor(text) | 0xFF000000;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String[] presets() {
        return PRESET_HEX.clone();
    }
}
