package com.venkras.dialerpatch;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SettingsActivity extends AppCompatActivity {

    private static final String GITHUB_URL = "https://github.com/venkras/DialerPatch";
    private static final String RELEASES_API =
        "https://api.github.com/repos/venkras/DialerPatch/releases/latest";

    private SharedPreferences prefs;
    private boolean initializing = true;
    private boolean checkingUpdates;
    private boolean suppressSwitch;
    private volatile String workingSu;
    private String appearanceSignature;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Appearance.localized(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        Appearance.applyNightMode(prefs);
        super.onCreate(savedInstanceState);
        Appearance.applyBeforeContent(this, prefs);
        setContentView(R.layout.activity_settings);
        Appearance.applyInsets(this);
        appearanceSignature = Appearance.signature(prefs);

        com.google.android.material.appbar.MaterialToolbar toolbar = findViewById(R.id.settings_toolbar);
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        toolbar.setNavigationContentDescription(getString(R.string.back));
        findViewById(R.id.about_github).setOnClickListener(v -> openUrl(GITHUB_URL));
        findViewById(R.id.check_updates).setOnClickListener(v -> checkUpdates());

        setupLanguage();
        setupAppearance();
        setupSwitches();
        // A write from a previous screen may still be queued during recreation.
        InterruptMode.WRITES.execute(() -> runOnUiThread(() -> {
            if (!live()) return;
            suppressSwitch = true;
            MaterialSwitch mode = findViewById(R.id.interrupt_switch);
            MaterialSwitch chip = findViewById(R.id.business_chip_switch);
            if (mode.isEnabled()) mode.setChecked(prefs.getBoolean(InterruptMode.PREFS_KEY, true));
            if (chip.isEnabled()) chip.setChecked(prefs.getBoolean(InterruptMode.CHIP, false));
            suppressSwitch = false;
        }));
        renderLabels();
        bindRow(R.id.monet_switch, R.id.monet_title);
        bindRow(R.id.interrupt_switch, R.id.interrupt_title);
        bindRow(R.id.local_switch, R.id.local_title);
        bindRow(R.id.business_chip_switch, R.id.business_chip_title);
        initializing = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        String signature = Appearance.signature(prefs);
        if (appearanceSignature != null && !appearanceSignature.equals(signature)) {
            recreate();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private boolean isRu() {
        return "ru".equals(prefs.getString("lang", "en"));
    }

    private void notifyUser(String msg) {
        Appearance.message(this, msg, null);
    }

    private void bindRow(int switchId, int labelId) {
        MaterialSwitch toggle = findViewById(switchId);
        TextView label = findViewById(labelId);
        label.setLabelFor(switchId);
        toggle.setSaveEnabled(false);
        View row = (View) toggle.getParent();
        row.setOnClickListener(v -> {
            if (toggle.isEnabled()) toggle.performClick();
        });
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private void setupLanguage() {
        MaterialButtonToggleGroup group = findViewById(R.id.lang_group);
        Configuration config = getResources().getConfiguration();
        if (config.screenWidthDp < 360 && config.fontScale > 1.1f) {
            group.setOrientation(LinearLayout.VERTICAL);
            for (int i = 0; i < group.getChildCount(); i++) {
                group.getChildAt(i).setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }
        }
        group.check(isRu() ? R.id.lang_ru : R.id.lang_en);
        group.addOnButtonCheckedListener((g, checkedId, isChecked) -> {
            if (!isChecked || initializing) {
                return;
            }
            String lang = checkedId == R.id.lang_ru ? "ru" : "en";
            if (!lang.equals(prefs.getString("lang", "en"))) {
                prefs.edit().putString("lang", lang).apply();
                recreate();
            }
        });
    }

    private void setupAppearance() {
        View monetRow = findViewById(R.id.monet_row);
        boolean monetAvailable = Appearance.dynamicAvailable();
        monetRow.setVisibility(monetAvailable ? View.VISIBLE : View.GONE);

        MaterialSwitch monet = findViewById(R.id.monet_switch);
        monet.setChecked(prefs.getBoolean(Appearance.KEY_MONET, true));
        monet.setOnCheckedChangeListener((b, on) -> {
            if (initializing) {
                return;
            }
            if (prefs.getBoolean(Appearance.KEY_MONET, true) != on) {
                prefs.edit().putBoolean(Appearance.KEY_MONET, on).apply();
                recreate();
            }
        });

        setupAccent();
        setupThemeGroup();
        updateAccentVisibility();
    }

    private void setupAccent() {
        GridLayout presets = findViewById(R.id.accent_presets);
        presets.removeAllViews();
        String selected = Appearance.nearestPreset(Appearance.accentColor(prefs));

        View root = findViewById(android.R.id.content);
        int onSurface = MaterialColors.getColor(root,
            com.google.android.material.R.attr.colorOnSurface, Color.BLACK);
        int outline = MaterialColors.getColor(root,
            com.google.android.material.R.attr.colorOutlineVariant, Color.GRAY);

        String[] names = {getString(R.string.purple), getString(R.string.indigo),
            getString(R.string.blue), getString(R.string.teal), getString(R.string.green),
            getString(R.string.amber), getString(R.string.red), getString(R.string.pink)};
        presets.setColumnCount(getResources().getConfiguration().screenWidthDp < 304 ? 2 : 4);
        int index = 0;
        for (String hex : Appearance.presets()) {
            android.widget.ImageView swatch = new android.widget.ImageView(this);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED, 1, 1f),
                GridLayout.spec(GridLayout.UNDEFINED, 1, 1f));
            lp.width = dp(48);
            lp.height = dp(48);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            lp.setGravity(Gravity.CENTER);
            swatch.setLayoutParams(lp);
            swatch.setContentDescription(names[index++]);
            swatch.setFocusable(true);
            boolean isSelected = hex.equalsIgnoreCase(selected);
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.OVAL);
            shape.setColor(Color.parseColor(hex));
            shape.setStroke(dp(isSelected ? 3 : 1), isSelected ? onSurface : outline);
            swatch.setBackground(shape);
            swatch.setSelected(isSelected);
            if (isSelected) swatch.setImageResource(R.drawable.ic_check);
            swatch.setOnClickListener(v -> applyAccent(hex));
            presets.addView(swatch);
        }
    }

    private void applyAccent(String hex) {
        String saved = prefs.getString(Appearance.KEY_ACCENT, Appearance.DEFAULT_ACCENT);
        if (hex.equalsIgnoreCase(saved)) {
            return;
        }
        prefs.edit().putString(Appearance.KEY_ACCENT, hex).apply();
        recreate();
    }

    private void setupThemeGroup() {
        MaterialButtonToggleGroup group = findViewById(R.id.theme_group);
        group.setOrientation(LinearLayout.VERTICAL);
        String mode = prefs.getString(Appearance.KEY_THEME, Appearance.THEME_SYSTEM);
        int checked = Appearance.THEME_DARK.equals(mode) ? R.id.theme_dark
            : Appearance.THEME_LIGHT.equals(mode) ? R.id.theme_light
            : Appearance.THEME_AMOLED.equals(mode) ? R.id.theme_amoled
            : R.id.theme_system;
        group.check(checked);
        group.addOnButtonCheckedListener((g, checkedId, isChecked) -> {
            if (!isChecked || initializing) {
                return;
            }
            String value = checkedId == R.id.theme_dark ? Appearance.THEME_DARK
                : checkedId == R.id.theme_light ? Appearance.THEME_LIGHT
                : checkedId == R.id.theme_amoled ? Appearance.THEME_AMOLED
                : Appearance.THEME_SYSTEM;
            String previous = prefs.getString(
                Appearance.KEY_THEME, Appearance.THEME_SYSTEM);
            if (!value.equals(previous)) {
                boolean wasDark = Appearance.isDarkFor(previous);
                boolean nowDark = Appearance.isDarkFor(value);
                prefs.edit().putString(Appearance.KEY_THEME, value).apply();
                Appearance.applyNightMode(prefs);
                // When the day/night mode really changes AppCompat recreates
                // the activity itself. Dark -> AMOLED (and any other change
                // that keeps light/dark) needs an explicit recreate.
                if (wasDark == nowDark) {
                    recreate();
                }
            }
        });
    }

    private void updateAccentVisibility() {
        boolean show = !Appearance.dynamicAvailable()
            || !prefs.getBoolean(Appearance.KEY_MONET, true);
        findViewById(R.id.accent_block).setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void setupSwitches() {
        MaterialSwitch interrupt = findViewById(R.id.interrupt_switch);
        interrupt.setChecked(prefs.getBoolean(InterruptMode.PREFS_KEY, true));
        interrupt.setOnCheckedChangeListener((b, on) -> {
            if (!suppressSwitch) {
                saveSwitch(interrupt, InterruptMode.PREFS_KEY, on);
            }
        });

        MaterialSwitch local = findViewById(R.id.local_switch);
        local.setChecked(prefs.getBoolean("pad_local", false));
        local.setOnCheckedChangeListener((b, on) ->
            prefs.edit().putBoolean("pad_local", on).apply());

        MaterialSwitch business = findViewById(R.id.business_chip_switch);
        business.setChecked(prefs.getBoolean("hide_company_chip", false));
        business.setOnCheckedChangeListener((b, on) -> {
            if (!suppressSwitch) {
                saveSwitch(business, InterruptMode.CHIP, on);
            }
        });
    }

    private void renderLabels() {
        ((com.google.android.material.appbar.MaterialToolbar) findViewById(R.id.settings_toolbar)).setTitle(getString(R.string.settings));

        ((TextView) findViewById(R.id.language_title)).setText(getString(R.string.language));

        ((TextView) findViewById(R.id.appearance_title)).setText(
            getString(R.string.appearance));

        ((TextView) findViewById(R.id.monet_title)).setText(
            getString(R.string.monet_label));
        ((TextView) findViewById(R.id.monet_summary)).setText(
            getString(R.string.monet_summary));

        ((TextView) findViewById(R.id.accent_title)).setText(
            getString(R.string.accent_color));
        ((TextView) findViewById(R.id.accent_summary)).setText(
            getString(R.string.accent_summary));

        ((TextView) findViewById(R.id.theme_title)).setText(getString(R.string.theme));
        ((MaterialButton) findViewById(R.id.theme_system)).setText(getString(R.string.system));
        ((MaterialButton) findViewById(R.id.theme_light)).setText(getString(R.string.light));
        ((MaterialButton) findViewById(R.id.theme_dark)).setText(getString(R.string.dark));
        ((MaterialButton) findViewById(R.id.theme_amoled)).setText(R.string.amoled);

        ((TextView) findViewById(R.id.behavior_title)).setText(getString(R.string.behavior));

        ((TextView) findViewById(R.id.interrupt_title)).setText(
            getString(R.string.interrupt_previous_sound));
        ((TextView) findViewById(R.id.interrupt_summary)).setText(
            getString(R.string.interrupt_summary));

        ((TextView) findViewById(R.id.local_title)).setText(
            getString(R.string.mirror_audio));
        ((TextView) findViewById(R.id.local_summary)).setText(
            getString(R.string.mirror_summary));

        ((TextView) findViewById(R.id.business_chip_title)).setText(
            getString(R.string.company_toggle));
        ((TextView) findViewById(R.id.business_chip_summary)).setText(
            getString(R.string.company_summary));

        ((TextView) findViewById(R.id.about_title)).setText(getString(R.string.about));

        String versionName = versionName();
        long versionCode = versionCode();
        ((TextView) findViewById(R.id.about_version)).setText(
            getString(R.string.version_label, versionName, versionCode));
        ((TextView) findViewById(R.id.about_github)).setText(
            R.string.github);

        MaterialButton check = findViewById(R.id.check_updates);
        if (!checkingUpdates) {
            check.setText(getString(R.string.check_for_updates));
        }
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private long versionCode() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return info.getLongVersionCode();
            }
            return info.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    private void saveSwitch(MaterialSwitch view, String key, boolean on) {
        view.setEnabled(false);
        InterruptMode.WRITES.execute(() -> {
            boolean mode = InterruptMode.PREFS_KEY.equals(key);
            String error = runSu(FileOperations.setting(mode ? InterruptMode.FILE_NAME : InterruptMode.CHIP,
                mode ? InterruptMode.FILE_VALUE : "1", on));
            if (error == null) prefs.edit().putBoolean(key, on).apply();
            runOnUiThread(() -> {
                if (!live()) return;
                suppressSwitch = true;
                view.setChecked(prefs.getBoolean(key, mode));
                suppressSwitch = false;
                view.setEnabled(true);
                if (error != null) showError(error);
            });
        });
    }

    private boolean live() {
        return !isFinishing() && !isDestroyed();
    }

    private static final class SuResult {
        final String output;
        final String error;

        SuResult(String output, String error) {
            this.output = output;
            this.error = error;
        }
    }

    private SuResult execSu(String cmd) {
        String[] candidates = {
            workingSu, "/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su", "su"
        };
        if (android.os.Process.myUid() / 100000 != 0) {
            return new SuResult("", getString(R.string.profile_error));
        }
        for (String c : new java.util.LinkedHashSet<>(java.util.Arrays.asList(candidates))) {
            if (c == null) continue;
            Process process;
            try {
                process = new ProcessBuilder(c, "-c", FileOperations.wrap(cmd))
                    .redirectErrorStream(true).start();
            } catch (java.io.IOException missing) {
                continue;
            } catch (SecurityException denied) {
                return new SuResult("", getString(R.string.permission_denied));
            }
            try {
                String output = FileOperations.output(process, 15000);
                int code = process.exitValue();
                if (code == FileOperations.CONTEXT_ERROR) return new SuResult("", getString(R.string.context_error));
                if (code == 0) {
                    workingSu = c;
                    return new SuResult(output, null);
                }
                return new SuResult("", getString(R.string.su_exit, code));
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                return new SuResult("", getString(R.string.su_error, e.getClass().getSimpleName()));
            }
        }
        return new SuResult("", getString(R.string.no_su));
    }

    private String runSu(String cmd) {
        return execSu(cmd).error;
    }

    private void showError(String err) {
        new MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.failed))
            .setMessage(err)
            .setPositiveButton(android.R.string.ok, null)
            .show();
    }

    private void checkUpdates() {
        if (checkingUpdates) {
            return;
        }
        checkingUpdates = true;
        MaterialButton button = findViewById(R.id.check_updates);
        button.setEnabled(false);
        button.setText(getString(R.string.checking));

        new Thread(() -> {
            String tag = null;
            String releaseUrl = GITHUB_URL + "/releases/latest";
            String error = null;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(RELEASES_API).openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(15000);
                connection.setRequestProperty("Accept", "application/vnd.github+json");
                connection.setRequestProperty("User-Agent", "DialerPatch");
                int code = connection.getResponseCode();
                InputStream stream = code >= 200 && code < 300
                    ? connection.getInputStream() : connection.getErrorStream();
                String body = readAll(stream);
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                JSONObject json = new JSONObject(body);
                tag = json.optString("tag_name", "").trim();
                String html = json.optString("html_url", "").trim();
                if (!html.isEmpty()) {
                    releaseUrl = html;
                }
                if (tag.isEmpty()) {
                    throw new IOException(getString(R.string.no_tag));
                }
            } catch (Exception e) {
                error = e.getMessage();
                if (error == null || error.isEmpty()) {
                    error = e.getClass().getSimpleName();
                }
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }

            final String foundTag = tag;
            final String foundUrl = releaseUrl;
            final String failure = error;
            runOnUiThread(() -> {
                if (!live()) {
                    android.util.Log.d("DialerPatchApp", "late update result ignored");
                    return;
                }
                checkingUpdates = false;
                MaterialButton check = findViewById(R.id.check_updates);
                check.setEnabled(true);
                check.setText(getString(R.string.check_for_updates));
                if (failure != null) {
                    showUpdateError(failure);
                } else if (compareVersions(foundTag, versionName()) > 0) {
                    showNewVersion(foundTag, foundUrl);
                } else {
                    showLatestVersion(versionName());
                }
            });
        }, "update-check").start();
    }

    private static String readAll(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream))) {
            String line;
            while ((line = reader.readLine()) != null) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    private void showNewVersion(String version, String url) {
        new MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.update_available))
            .setMessage(getString(R.string.new_version, version))
            .setPositiveButton(getString(R.string.open_release_page),
                (d, w) -> openUrl(url))
            .setNegativeButton(getString(R.string.later), null)
            .show();
    }

    private void showLatestVersion(String current) {
        new MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.no_updates))
            .setMessage(getString(R.string.latest_version, current))
            .setPositiveButton(android.R.string.ok, null)
            .show();
    }

    private void showUpdateError(String error) {
        new MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.update_check_failed))
            .setMessage(error)
            .setPositiveButton(android.R.string.ok, null)
            .show();
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            notifyUser(getString(R.string.link_failed));
        }
    }

    /**
     * Compares the numeric parts of two version strings. Leading v/V is
     * ignored, so "v2.2.2" is newer than "2.2.1".
     */
    static int compareVersions(String left, String right) {
        int[] a = numericParts(left);
        int[] b = numericParts(right);
        int count = Math.max(a.length, b.length);
        for (int i = 0; i < count; i++) {
            int av = i < a.length ? a[i] : 0;
            int bv = i < b.length ? b[i] : 0;
            if (av != bv) {
                return av < bv ? -1 : 1;
            }
        }
        return 0;
    }

    private static int[] numericParts(String value) {
        if (value == null) {
            return new int[0];
        }
        String text = value.trim();
        while (!text.isEmpty() && (text.charAt(0) == 'v' || text.charAt(0) == 'V')) {
            text = text.substring(1).trim();
        }
        List<Integer> numbers = new ArrayList<>();
        Matcher matcher = Pattern.compile("\\d+").matcher(text);
        while (matcher.find()) {
            try {
                numbers.add(Integer.parseInt(matcher.group()));
            } catch (NumberFormatException ignored) {
            }
        }
        int[] result = new int[numbers.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = numbers.get(i);
        }
        return result;
    }
}
