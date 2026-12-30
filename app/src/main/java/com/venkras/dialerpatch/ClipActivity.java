package com.venkras.dialerpatch;

import android.content.Context;
import android.content.res.Configuration;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ClipActivity extends AppCompatActivity {
    static final String FILE = "file", LABEL = "label";
    private static final int LOADING = 0, READY = 1, SAVING = 2, SAVED = 3;
    private static final ExecutorService DECODER = Executors.newSingleThreadExecutor();
    private final Handler clock = new Handler(Looper.getMainLooper());
    private Session session;
    private WaveformView wave;
    private MaterialButton play, from, to, position;
    private TextView duration;
    private MediaPlayer player;
    private WaveClip openClip;
    private boolean prepared, playing, moving;
    private String label;

    public static final class Session extends ViewModel {
        final MutableLiveData<Integer> state = new MutableLiveData<>(LOADING);
        private File source, pcm;
        private long modified, size;
        private WavFile.Info info;
        private int[] peaks;
        private long start, end, cursor;
        private java.util.concurrent.Future<?> task;

        void load(File root, File cache, String name, Bundle saved) {
            if (task != null) return;
            long a = saved == null ? 0 : saved.getLong("a");
            long b = saved == null ? 0 : saved.getLong("b");
            long pos = saved == null ? 0 : saved.getLong("pos");
            task = DECODER.submit(() -> {
                try {
                    if (!FileOperations.padName(name)) throw new IOException();
                    source = new File(new File(root, "pad"), name);
                    if (!source.isFile() || Files.isSymbolicLink(source.toPath())) throw new IOException();
                    modified = source.lastModified();
                    size = source.length();
                    pcm = source;
                    info = WavFile.read(pcm);
                    if (info == null) {
                        pcm = File.createTempFile("clip-", ".wav", cache);
                        WavConvert.convertToWav(source, pcm, true);
                        info = WavFile.read(pcm);
                    }
                    if (info == null || info.durationMs() < 1 || info.durationMs() > Integer.MAX_VALUE)
                        throw new IOException();
                    peaks = WaveClip.peaks(pcm, info);
                    end = info.durationMs();
                    if (a >= 0 && b > a && b <= end) {
                        start = a;
                        end = b;
                        cursor = Math.max(a, Math.min(pos, b));
                    }
                    state.postValue(READY);
                } catch (Exception error) { state.postValue(R.string.clip_failed); }
            });
        }

        void save(Context app, String copyLabel) {
            if (state.getValue() != READY) return;
            long a = start, b = end;
            state.setValue(SAVING);
            MainActivity.FILE_WRITES.execute(() -> {
                int result = ClipStore.save(app, source, pcm, info, a, b, size, modified, copyLabel);
                state.postValue(result == 0 ? SAVED : result);
            });
        }

        @Override protected void onCleared() {
            if (task != null) task.cancel(true);
            DECODER.execute(() -> {
                if (pcm != null && !pcm.equals(source)) {
                    File temp = pcm;
                    MainActivity.FILE_WRITES.execute(temp::delete);
                }
            });
        }
    }

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(Appearance.localized(base));
    }

    @Override protected void onCreate(Bundle saved) {
        Appearance.applyNightMode(getSharedPreferences("settings", 0));
        super.onCreate(saved);
        Appearance.applyBeforeContent(this, getSharedPreferences("settings", 0));
        setContentView(R.layout.activity_clip);
        Appearance.applyInsets(this);
        label = getIntent().getStringExtra(LABEL);
        ((TextView) findViewById(R.id.clip_name)).setText(label);
        MaterialToolbar toolbar = findViewById(R.id.clip_toolbar);
        toolbar.setNavigationContentDescription(R.string.back);
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        session = new ViewModelProvider(this).get(Session.class);
        wave = findViewById(R.id.wave);
        play = findViewById(R.id.clip_play);
        from = findViewById(R.id.clip_start);
        to = findViewById(R.id.clip_end);
        position = findViewById(R.id.clip_position);
        duration = findViewById(R.id.clip_duration);
        Configuration config = getResources().getConfiguration();
        if (config.screenWidthDp < 360 || config.fontScale > 1.15f) {
            LinearLayout edges = findViewById(R.id.clip_edges);
            edges.setOrientation(LinearLayout.VERTICAL);
            for (MaterialButton button : new MaterialButton[]{from, to})
                button.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        }
        from.setOnClickListener(v -> timeDialog(1));
        to.setOnClickListener(v -> timeDialog(2));
        position.setOnClickListener(v -> timeDialog(3));
        play.setOnClickListener(v -> toggle());
        findViewById(R.id.clip_stop).setOnClickListener(v -> {
            release();
            session.cursor = session.start;
            render(true);
        });
        findViewById(R.id.clip_more).setOnClickListener(v -> wave.zoom(.5));
        findViewById(R.id.clip_less).setOnClickListener(v -> wave.zoom(2));
        findViewById(R.id.clip_reset).setOnClickListener(v -> {
            release();
            session.start = session.cursor = 0;
            session.end = session.info.durationMs();
            wave.zoom(256);
            render(false);
        });
        findViewById(R.id.clip_copy).setOnClickListener(v -> copyDialog());
        findViewById(R.id.clip_replace).setOnClickListener(v -> {
            release();
            new MaterialAlertDialogBuilder(this).setTitle(R.string.clip_replace)
                .setMessage(getString(R.string.clip_confirm, time(session.end - session.start)))
                .setPositiveButton(R.string.clip_replace, (d, w) -> session.save(getApplicationContext(), null))
                .setNegativeButton(R.string.cancel, null).show();
        });
        OnBackPressedCallback saving = new OnBackPressedCallback(false) {
            @Override public void handleOnBackPressed() {
                Appearance.message(ClipActivity.this, getString(R.string.pad_working), null);
            }
        };
        getOnBackPressedDispatcher().addCallback(this, saving);
        session.state.observe(this, state -> {
            saving.setEnabled(state == SAVING);
            if (state == SAVED) {
                setResult(RESULT_OK);
                finish();
            } else if (state == READY) {
                findViewById(R.id.clip_loading).setVisibility(View.GONE);
                findViewById(R.id.clip_body).setVisibility(View.VISIBLE);
                if (!session.source.equals(session.pcm)) {
                    findViewById(R.id.clip_replace).setVisibility(View.GONE);
                    ((TextView) findViewById(R.id.clip_hint)).setText(
                        getString(R.string.clip_hint_pair, getString(R.string.clip_hint), getString(R.string.clip_converted)));
                }
                wave.bind(session.peaks, session.info.durationMs(), this::change,
                    (start, end, cursor) -> {
                        moving = false;
                        session.start = start;
                        session.end = end;
                        session.cursor = cursor;
                        render(false);
                    });
                render(false);
                render(true);
            } else if (state == SAVING || state == LOADING) {
                findViewById(R.id.clip_loading).setVisibility(View.VISIBLE);
                findViewById(R.id.clip_body).setVisibility(View.GONE);
            } else {
                new MaterialAlertDialogBuilder(this).setMessage(state)
                    .setPositiveButton(android.R.string.ok, (d,w) -> {
                        if (state == R.string.clip_failed || state == R.string.clip_changed) finish();
                        else session.state.setValue(READY);
                    }).setCancelable(false).show();
            }
        });
        session.load(getFilesDir(), getCacheDir(), getIntent().getStringExtra(FILE), saved);
    }

    private static String time(long ms) {
        return String.format(Locale.US, "%d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000);
    }

    private void render(boolean follow) {
        wave.display(session.start, session.end, session.cursor, follow);
        position.setText(getString(R.string.clip_position, time(session.cursor), time(session.info.durationMs())));
        if (!follow) {
            from.setText(getString(R.string.clip_start, time(session.start)));
            to.setText(getString(R.string.clip_end, time(session.end)));
            duration.setText(getString(R.string.clip_length, time(session.end - session.start)));
        }
    }

    private void change(int part, long ms, boolean done) {
        if (part != 3) {
            if (player != null) release();
            if (part == 1) session.start = Math.max(0, Math.min(session.end - 1, ms));
            else session.end = Math.max(session.start + 1, Math.min(session.info.durationMs(), ms));
            session.cursor = session.start;
        } else {
            moving = !done;
            session.cursor = Math.max(session.start, Math.min(session.end, ms));
            if (prepared && done) {
                try { player.seekTo(session.cursor - session.start, MediaPlayer.SEEK_CLOSEST); }
                catch (IllegalStateException error) { release(); }
            }
        }
        render(false);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!playing || !prepared) return;
            try {
                if (!moving) {
                    session.cursor = Math.min(session.end, session.start + player.getCurrentPosition());
                    render(true);
                }
                clock.postDelayed(this, 40);
            } catch (IllegalStateException error) { release(); }
        }
    };

    private void toggle() {
        try {
            if (player != null && !prepared) { release(); return; }
            if (playing) {
                if (player.isPlaying()) player.pause();
                playing = false;
                clock.removeCallbacks(tick);
                icon();
                return;
            }
            if (session.cursor >= session.end) {
                release();
                session.cursor = session.start;
            }
            if (prepared) { start(); return; }
            final WaveClip clip = new WaveClip(session.pcm, session.info, session.start, session.end);
            openClip = clip;
            player = new MediaPlayer();
            player.setOnPreparedListener(mp -> {
                if (mp != player) return;
                prepared = true;
                try {
                    if (session.cursor >= session.end) session.cursor = session.start;
                    if (session.cursor > session.start) {
                        mp.setOnSeekCompleteListener(p -> {
                            if (p != player) return;
                            p.setOnSeekCompleteListener(null);
                            if (playing) start();
                        });
                        mp.seekTo(session.cursor - session.start, MediaPlayer.SEEK_CLOSEST);
                    } else start();
                } catch (IllegalStateException error) { release(); }
            });
            player.setOnCompletionListener(mp -> {
                if (mp != player) return;
                release();
                session.cursor = session.start;
                render(true);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (mp == player) failed();
                return true;
            });
            player.setDataSource(new MediaDataSource() {
                @Override public int readAt(long pos, byte[] buffer, int off, int size) throws IOException {
                    return clip.read(pos, buffer, off, size);
                }
                @Override public long getSize() { return clip.length; }
                @Override public void close() throws IOException { clip.close(); }
            });
            playing = true;
            icon();
            player.prepareAsync();
        } catch (Exception error) { failed(); }
    }

    private void start() {
        try {
            player.start();
            playing = true;
            icon();
            clock.removeCallbacks(tick);
            clock.post(tick);
        } catch (IllegalStateException error) { failed(); }
    }

    private void icon() {
        play.setIconResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        play.setContentDescription(getString(playing ? R.string.pause : R.string.play));
    }

    private void failed() {
        release();
        Appearance.message(this, getString(R.string.play_failed), null);
    }

    private void release() {
        clock.removeCallbacks(tick);
        MediaPlayer old = player;
        player = null;
        if (old != null) old.release();
        if (openClip != null) {
            try { openClip.close(); } catch (IOException ignored) {}
            openClip = null;
        }
        prepared = playing = moving = false;
        icon();
    }

    private void timeDialog(int part) {
        release();
        long min = part == 1 ? 0 : part == 2 ? session.start + 1 : session.start;
        long max = part == 1 ? session.end - 1 : part == 2 ? session.info.durationMs() : session.end;
        EditText input = new TextInputEditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(getString(R.string.clip_milliseconds, part == 1 ? session.start : part == 2 ? session.end : session.cursor));
        input.selectAll();
        prompt(input, getString(R.string.clip_input, min, max), value -> {
            try {
                long ms = Long.parseLong(value);
                if (ms >= min && ms <= max) {
                    change(part, ms, true);
                    wave.centerOn(ms);
                    return true;
                }
            } catch (NumberFormatException ignored) {}
            return false;
        }, R.string.clip_invalid);
    }

    private void copyDialog() {
        release();
        EditText input = new TextInputEditText(this);
        input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        input.setText(getString(R.string.clip_default, label.length() <= 60 ? label : label.substring(0, 60)));
        input.selectAll();
        prompt(input, getString(R.string.pad_new_name), value -> {
            if (value.matches("[\\s\\p{Z}]*")) return false;
            session.save(getApplicationContext(), value);
            return true;
        }, R.string.pad_empty_name);
    }

    private void prompt(EditText input, String hint, java.util.function.Predicate<String> accept, int error) {
        TextInputLayout field = new TextInputLayout(this);
        int px = Math.round(20 * getResources().getDisplayMetrics().density);
        field.setPadding(px, px, px, 0);
        field.setHint(hint);
        field.addView(input);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this).setView(field)
            .setPositiveButton(android.R.string.ok, null).setNegativeButton(R.string.cancel, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (accept.test(input.getText().toString().trim())) dialog.dismiss();
            else field.setError(getString(error));
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        if (session.state.getValue() == READY) {
            out.putLong("a", session.start);
            out.putLong("b", session.end);
            out.putLong("pos", session.cursor);
        }
        super.onSaveInstanceState(out);
    }

    @Override protected void onPause() {
        release();
        super.onPause();
    }
}
