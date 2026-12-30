package com.venkras.dialerpatch;

import android.content.Context;
import android.media.MediaPlayer;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Browsing and preview never issue soundpad commands. Only an explicit Add uses FILE_WRITES. */
final class UwupadPanel {
    private static final ExecutorService NETWORK = Executors.newFixedThreadPool(2);
    private final MainActivity activity;
    private final Runnable refresh;
    private final ScrollView page;
    private final LinearLayout list;
    private final EditText query;
    private static final String[] LANGS = {
            "en", "de", "ru", "fr", "es", "pl", "tr", "zh", "ja", "ko", "pt", "it", "uk", "sfx", "other"
    };
    private final Chip newest;
    private final MaterialButton languageButton;
    private final android.content.SharedPreferences filters;
    private String languages;
    private final TextView status;
    private final MaterialButton find;
    private final Results results;
    private androidx.appcompat.app.AlertDialog chooser;
    private MediaPlayer preview;
    private MaterialButton playing;
    private File cached;
    private long cachedId;
    private boolean busy;
    private int generation;
    private Future<?> request;

    public static final class Results extends ViewModel {
        public Results() {}
        UwupadClient.Page data;
        String query;
        boolean newest;
        int number;
    }

    UwupadPanel(MainActivity activity, Runnable refresh) {
        this.activity = activity;
        this.refresh = refresh;
        page = activity.findViewById(R.id.uw_page);
        list = page.findViewById(R.id.uw_list);
        query = page.findViewById(R.id.uw_query);
        status = page.findViewById(R.id.uw_status);
        newest = page.findViewById(R.id.uw_new);
        find = page.findViewById(R.id.uw_find);
        languageButton = page.findViewById(R.id.uw_languages);
        filters = activity.getSharedPreferences("uwupad_filters", Context.MODE_PRIVATE);
        languages = filters.getString("langs", "");
        updateLanguages();
        languageButton.setOnClickListener(v -> chooseLanguages());
        results = new ViewModelProvider(activity).get(Results.class);
        query.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            if (find.isEnabled()) find.performClick();
            return true;
        });
        find.setOnClickListener(v -> {
            if (busy) { cancel(); return; }
            search(query.getText().toString().trim(), newest.isChecked(), 1);
        });
        View.OnClickListener sort = v -> {
            if (find.isEnabled()) search(query.getText().toString().trim(), newest.isChecked(), 1);
        };
        newest.setOnClickListener(sort);
        page.findViewById(R.id.uw_popular).setOnClickListener(sort);
        page.findViewById(R.id.uw_prev).setOnClickListener(v -> navigate(-1));
        page.findViewById(R.id.uw_next).setOnClickListener(v -> navigate(1));
    }

    private void updateLanguages() {
        languageButton.setText(languages.isEmpty() ? activity.getString(R.string.uw_all_languages)
                : activity.getString(R.string.uw_selected_languages,
                        languages.replace(",", ", ").toUpperCase(java.util.Locale.ROOT)));
    }

    private void showChooser(MaterialAlertDialogBuilder builder) {
        if (chooser != null && chooser.isShowing()) return;
        chooser = builder.show();
        chooser.setOnDismissListener(dialog -> {
            if (dialog == chooser) chooser = null;
        });
    }

    void destroy() {
        if (chooser != null) chooser.dismiss();
        chooser = null;
        cancel();
    }

    private void chooseLanguages() {
        List<String> current = java.util.Arrays.asList(languages.split(","));
        boolean[] checked = new boolean[LANGS.length];
        for (int i = 0; i < checked.length; i++) checked[i] = current.contains(LANGS[i]);
        showChooser(new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.uw_languages)
                .setMultiChoiceItems(R.array.uw_language_names, checked,
                        (dialog, index, enabled) -> checked[index] = enabled)
                .setNegativeButton(R.string.cancel, null)
                .setNeutralButton(R.string.uw_all, (dialog, which) -> applyLanguages(""))
                .setPositiveButton(R.string.uw_apply, (dialog, which) -> {
                    List<String> selected = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) if (checked[i]) selected.add(LANGS[i]);
                    applyLanguages(selected.size() == LANGS.length ? "" : String.join(",", selected));
                }));
    }

    private void applyLanguages(String value) {
        if (value.equals(languages)) return;
        languages = value;
        filters.edit().putString("langs", value).apply();
        updateLanguages();
        results.data = null;
        render();
        search(query.getText().toString().trim(), newest.isChecked(), 1);
    }

    void show(boolean visible) {
        page.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) resume();
        else cancel();
    }

    void resume() {
        if (!visible()) return;
        boolean saved = UwupadKey.exists(activity);
        page.findViewById(R.id.uw_about).setVisibility(saved ? View.GONE : View.VISIBLE);
        page.findViewById(R.id.uw_controls).setVisibility(saved ? View.VISIBLE : View.GONE);
        if (!saved) results.data = null;
        render();
    }

    private boolean visible() {
        return page.getVisibility() == View.VISIBLE && !activity.isDestroyed() && !activity.isFinishing();
    }

    private void navigate(int delta) {
        if (!busy && results.data != null) search(results.query, results.newest, results.number + delta);
    }

    private void search(String text, boolean recent, int number) {
        cancel();
        if (results.data != null && (!text.equals(results.query) || recent != results.newest)) {
            results.data = null;
            render();
        }
        query.clearFocus();
        activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
        int token = generation;
        setBusy(true);
        Context app = activity.getApplicationContext();
        String selectedLanguages = languages;
        request = NETWORK.submit(() -> {
            try {
                UwupadClient.Page data = UwupadClient.search(UwupadKey.read(app), text, recent, number, selectedLanguages);
                activity.runOnUiThread(() -> {
                    if (token != generation || !visible()) return;
                    results.query = text;
                    results.newest = recent;
                    results.number = number;
                    results.data = data;
                    setBusy(false);
                    render();
                    page.post(() -> page.scrollTo(0, 0));
                });
            } catch (Exception problem) { failed(token, problem); }
        });
    }

    private void render() {
        list.removeAllViews();
        UwupadClient.Page data = results.data;
        page.findViewById(R.id.uw_prev).setVisibility(data != null && results.number > 1 ? View.VISIBLE : View.GONE);
        page.findViewById(R.id.uw_next).setVisibility(data != null && data.more ? View.VISIBLE : View.GONE);
        if (data == null) { status.setText(R.string.uw_hint); return; }
        status.setText(data.sounds.isEmpty() ? activity.getString(R.string.uw_empty)
                : data.pages > 0 ? activity.getString(R.string.uw_pages, results.number, data.pages)
                : activity.getString(R.string.uw_results, results.number));
        for (UwupadClient.Sound sound : data.sounds) {
            View row = activity.getLayoutInflater().inflate(R.layout.item_uwupad, list, false);
            ((TextView) row.findViewById(R.id.uw_name)).setText(sound.title);
            TextView tags = row.findViewById(R.id.uw_tags);
            if (!sound.tags.isEmpty()) {
                tags.setVisibility(View.VISIBLE);
                tags.setText(sound.tags);
                tags.setOnClickListener(v -> tags.setMaxLines(tags.getMaxLines() == 2 ? Integer.MAX_VALUE : 2));
            }
            TextView time = row.findViewById(R.id.uw_duration);
            List<String> info = new ArrayList<>();
            if (sound.seconds > 0) info.add(activity.getString(R.string.uw_duration, sound.seconds));
            if (sound.loud) info.add(activity.getString(R.string.uw_loud));
            if (sound.explicit) info.add(activity.getString(R.string.uw_explicit));
            boolean supported = sound.seconds <= UwupadClient.MAX_SECONDS;
            if (!supported) info.add(activity.getString(R.string.uw_long, UwupadClient.MAX_SECONDS));
            time.setText(android.text.TextUtils.join(" · ", info));
            if (info.isEmpty()) time.setVisibility(View.GONE);
            MaterialButton play = row.findViewById(R.id.uw_play);
            play.setContentDescription(activity.getString(R.string.uw_listen, sound.title));
            play.setOnClickListener(v -> {
                if (busy) return;
                if (playing == play) stop();
                else fetch(sound, play, null);
            });
            View add = row.findViewById(R.id.uw_add);
            play.setEnabled(supported);
            add.setEnabled(supported);
            add.setContentDescription(activity.getString(R.string.uw_add_sound, sound.title));
            add.setOnClickListener(v -> { if (!busy) choose(sound); });
            list.addView(row);
        }
    }

    private void choose(UwupadClient.Sound sound) {
        stop();
        PadCategories categories = new PadCategories(activity.getSharedPreferences("settings", 0));
        List<String> groups = new ArrayList<>(categories.ids(Collator.getInstance()));
        groups.add(0, PadCategories.UNASSIGNED);
        String[] names = new String[groups.size()];
        names[0] = activity.getString(R.string.category_none);
        for (int i = 1; i < names.length; i++) names[i] = categories.title(groups.get(i));
        int[] selected = {0};
        showChooser(new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.uw_add_sound, sound.title))
                .setSingleChoiceItems(names, 0, (dialog, index) -> selected[0] = index)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.uw_add, (dialog, which) -> fetch(sound, null, groups.get(selected[0]))));
    }

    private void fetch(UwupadClient.Sound sound, MaterialButton play, String group) {
        stop();
        if (cached != null && cachedId == sound.id && cached.isFile()) {
            use(sound, play, group);
            return;
        }
        cancel();
        setBusy(true);
        int token = generation;
        Context app = activity.getApplicationContext();
        request = NETWORK.submit(() -> {
            try {
                File wav = UwupadImport.fetch(app, sound);
                activity.runOnUiThread(() -> {
                    if (token != generation || !visible()) { wav.delete(); return; }
                    cached = wav;
                    cachedId = sound.id;
                    setBusy(false);
                    use(sound, play, group);
                });
            } catch (Exception problem) { failed(token, problem); }
        });
    }

    private void use(UwupadClient.Sound sound, MaterialButton play, String group) {
        if (group != null) {
            File wav = cached;
            cached = null;
            Context app = activity.getApplicationContext();
            setBusy(true);
            find.setText(R.string.uw_working);
            find.setEnabled(false);
            newest.setEnabled(false);
            languageButton.setEnabled(false);
            page.findViewById(R.id.uw_popular).setEnabled(false);
            MainActivity.FILE_WRITES.execute(() -> {
                int message = UwupadImport.save(app, wav, sound, group);
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed() || activity.isFinishing()) return;
                    find.setEnabled(true);
                    newest.setEnabled(true);
                    languageButton.setEnabled(true);
                    page.findViewById(R.id.uw_popular).setEnabled(true);
                    setBusy(false);
                    if (message == R.string.uw_added) refresh.run();
                    Appearance.message(activity, activity.getString(message), null);
                });
            });
            return;
        }
        try {
            preview = new MediaPlayer();
            playing = play;
            play.setTag(R.id.uw_play, play.getContentDescription());
            play.setIconResource(R.drawable.ic_stop);
            play.setContentDescription(activity.getString(R.string.stop_preview));
            preview.setDataSource(cached.getAbsolutePath());
            preview.setOnPreparedListener(mp -> {
                if (preview == mp && visible()) {
                    try { mp.start(); } catch (IllegalStateException error) { playFailed(); }
                }
            });
            preview.setOnCompletionListener(mp -> { if (preview == mp) stop(); });
            preview.setOnErrorListener((mp, what, extra) -> {
                if (preview == mp) playFailed();
                return true;
            });
            preview.prepareAsync();
        } catch (Exception error) { playFailed(); }
    }

    private void playFailed() {
        cancel();
        Appearance.message(activity, activity.getString(R.string.play_failed), null);
    }

    private void stop() {
        MediaPlayer old = preview;
        preview = null;
        if (old != null) old.release();
        if (playing != null) {
            playing.setIconResource(R.drawable.ic_play);
            playing.setContentDescription((CharSequence) playing.getTag(R.id.uw_play));
            playing = null;
        }
    }

    void cancel() {
        generation++;
        if (request != null) request.cancel(true);
        request = null;
        stop();
        if (cached != null) cached.delete();
        cached = null;
        if (find.isEnabled()) setBusy(false);
    }

    private void setBusy(boolean value) {
        busy = value;
        find.setText(value ? R.string.cancel : R.string.uw_find);
        page.findViewById(R.id.uw_progress).setVisibility(value ? View.VISIBLE : View.GONE);
    }

    private void failed(int token, Exception error) {
        int message = error instanceof UwupadClient.Failure
                ? ((UwupadClient.Failure) error).message : R.string.uw_network;
        activity.runOnUiThread(() -> {
            if (token != generation || !visible()) return;
            setBusy(false);
            Appearance.message(activity, activity.getString(message), null);
        });
    }
}
