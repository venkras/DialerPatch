package com.venkras.dialerpatch;

import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.slider.Slider;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputLayout;
import com.google.android.material.transition.platform.MaterialFadeThrough;

import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final String CUSTOM_DIR = FileOperations.DIR;
    private static final String CMD_PLAY_PREFIX = "__play__:";
    private static final int REQ_PICK = 1000;

    private static final String[] KEYS = LibraryArchive.EMOJI;
    private static final String[] ICONS = {
        "\uD83D\uDC4F", "\uD83C\uDF89", "\uD83D\uDE22", "\uD83D\uDE02", "\uD83D\uDCA9", "\uD83E\uDD41"
    };
    private static final int[] NAMES = {
        R.string.applause, R.string.party_popper, R.string.sad, R.string.cry_laugh,
        R.string.poop, R.string.drumroll
    };

    static final ExecutorService FILE_WRITES = Executors.newSingleThreadExecutor();
    private static final PadCommandQueue COMMANDS = new PadCommandQueue(Executors.newSingleThreadExecutor());
    private static final String FAVORITE_PREFIX = "pad_favorite_";
    private boolean resumed;
    private boolean dragging;
    private boolean orderChanged;
    private boolean reloadAfterDrag;
    private boolean mirrored;
    private boolean stateLost;
    private long lastStateElapsed;
    private Object pollToken = new Object();
    private final RemoteState confirmed = new RemoteState();
    private boolean previewOnly() { return padPlayer != null && !mirrored; }
    private boolean canTrimRemote() {
        return remote.name.startsWith("pad_") && remote.dur > 0 && catalog != null
            && catalog.seekable(remote.name.substring(4));
    }
    private boolean uiLive() { return !isFinishing() && !isDestroyed(); }

    private SharedPreferences prefs;
    private MediaPlayer player;
    private int playingIdx = -1;
    private boolean emojiPrepared;
    private int emojiGeneration;
    private final MaterialButton[] playButtons = new MaterialButton[KEYS.length];
    private LinearLayout list;

    private static final int REQ_PAD = 2000;
    private static final int REQ_CLIP = 2001;
    private static final String KEY_PAD_SORT = "pad_sort";
    private static final String KEY_PAD_ORDER = "pad_order";
    private static final String SORT_MANUAL = "manual";
    private static final String SORT_NAME_ASC = "name_asc";
    private static final String SORT_NAME_DESC = "name_desc";
    private static final String SORT_NEWEST = "newest";
    private static final String SORT_OLDEST = "oldest";
    private static final String SORT_DURATION = "duration";
    private TabLayout tabs;
    private View emojiPage;
    private View padPage;
    private UwupadPanel online;
    private EditText padSearch;
    private TextView padEmpty;
    private final List<String> padShown = new ArrayList<>();
    private final List<String> padAll = new ArrayList<>();
    private static final ExecutorService CATALOG_WORKER = Executors.newSingleThreadExecutor();
    private java.util.concurrent.Future<?> catalogTask;
    private int catalogGeneration;
    private PadCatalog catalog;
    private LinearLayoutManager padLayout;
    private android.os.Parcelable pendingScroll;
    private List<String> manual = new ArrayList<>();
    private boolean scanAfterDrag;
    private String padSortMode = SORT_MANUAL;
    private ItemTouchHelper padTouchHelper;
    private RecyclerView.Adapter<PadHolder> padAdapter;
    private MediaPlayer padPlayer;
    private boolean padPrepared;
    private String padCurrent;
    private View padPlayerView;
    private Slider padSeek;
    private MaterialToolbar toolbar;
    private static final Object ORDER_LOCK = new Object();
    private final Set<String> selected = new LinkedHashSet<>();
    private boolean selecting;
    private PadEdits edits;
    private final androidx.activity.OnBackPressedCallback selectionBack =
        new androidx.activity.OnBackPressedCallback(false) {
            @Override public void handleOnBackPressed() { exitSelection(); }
        };

    public static final class PadEdits extends androidx.lifecycle.ViewModel {
        final androidx.lifecycle.MutableLiveData<EditResult> result = new androidx.lifecycle.MutableLiveData<>();
        boolean busy;
    }

    private static final class EditResult {
        final List<String> completed = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
    }

    private ChipGroup filters;
    private PadCategories categories;
    private String categoryFilter;
    private MaterialButton categoryAction;
    private boolean seekableOnly;
    private boolean favoritesOnly;
    private String gestureTrack;
    private long gestureDuration;
    private boolean touchCancelled;
    private boolean keyboardVisible;
    private TextView padTitle;
    private TextView padTime;
    private MaterialButton padToggle;
    private MaterialButton padStop;
    private boolean padSeeking = false;
    private static final ExecutorService STATE_READS = Executors.newSingleThreadExecutor();
    private java.util.concurrent.Future<?> stateRead;
    private int readGeneration;
    private boolean remotePanelHidden = false;
    private long padCommandHoldUntil;
    private long pendingCommand;
    private long lastRemotePoll;
    private final RemoteState remote = new RemoteState();
    private final Handler padHandler = new Handler(Looper.getMainLooper());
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
        setContentView(R.layout.activity_main);
        Appearance.applyInsets(this);
        appearanceSignature = Appearance.signature(prefs);

        list = findViewById(R.id.list);
        padSortMode = prefs.getString(KEY_PAD_SORT, SORT_MANUAL);
        if (!SORT_MANUAL.equals(padSortMode) && !SORT_NAME_ASC.equals(padSortMode)
            && !SORT_NAME_DESC.equals(padSortMode)
            && !SORT_NEWEST.equals(padSortMode)
            && !SORT_OLDEST.equals(padSortMode)
            && !SORT_DURATION.equals(padSortMode)) {
            padSortMode = SORT_MANUAL;
        }
        edits = new androidx.lifecycle.ViewModelProvider(this).get(PadEdits.class);
        getOnBackPressedDispatcher().addCallback(this, selectionBack);
        toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> exitSelection());
        findViewById(R.id.selection_sort).setOnClickListener(v -> showSortMenu());
        addAction(R.id.pad_edit, R.drawable.ic_cut, getString(R.string.clip_editor));
        addAction(R.id.pad_rename, R.drawable.ic_rename, getString(R.string.pad_rename));
        addAction(R.id.pad_delete, R.drawable.ic_delete, getString(R.string.delete_sound));
        addAction(R.id.pad_sort, R.drawable.ic_sort, getString(R.string.sort));
        addAction(R.id.settings, R.drawable.ic_settings, getString(R.string.settings));
        toolbar.setOnMenuItemClickListener(item -> {
            if (selecting) {
                if (!edits.busy && !selected.isEmpty()) {
                    if (item.getItemId() == R.id.pad_edit && selected.size() == 1) {
                        String file = selected.iterator().next();
                        startActivityForResult(new Intent(this, ClipActivity.class)
                            .putExtra(ClipActivity.FILE, file).putExtra(ClipActivity.LABEL, padDisplayName(file)), REQ_CLIP);
                    }
                    if (item.getItemId() == R.id.pad_delete) confirmDelete();
                    if (item.getItemId() == R.id.pad_rename && selected.size() == 1)
                        renameDialog(selected.iterator().next());
                }
                return true;
            }
            if (item.getItemId() == R.id.pad_sort) {
                showSortMenu();
                return true;
            }
            if (item.getItemId() == R.id.settings) {
                startActivity(new Intent(this, SettingsActivity.class));
                return true;
            }
            return false;
        });
        categories = new PadCategories(prefs);
        if (savedInstanceState != null) {
            String id = savedInstanceState.getString("category_filter");
            if (categories.exists(id)) categoryFilter = id;
        }
        setupPad();
        if (savedInstanceState != null) {
            pendingScroll = savedInstanceState.getParcelable("pad_scroll");
            remotePanelHidden = savedInstanceState.getBoolean("hidden");
            filters.check(savedInstanceState.getBoolean("favorites") ? R.id.filter_favorites
                : savedInstanceState.getBoolean("seekable") ? R.id.filter_seek : R.id.filter_all);
            padSearch.setText(savedInstanceState.getString("query", ""));
            tabs.selectTab(tabs.getTabAt(savedInstanceState.getInt("page", 0)));
        }
        if (savedInstanceState != null && savedInstanceState.containsKey("pad_selection")) {
            selecting = true;
            selected.addAll(savedInstanceState.getStringArrayList("pad_selection"));
        }
        render();
        updateSelection();
        edits.result.observe(this, this::finishEdit);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.pages), (v, insets) -> {
            boolean visible = insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime());
            if (visible != keyboardVisible) {
                keyboardVisible = visible;
                updateToolbar();
                tabs.setVisibility(visible ? View.GONE : View.VISIBLE);
                findViewById(R.id.pad_add).setVisibility(visible || selecting || edits.busy ? View.GONE : View.VISIBLE);
                renderPadPlayer();
            }
            return insets;
        });
        if (LibraryBackup.pending(this)) recoverLibrary();
        else FILE_WRITES.execute(this::syncInterruptMode);
    }

    private boolean recovering;
    private androidx.appcompat.app.AlertDialog recoveryDialog;

    private void recoverLibrary() {
        recovering = true;
        recoveryDialog = new MaterialAlertDialogBuilder(this)
            .setMessage(R.string.restore_rolling_back).setCancelable(false).show();
        FILE_WRITES.execute(() -> {
            boolean ok = LibraryBackup.recover(getApplicationContext());
            runOnUiThread(() -> {
                if (!uiLive()) return;
                recoveryDialog.dismiss();
                if (ok) {
                    recreate();
                    return;
                }
                recoveryDialog = new MaterialAlertDialogBuilder(this).setCancelable(false)
                    .setMessage(getString(R.string.restore_recovery) + "\n\n" + LibraryBackup.details(this))
                    .setPositiveButton(R.string.restore_retry, (d, w) -> recoverLibrary())
                    .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                    .setNeutralButton(R.string.diagnostics, (d, w) -> {
                        startActivity(new Intent(this, ToolsActivity.class).putExtra(ToolsActivity.DIAGNOSTICS, true));
                        finish();
                    }).show();
            });
        });
    }

    private void addAction(int id, int icon, String label) {
        android.graphics.drawable.Drawable drawable = androidx.appcompat.content.res.AppCompatResources.getDrawable(this, icon).mutate();
        drawable.setTint(com.google.android.material.color.MaterialColors.getColor(toolbar,
            com.google.android.material.R.attr.colorOnSurface));
        toolbar.getMenu().add(0, id, 0, label).setIcon(drawable)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        if (selecting) out.putStringArrayList("pad_selection", new ArrayList<>(selected));
        out.putInt("page", tabs.getSelectedTabPosition());
        out.putBoolean("hidden", remotePanelHidden);
        out.putBoolean("seekable", seekableOnly);
        out.putBoolean("favorites", favoritesOnly);
        out.putString("category_filter", categoryFilter);
        out.putString("query", padSearch.getText().toString());
        out.putParcelable("pad_scroll", pendingScroll != null ? pendingScroll : padLayout.onSaveInstanceState());
        super.onSaveInstanceState(out);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (recovering) return;
        resumed = true;
        online.resume();
        String signature = Appearance.signature(prefs);
        if (appearanceSignature != null && !appearanceSignature.equals(signature)) {
            recreate();
            return;
        }
        int beforeWrites = catalogGeneration;
        finishEdit(edits.result.getValue());
        padHandler.removeCallbacks(padTick);
        padHandler.post(padTick);
        FILE_WRITES.execute(() -> runOnUiThread(() -> {
            if (!resumed || !uiLive()) return;
            render();
            // The import/edit callback may already have scheduled the same scan.
            if (catalogGeneration == beforeWrites) scanPad();
        }));
    }

    @Override
    protected void onPause() {
        resumed = false;
        online.cancel();
        catalogGeneration++;
        if (catalogTask != null) catalogTask.cancel(true);
        resetRemote();
        stopPlayer();
        updatePlayButtons();
        padHandler.removeCallbacks(padTick);
        closePreviewQuiet();
        refreshPadRows();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        online.destroy();
        if (recoveryDialog != null) recoveryDialog.dismiss();
        stopPlayer();
        closePreviewQuiet();
        padHandler.removeCallbacks(padTick);
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void notifyUser(String msg) {
        Appearance.message(this, msg, findViewById(R.id.pad_add));
    }

    private void render() {
        stopPlayer();
        updatePadTexts();
        list.removeAllViews();
        for (int i = 0; i < KEYS.length; i++) {
            addRow(i);
        }
    }

    private void addRow(final int idx) {
        final String key = KEYS[idx];
        View item = getLayoutInflater().inflate(R.layout.item_sound, list, false);

        ((TextView) item.findViewById(R.id.icon)).setText(ICONS[idx]);
        ((TextView) item.findViewById(R.id.name)).setText(NAMES[idx]);

        final String custom = prefs.getString("name_" + key, null);
        ((TextView) item.findViewById(R.id.status)).setText(
            custom != null ? custom : getString(R.string.original));

        MaterialButton choose = item.findViewById(R.id.choose);
        choose.setText(getString(R.string.choose));
        choose.setOnClickListener(v -> pick(idx));

        MaterialButton play = item.findViewById(R.id.play);
        play.setContentDescription(getString(R.string.listen));
        play.setIconResource(R.drawable.ic_play);
        play.setEnabled(new File(getFilesDir(), "sounds/" + key).exists());
        play.setOnClickListener(v -> togglePlay(idx));
        playButtons[idx] = play;

        MaterialButton reset = item.findViewById(R.id.reset);
        reset.setContentDescription(getString(R.string.reset_sound));
        reset.setIconResource(R.drawable.ic_reset);
        reset.setEnabled(custom != null);
        reset.setOnClickListener(v -> resetSound(idx));

        list.addView(item);
    }

    private void pick(int idx) {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("audio/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(Intent.createChooser(i, getString(R.string.choose_sound)), REQ_PICK + idx);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CLIP) {
            if (resultCode == RESULT_OK) {
                exitSelection();
                notifyUser(getString(R.string.clip_saved));
            }
            return;
        }
        if (requestCode == REQ_PAD) {
            handlePadResult(resultCode, data);
            return;
        }
        int idx = requestCode - REQ_PICK;
        if (idx < 0 || idx >= KEYS.length || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        final String key = KEYS[idx];
        FILE_WRITES.execute(() -> {
            File dir = new File(getFilesDir(), "sounds");
            File tmp = null;
            String error = null;
            try {
                dir.mkdirs();
                tmp = copyIncoming(uri, dir);
                File destination = new File(dir, key);
                String target = CUSTOM_DIR + "/" + key + ".ogg";
                error = runSu(FileOperations.directory() +
                    FileOperations.publish(tmp.getAbsolutePath(), target, false));
                if (error == null) {
                    try {
                        publishLocal(tmp, destination);
                    } catch (IOException e) {
                        String rollback = destination.isFile()
                            ? FileOperations.directory() + FileOperations.publish(destination.getAbsolutePath(), target, false)
                            : "rm -f " + FileOperations.quote(target);
                        if (runSu(rollback) != null) android.util.Log.w("DialerPatchApp", "rollback failed");
                        throw e;
                    }
                    prefs.edit().putString("name_" + key, displayName(uri)).apply();
                }
            } catch (Exception e) {
                error = getString(R.string.copy_error, e.getClass().getSimpleName());
            } finally {
                if (tmp != null) tmp.delete();
            }
            finishEmoji(error);
        });
    }

    private void resetSound(int idx) {
        final String key = KEYS[idx];
        FILE_WRITES.execute(() -> {
            String error = runSu("rm -f " + FileOperations.quote(CUSTOM_DIR + "/" + key + ".ogg"));
            if (error == null) {
                File local = new File(getFilesDir(), "sounds/" + key);
                if (local.exists() && !local.delete()) error = getString(R.string.delete_error);
                else prefs.edit().remove("name_" + key).apply();
            }
            finishEmoji(error);
        });
    }

    private void finishEmoji(String error) {
        runOnUiThread(() -> {
            if (!uiLive() || !resumed) return;
            if (error != null) showError(error);
            render();
        });
    }

    private static void publishLocal(File temp, File dest) throws IOException {
        Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING);
    }

    private File copyIncoming(Uri uri, File dir) throws IOException {
        File tmp = File.createTempFile(".incoming-", ".tmp", dir);
        try {
            try (InputStream in = getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(tmp)) {
                if (in == null) throw new IOException("Missing stream");
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) != -1;) out.write(buf, 0, n);
            }
            if (tmp.length() == 0) throw new IOException("Empty audio");
            return tmp;
        } catch (IOException | RuntimeException e) {
            tmp.delete();
            throw e;
        }
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (col >= 0) {
                    String name = c.getString(col);
                    if (name != null && !name.trim().isEmpty()) return name;
                }
            }
        } catch (Exception ignored) {
        }
        return getString(R.string.audio);
    }

    private String runSuRead(String cmd) {
        RootExecutor.Result r = RootExecutor.run(this, cmd);
        return r.error == null ? r.output : null;
    }

    private void togglePlay(int idx) {
        if (playingIdx == idx) {
            stopPlayer();
            updatePlayButtons();
            return;
        }
        stopPlayer();
        File f = new File(getFilesDir(), "sounds/" + KEYS[idx]);
        if (!f.exists()) {
            return;
        }
        try {
            player = new MediaPlayer();
            player.setDataSource(f.getAbsolutePath());
            player.setOnCompletionListener(mp -> {
                if (mp != player) return;
                stopPlayer();
                updatePlayButtons();
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (mp == player) {
                    stopPlayer();
                    updatePlayButtons();
                }
                return true;
            });
            player.setOnPreparedListener(mp -> {
                if (mp != player || !resumed || !uiLive()) return;
                try {
                    mp.start();
                    emojiPrepared = true;
                    renderPadPlayer();
                    padHandler.removeCallbacks(padTick);
                    padHandler.post(padTick);
                } catch (IllegalStateException error) {
                    stopPlayer();
                    updatePlayButtons();
                    notifyUser(getString(R.string.play_failed));
                }
            });
            playingIdx = idx;
            player.prepareAsync();
        } catch (Exception e) {
            stopPlayer();
            notifyUser(getString(R.string.play_failed));
        }
        updatePlayButtons();
    }

    private void stopPlayer() {
        emojiPrepared = false;
        emojiGeneration++;
        if (player != null) {
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
        playingIdx = -1;
        if (emojiVisible() && padPlayerView != null) {
            padSeeking = false;
            padPlayerView.setVisibility(View.GONE);
            updateToolbar();
        }
    }

    private boolean emojiVisible() {
        return emojiPage != null && emojiPage.getVisibility() == View.VISIBLE;
    }

    private void closeEmoji() {
        stopPlayer();
        updatePlayButtons();
    }

    private void controlEmoji(boolean reset) {
        if (!emojiPrepared || player == null) return;
        try {
            if (player.isPlaying()) player.pause();
            else if (!reset) player.start();
            if (reset) player.seekTo(0);
            renderPadPlayer();
        } catch (IllegalStateException error) {
            closeEmoji();
        }
    }

    private void renderEmojiPlayer() {
        if (!emojiPrepared || player == null || playingIdx < 0) {
            padPlayerView.setVisibility(View.GONE);
            return;
        }
        try {
            int duration = Math.max(0, player.getDuration());
            padTitle.setText(getString(NAMES[playingIdx]));
            updateSlider(Math.max(0, player.getCurrentPosition()), duration, player.isPlaying());
            padToggle.setEnabled(true);
            padStop.setEnabled(true);
            padSeek.setEnabled(duration > 0);
            padPlayerView.setVisibility(View.VISIBLE);
        } catch (IllegalStateException error) {
            closeEmoji();
        }
    }

    private void updatePlayButtons() {
        for (int i = 0; i < playButtons.length; i++) {
            if (playButtons[i] != null) {
                playButtons[i].setContentDescription(i == playingIdx
                    ? getString(R.string.stop) : getString(R.string.listen));
                playButtons[i].setIconResource(i == playingIdx ? R.drawable.ic_stop : R.drawable.ic_play);
            }
        }
    }

    private static class PadHolder extends RecyclerView.ViewHolder {
        final TextView name;
        final MaterialButton play;
        final MaterialButton favorite;
        final ImageView drag;

        PadHolder(View v) {
            super(v);
            name = v.findViewById(R.id.pad_name);
            play = v.findViewById(R.id.pad_play);
            favorite = v.findViewById(R.id.pad_favorite);
            drag = v.findViewById(R.id.pad_drag);
        }
    }

    private static class RemoteState {
        PadProtocol.State wire;
        long track;
        long positionTick;
        boolean known;
        boolean ready;
        boolean active;
        boolean playing;
        boolean paused;
        String name = "";
        long pos;
        long dur;
        long start;
        long updated;

        static RemoteState parse(String text) {
            if (text == null) {
                return null;
            }
            RemoteState s = new RemoteState();
            Set<String> fields = new HashSet<>();
            for (String line : text.split("\\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                if (!fields.add(key)) return null;
                if (("active".equals(key) || "ready".equals(key) || "playing".equals(key)
                        || "paused".equals(key)) && !"1".equals(value) && !"0".equals(value)) return null;
                switch (key) {
                    case "dp2":
                        s.wire = PadProtocol.State.parse(value);
                        if (s.wire == null) return null;
                        s.track = s.wire.track;
                        s.positionTick = s.wire.elapsed;
                        break;
                    case "ready":
                        s.ready = "1".equals(value);
                        break;
                    case "active":
                        s.active = "1".equals(value);
                        break;
                    case "playing":
                        s.playing = "1".equals(value);
                        break;
                    case "paused":
                        s.paused = "1".equals(value);
                        break;
                    case "name":
                        s.name = value;
                        break;
                    case "pos":
                        s.pos = parseLong(value);
                        break;
                    case "dur":
                        s.dur = parseLong(value);
                        break;
                    case "start":
                        s.start = parseLong(value);
                        break;
                    case "updated":
                        s.updated = parseLong(value);
                        break;
                    default:
                        break;
                }
            }
            if (!fields.containsAll(java.util.Arrays.asList("ready", "active", "playing", "paused",
                    "name", "pos", "dur", "start", "updated"))
                    || s.pos < 0 || s.start < 0 || s.dur < 0 || s.updated <= 0
                    || s.playing && s.paused || s.active != (s.playing || s.paused)
                    || s.active && (!s.name.startsWith("pad_") || s.name.contains("/"))
                    || s.dur > 0 && s.pos > s.dur) {
                return null;
            }
            if (s.wire != null && s.ready && "-".equals(s.wire.session)) return null;
            s.known = true;
            return s;
        }

        private static long parseLong(String v) {
            try {
                return Long.parseLong(v);
            } catch (Throwable t) {
                return -1;
            }
        }

        void copyFrom(RemoteState o) {
            wire = o.wire;
            track = o.track;
            positionTick = o.positionTick;
            known = o.known;
            ready = o.ready;
            active = o.active;
            playing = o.playing;
            paused = o.paused;
            name = o.name;
            pos = o.pos;
            dur = o.dur;
            start = o.start;
            updated = o.updated;
        }
    }

    private void setupPad() {
        tabs = findViewById(R.id.tabs);
        emojiPage = findViewById(R.id.emoji_page);
        padPage = findViewById(R.id.pad_page);
        padSearch = findViewById(R.id.pad_search);
        padEmpty = findViewById(R.id.pad_empty);
        RecyclerView rv = findViewById(R.id.pad_list);

        online = new UwupadPanel(this, this::scanPad);
        tabs.addTab(tabs.newTab().setText(getString(R.string.emoji)));
        tabs.addTab(tabs.newTab().setText(getString(R.string.soundpad)));
        tabs.addTab(tabs.newTab().setText(R.string.uw_name));
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                showPage(tab.getPosition());
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
            }
        });

        padAdapter = new RecyclerView.Adapter<PadHolder>() {
            @Override
            public PadHolder onCreateViewHolder(ViewGroup parent, int viewType) {
                View row = getLayoutInflater().inflate(R.layout.item_pad, parent, false);
                return new PadHolder(row);
            }

            @Override
            public void onBindViewHolder(PadHolder h, int position) {
                final String file = padShown.get(position);
                h.name.setText(padDisplayName(file));
                boolean current = file.equals(padCurrent) && (!padPrepared || isPadPlaying());
                h.play.setIconResource(current ? R.drawable.ic_stop : R.drawable.ic_play);
                boolean marked = selected.contains(file);
                boolean locked = selecting || edits.busy;
                String label = padDisplayName(file);
                com.google.android.material.card.MaterialCardView card =
                    (com.google.android.material.card.MaterialCardView) h.itemView;
                card.setCardBackgroundColor(com.google.android.material.color.MaterialColors.getColor(card,
                    marked ? com.google.android.material.R.attr.colorSecondaryContainer
                        : com.google.android.material.R.attr.colorSurfaceContainer));
                card.setSelected(marked);
                card.setContentDescription(getString(selecting
                    ? (marked ? R.string.selection_deselect : R.string.selection_select)
                    : remote.ready ? R.string.selection_send : R.string.selection_offline, label));
                card.setOnLongClickListener(v -> {
                    if (!selecting && !edits.busy && !dragging) toggleSelection(file);
                    return true;
                });
                card.setOnClickListener(v -> {
                    if (edits.busy) return;
                    if (selecting) toggleSelection(file);
                    else sendPad(file);
                });
                boolean favorite = prefs.getBoolean(FAVORITE_PREFIX + file, false);
                h.favorite.setIconResource(favorite ? R.drawable.ic_star : R.drawable.ic_star_outline);
                h.favorite.setContentDescription(getString(favorite
                    ? R.string.remove_favorite : R.string.add_favorite, label));
                h.favorite.setEnabled(!locked);
                h.favorite.setOnClickListener(v -> {
                    if (selecting || edits.busy || dragging) return;
                    String key = FAVORITE_PREFIX + file;
                    if (prefs.getBoolean(key, false)) prefs.edit().remove(key).apply();
                    else prefs.edit().putBoolean(key, true).apply();
                    if (favoritesOnly) loadPad();
                    else {
                        int pos = h.getAdapterPosition();
                        if (pos != RecyclerView.NO_POSITION) padAdapter.notifyItemChanged(pos);
                    }
                });
                h.play.setEnabled(!locked);
                h.play.setOnClickListener(v -> {
                    if (!selecting && !edits.busy) togglePreview(file);
                });
                h.play.setContentDescription(current ? getString(R.string.stop_preview)
                    : getString(R.string.listen));
                h.drag.setVisibility(!locked || marked ? View.VISIBLE : View.INVISIBLE);
                h.drag.setImageResource(marked ? R.drawable.ic_check : R.drawable.ic_drag);
                h.drag.setEnabled(!locked);
                if (locked) {
                    h.drag.setOnTouchListener(null);
                    h.drag.setFocusable(false);
                    h.drag.setContentDescription(null);
                    ViewCompat.removeAccessibilityAction(h.drag, R.id.move_up);
                    ViewCompat.removeAccessibilityAction(h.drag, R.id.move_down);
                    return;
                }
                h.drag.setContentDescription(getString(R.string.move_sound) + " · " + padDisplayName(file));
                h.drag.setFocusable(true);
                moveAction(h, R.id.move_up, -1, getString(R.string.move_up));
                moveAction(h, R.id.move_down, 1, getString(R.string.move_down));
                h.drag.setOnTouchListener((v, event) -> {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                        && !selecting && !edits.busy && padTouchHelper != null) {
                        padTouchHelper.startDrag(h);
                    }
                    // Consume so a tap on the handle does not send the sound.
                    return true;
                });
            }

            @Override
            public int getItemCount() {
                return padShown.size();
            }
        };
        // The adapter is empty during Android's normal layout restoration.
        rv.setSaveEnabled(false);
        padLayout = new LinearLayoutManager(this);
        rv.setLayoutManager(padLayout);
        rv.setAdapter(padAdapter);
        padTouchHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override
            public boolean onMove(RecyclerView recyclerView,
                                  RecyclerView.ViewHolder viewHolder,
                                  RecyclerView.ViewHolder target) {
                if (selecting || edits.busy) return false;
                int from = viewHolder.getAdapterPosition();
                int to = target.getAdapterPosition();
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) {
                    return false;
                }
                // A non-manual list is frozen in its sorted order; the first
                // real move turns that order into the manual order.
                if (from == to) return false;
                switchToManualForDrag();
                padShown.add(to, padShown.remove(from));
                orderChanged = true;
                padAdapter.notifyItemMoved(from, to);
                return true;
            }

            @Override
            public void onSwiped(RecyclerView.ViewHolder viewHolder, int direction) {
            }

            @Override
            public boolean isLongPressDragEnabled() {
                return false;
            }

            @Override
            public void onSelectedChanged(RecyclerView.ViewHolder viewHolder, int actionState) {
                super.onSelectedChanged(viewHolder, actionState);
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    if (viewHolder != null) {
                        viewHolder.itemView.setAlpha(0.85f);
                        viewHolder.itemView.setElevation(dp(8));
                    }
                    dragging = true;
                    vibrateDrag();
                }
            }

            @Override
            public void clearView(RecyclerView recyclerView, RecyclerView.ViewHolder viewHolder) {
                super.clearView(recyclerView, viewHolder);
                if (viewHolder != null) {
                    viewHolder.itemView.setAlpha(1f);
                    viewHolder.itemView.setElevation(0f);
                }
                dragging = false;
                if (orderChanged) saveManualOrderFromView();
                orderChanged = false;
                if (scanAfterDrag) {
                    scanAfterDrag = false;
                    reloadAfterDrag = false;
                    recyclerView.post(MainActivity.this::scanPad);
                } else if (reloadAfterDrag) {
                    reloadAfterDrag = false;
                    recyclerView.post(MainActivity.this::loadPad);
                }
            }
        });
        padTouchHelper.attachToRecyclerView(rv);

        categoryAction = findViewById(R.id.categories);
        categoryAction.setOnClickListener(v -> showCategories());
        rebuildCategories();
        filters = findViewById(R.id.filters);
        ((TextView) findViewById(R.id.filter_all)).setText(getString(R.string.filter_all));
        ((TextView) findViewById(R.id.filter_seek)).setText(getString(R.string.seekable));
        filters.setOnCheckedStateChangeListener((group, ids) -> {
            favoritesOnly = ids.contains(R.id.filter_favorites);
            seekableOnly = ids.contains(R.id.filter_seek);
            loadPad();
        });

        padSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                loadPad();
            }
        });
        findViewById(R.id.pad_add).setOnClickListener(v -> pickPad());
        setupPadPlayer();
        showPage(0);
    }

    private void moveAction(PadHolder holder, int id, int by, String label) {
        AccessibilityNodeInfoCompat.AccessibilityActionCompat action =
            new AccessibilityNodeInfoCompat.AccessibilityActionCompat(id, label);
        ViewCompat.replaceAccessibilityAction(holder.drag, action, label, (view, args) -> {
            if (selecting || edits.busy) return false;
            int from = holder.getAdapterPosition();
            int to = from + by;
            if (from < 0 || to < 0 || to >= padShown.size()) return false;
            switchToManualForDrag();
            padShown.add(to, padShown.remove(from));
            padAdapter.notifyItemMoved(from, to);
            saveManualOrderFromView();
            return true;
        });
    }

    private void showPage(int pos) {
        ViewGroup pages = findViewById(R.id.pages);
        if (pages.isLaidOut() && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            MaterialFadeThrough fade = new MaterialFadeThrough();
            fade.setDuration(180);
            android.transition.TransitionManager.beginDelayedTransition(pages, fade);
        }
        emojiPage.setVisibility(pos == 0 ? View.VISIBLE : View.GONE);
        padPage.setVisibility(pos == 1 ? View.VISIBLE : View.GONE);
        if (pos != 1 && selecting) exitSelection();
        toolbar.getMenu().findItem(R.id.pad_sort).setVisible(pos == 1 && !selecting);
        padSeeking = false;
        findViewById(R.id.pad_close).setContentDescription(getString(
            pos == 0 ? R.string.close_preview : R.string.hide_player));
        if (pos != 1) resetRemote();
        online.show(pos == 2);
        if (pos == 2) padPlayerView.setVisibility(View.GONE);
        if (resumed) {
            padHandler.removeCallbacks(padTick);
            if (pos == 1) padHandler.post(padTick);
        }
        updateToolbar();
        closePreviewQuiet();
        stopPlayer();
        updatePlayButtons();
        refreshPadRows();
    }

    private void updateToolbar() {
        boolean compact = getResources().getConfiguration().screenHeightDp < 420
            && padPlayerView.getVisibility() == View.VISIBLE;
        toolbar.setVisibility(!selecting && (keyboardVisible || compact) ? View.GONE : View.VISIBLE);
    }

    private void updatePadTexts() {
        TabLayout.Tab t0 = tabs.getTabAt(0);
        TabLayout.Tab t1 = tabs.getTabAt(1);
        if (t0 != null) {
            t0.setText(getString(R.string.emoji));
        }
        if (t1 != null) {
            t1.setText(getString(R.string.soundpad));
        }
        ((TextInputLayout) findViewById(R.id.pad_search_layout)).setHint(getString(R.string.search_sounds));
        findViewById(R.id.pad_add).setContentDescription(getString(R.string.add_sounds));
    }

    private File padDir() {
        File d = new File(getFilesDir(), "pad");
        if (!LibraryBackup.pending(this)) d.mkdirs();
        return d;
    }

    private void scanPad() {
        if (!resumed || !uiLive()) return;
        if (dragging) {
            scanAfterDrag = true;
            return;
        }
        int generation = ++catalogGeneration;
        if (catalogTask != null) catalogTask.cancel(true);
        PadCatalog previous = catalog;
        catalogTask = CATALOG_WORKER.submit(() -> {
            try {
                List<String> all;
                synchronized (ORDER_LOCK) {
                    File[] files = padDir().listFiles();
                    if (files == null) throw new IllegalStateException("Catalog unavailable");
                    all = padNames(files);
                }
                PadCatalog next = new PadCatalog(padDir(), all, this::padDisplayName, padCollator(), previous);
                runOnUiThread(() -> {
                    if (generation != catalogGeneration || !resumed || !uiLive() || edits.busy) return;
                    if (dragging) {
                        scanAfterDrag = true;
                        return;
                    }
                    catalog = next;
                    // Read the latest drag order only when the snapshot is accepted.
                    manual = manualOrder(next.byName, true);
                    saveManualOrder(manual);
                    applyPadSort();
                    if (pendingScroll != null) {
                        if (!padShown.isEmpty()) padLayout.onRestoreInstanceState(pendingScroll);
                        pendingScroll = null;
                    }
                    renderPadPlayer();
                });
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException error) {
                android.util.Log.w("DialerPatchApp", "Catalog: " + error.getClass().getSimpleName());
                runOnUiThread(() -> {
                    if (generation == catalogGeneration && resumed && uiLive()) {
                        notifyUser(getString(R.string.catalog_error));
                    }
                });
            }
        });
    }

    private void applyPadSort() {
        if (catalog == null) return;
        padAll.clear();
        switch (padSortMode) {
            case SORT_NAME_ASC: padAll.addAll(catalog.byName); break;
            case SORT_NAME_DESC:
                padAll.addAll(catalog.byName);
                Collections.reverse(padAll);
                break;
            case SORT_NEWEST: padAll.addAll(catalog.newest); break;
            case SORT_OLDEST: padAll.addAll(catalog.oldest); break;
            case SORT_DURATION: padAll.addAll(catalog.shortest); break;
            default: padAll.addAll(manual);
        }
        loadPad();
    }

    private void loadPad() {
        if (catalog == null) return;
        if (dragging) {
            reloadAfterDrag = true;
            return;
        }
        String q = padSearch.getText() == null ? ""
            : padSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        padShown.clear();
        for (String name : padAll) {
            if (!categories.matches(name, categoryFilter)) continue;
            if (favoritesOnly && !prefs.getBoolean(FAVORITE_PREFIX + name, false)) continue;
            if (seekableOnly && !catalog.seekable(name)) continue;
            if (catalog.matches(name, q)) padShown.add(name);
        }
        padAdapter.notifyDataSetChanged();
        padEmpty.setVisibility(padShown.isEmpty() ? View.VISIBLE : View.GONE);
        padEmpty.setText(padAll.isEmpty()
            ? getString(R.string.first_sound)
            : favoritesOnly && categoryFilter == null && q.isEmpty() ? getString(R.string.no_favorites)
            : getString(R.string.nothing_found));
    }

    private List<String> listPadFiles() {
        return padNames(padDir().listFiles());
    }

    private static List<String> padNames(File[] files) {
        List<String> all = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && !Files.isSymbolicLink(f.toPath()) && FileOperations.padName(f.getName())) {
                    all.add(f.getName());
                }
            }
        }
        return all;
    }

    /**
     * Manual order is stored by file name. Entries for deleted or renamed
     * files are dropped, and files that appeared later are appended at the
     * end (sorted by name so the result is deterministic).
     */
    private List<String> manualOrder(List<String> all, boolean alphabetical) {
        Set<String> present = new HashSet<>(all);
        LinkedHashSet<String> order = new LinkedHashSet<>();
        try {
            JSONArray array = new JSONArray(prefs.getString(KEY_PAD_ORDER, "[]"));
            for (int i = 0; i < array.length(); i++) {
                String name = array.optString(i, "");
                if (present.contains(name)) {
                    order.add(name);
                }
            }
        } catch (Exception ignored) {
        }

        List<String> missing = new ArrayList<>();
        for (String name : all) {
            if (!order.contains(name)) {
                missing.add(name);
            }
        }
        if (!alphabetical && missing.size() > 1) {
            Collator collator = padCollator();
            missing.sort((a, b) -> comparePadNames(collator, a, b));
        }
        order.addAll(missing);
        return new ArrayList<>(order);
    }

    private void saveManualOrder(List<String> order) {
        JSONArray array = new JSONArray();
        for (String name : order) {
            array.put(name);
        }
        String encoded = array.toString();
        if (!encoded.equals(prefs.getString(KEY_PAD_ORDER, null))) {
            prefs.edit().putString(KEY_PAD_ORDER, encoded).apply();
        }
    }

    private int comparePadNames(Collator collator, String a, String b) {
        int result = collator.compare(padDisplayName(a), padDisplayName(b));
        if (result != 0) {
            return result;
        }
        return a.compareToIgnoreCase(b);
    }

    private Collator padCollator() {
        Locale locale = "ru".equals(prefs.getString("lang", "en"))
            ? new Locale("ru", "RU") : Locale.ENGLISH;
        Collator collator = Collator.getInstance(locale);
        collator.setStrength(Collator.SECONDARY);
        return collator;
    }

    private void showSortMenu() {
        String[] modes = {SORT_MANUAL, SORT_NAME_ASC, SORT_NAME_DESC, SORT_NEWEST, SORT_OLDEST, SORT_DURATION};
        String[] labels = {getString(R.string.sort_manual), getString(R.string.sort_ascending),
            getString(R.string.sort_descending), getString(R.string.newest_first),
            getString(R.string.oldest_first), getString(R.string.duration)};
        new MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.sort))
            .setSingleChoiceItems(labels, java.util.Arrays.asList(modes).indexOf(padSortMode), (dialog, index) -> {
                setPadSortMode(modes[index]);
                dialog.dismiss();
            })
            .setNegativeButton(getString(R.string.cancel), null)
            .show();
    }

    private void setPadSortMode(String mode) {
        if (mode.equals(padSortMode)) {
            return;
        }
        padSortMode = mode;
        prefs.edit().putString(KEY_PAD_SORT, mode).apply();
        applyPadSort();
    }

    private void switchToManualForDrag() {
        if (SORT_MANUAL.equals(padSortMode)) {
            return;
        }
        padSortMode = SORT_MANUAL;
        prefs.edit().putString(KEY_PAD_SORT, SORT_MANUAL).apply();
        notifyUser(getString(R.string.sort_changed));
    }

    private void saveManualOrderFromView() {
        if (!SORT_MANUAL.equals(padSortMode)) {
            return;
        }
        List<String> order = new ArrayList<>(padAll);
        Set<String> visible = new HashSet<>(padShown);
        int next = 0;
        for (int index = 0; index < order.size(); index++) {
            if (visible.contains(order.get(index))) order.set(index, padShown.get(next++));
        }
        manual = order;
        saveManualOrder(order);
        padAll.clear();
        padAll.addAll(order);
    }

    private void vibrateDrag() {
        try {
            Vibrator vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vibrator == null || !vibrator.hasVibrator()) {
                return;
            }
            vibrator.vibrate(VibrationEffect.createOneShot(
                30, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Throwable ignored) {
        }
    }

    private static String stripExt(String n) {
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(0, i) : n;
    }

    private String padDisplayName(String name) {
        String label = prefs.getString("pad_label_" + name, null);
        if (label != null) return label;
        String text = stripExt(name);
        if (text.startsWith("pad_")) {
            text = text.substring(4);
        }
        return text;
    }

    static String sanitizeName(String n) {
        String s = n.replaceAll("[^\\p{L}\\p{N}._-]", "_");
        while (s.contains("..")) {
            s = s.replace("..", ".");
        }
        if (s.startsWith(".")) {
            s = "_" + s.substring(1);
        }
        if (s.length() > 80) {
            int dot = s.lastIndexOf('.');
            String ext = (dot > 0 && s.length() - dot <= 8) ? s.substring(dot) : "";
            s = s.substring(0, 80 - ext.length()) + ext;
        }
        return s.isEmpty() ? "sound" : s;
    }

    private void pickPad() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("audio/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, REQ_PAD);
    }

    private void handlePadResult(int resultCode, Intent data) {
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        final List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int k = 0; k < data.getClipData().getItemCount(); k++) {
                uris.add(data.getClipData().getItemAt(k).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) {
            return;
        }
        FILE_WRITES.execute(() -> {
            int imported = 0;
            int failed = 0;
            for (Uri uri : uris) {
                try {
                    if (uri == null) throw new IOException("No URI");
                    importPad(uri);
                    imported++;
                } catch (Exception e) {
                    failed++;
                    android.util.Log.w("DialerPatchApp", "Import: " + e.getClass().getSimpleName());
                }
            }
            String sync = imported > 0 ? runSu(syncPadCommand()) : null;
            int failures = failed;
            runOnUiThread(() -> {
                if (!uiLive() || !resumed) return;
                scanPad();
                if (sync != null) showError(getString(R.string.sync_error, sync));
                else if (failures > 0) showError(getString(R.string.import_error, failures));
            });
        });
    }

    private void importPad(Uri uri) throws Exception {
        File dir = padDir();
        String original = displayName(uri);
        File input = copyIncoming(uri, dir);
        File wav = null;
        try {
            wav = File.createTempFile(".output-", ".wav", dir);
            String filename = sanitizeName(stripExt(original)) + ".wav";
            File result = wav;
            try {
                WavConvert.convertToWav(input, wav);
                if (WavFile.read(wav) == null) throw new IOException("Invalid WAV");
            } catch (Exception conversion) {
                // Keep playable originals for decoders without a PCM16 output.
                MediaMetadataRetriever probe = new MediaMetadataRetriever();
                try {
                    probe.setDataSource(input.getAbsolutePath());
                    if (Long.parseLong(probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)) <= 0)
                        throw new IOException("Invalid duration");
                } finally {
                    probe.release();
                }
                filename = sanitizeName(original);
                result = input;
            }
            File dest = new File(dir, filename);
            String base = stripExt(filename);
            for (int i = 2; dest.exists(); i++) {
                dest = new File(dir, base + "_" + i + filename.substring(base.length()));
            }
            publishLocal(result, dest);
        } finally {
            input.delete();
            if (wav != null) wav.delete();
        }
    }

    private String syncPadCommand() {
        File[] entries = padDir().listFiles();
        if (entries == null) return "exit 74";
        for (File entry : entries) {
            if (entry.getName().startsWith(".")) continue;
            if (Files.isSymbolicLink(entry.toPath()) || !FileOperations.padName(entry.getName()))
                return "exit 74";
        }
        return FileOperations.directory() + "for f in " + FileOperations.quote(padDir().getAbsolutePath())
            + "/*; do [ -f \"$f\" ] || continue; b=${f##*/}; "
            + "T=$(mktemp \"$D/.sync.XXXXXXXX\"); trap 'rm -f \"$T\"' EXIT; "
            + "cp \"$f\" \"$T\"; " + FileOperations.finishPadPublication() + "done";
    }

    private void sendPad(final String file) {
        if (selecting) return;
        expireRemote();
        if (!remote.known || stateLost) {
            renderPadPlayer();
            pollRemoteState();
            return;
        }
        if (!remote.ready) {
            pollRemoteState();
            return;
        }
        final String name = "pad_" + file;
        remotePanelHidden = false;
        markPadCommand();
        if (catalog == null || !catalog.seekable(file)) {
            notifyUser(getString(R.string.seek_hint));
        }
        if (prefs.getBoolean("pad_local", false)) {
            startPreview(file, 0);
            mirrored = padPlayer != null;
        } else {
            closePreviewQuiet();
        }
        if (remote.known) {
            remote.active = true;
            remote.playing = true;
            remote.paused = false;
            remote.name = name;
            remote.pos = 0;
            remote.updated = System.currentTimeMillis();
            remote.positionTick = SystemClock.elapsedRealtime();
            remote.dur = catalog == null ? 0 : catalog.duration(file);
        }
        sendCommand(CMD_PLAY_PREFIX + name);
        renderPadPlayer();
    }

    private void markPadCommand() {
        pollToken = new Object();
        padCommandHoldUntil = SystemClock.elapsedRealtime() + 1200;
        lastRemotePoll = 0;
    }

    private void sendCommand(String command) {
        if (selecting) return;
        long queued = SystemClock.elapsedRealtime();
        Object token = pollToken;
        // Freeze the session before waiting for the worker or su.
        PadProtocol.State wire = remote.wire;
        pendingCommand = wire == null ? 0 : PadProtocol.nextId(SystemClock.elapsedRealtimeNanos());
        if (wire != null) {
            padCommandHoldUntil = queued + 5500;
            if (command.startsWith(CMD_PLAY_PREFIX)) remote.track = pendingCommand;
        }
        String payload = wire == null ? command
                : new PadProtocol.Command(wire.session, pendingCommand, remote.track, command).encode();
        String key = wire == null ? remote.name : wire.session + "/" + remote.track;
        COMMANDS.submit(command, key, () -> {
            String cmd = FileOperations.directory()
                + "n=0; while [ -e \"$D/cmd\" ]; do n=$((n+1)); [ $n -le 40 ] || exit 75; sleep 0.05; done; "
                + FileOperations.publish(payload, CUSTOM_DIR + "/cmd", true);
            boolean stale = SystemClock.elapsedRealtime() - queued > 5000 && !"__stop__".equals(command);
            String err = stale ? getString(R.string.command_expired) : runSu(cmd);
            runOnUiThread(() -> {
                if (!uiLive() || !resumed || token != pollToken) return;
                if (err != null) {
                    pendingCommand = 0;
                    padCommandHoldUntil = 0;
                    remote.copyFrom(confirmed);
                    remotePanelHidden = false;
                    if (mirrored) closePreviewQuiet();
                    renderPadPlayer();
                    showError(err);
                }
                padHandler.removeCallbacks(padTick);
                padHandler.postDelayed(padTick, 200);
            });
        });
    }

    private void sendStop() {
        if (selecting) return;
        if (!previewOnly()) remotePanelHidden = false;
        markPadCommand();
        if (mirrored) closePreviewQuiet();
        if (remote.known) {
            remote.active = false;
            remote.playing = false;
            remote.paused = false;
            remote.pos = 0;
            remote.updated = System.currentTimeMillis();
            remote.positionTick = SystemClock.elapsedRealtime();
        }
        sendCommand("__stop__");
        renderPadPlayer();
        refreshPadRows();
    }

    private void sendPause() {
        if (selecting) return;
        markPadCommand();
        if (mirrored && padPrepared && localMatchesRemote()) {
            try {
                if (padPlayer.isPlaying()) {
                    padPlayer.pause();
                }
            } catch (Exception ignored) {
            }
        }
        if (remote.known && remote.active) {
            remote.pos = remotePositionNow();
            remote.updated = System.currentTimeMillis();
            remote.positionTick = SystemClock.elapsedRealtime();
            remote.playing = false;
            remote.paused = true;
        }
        sendCommand("__pause__");
        renderPadPlayer();
    }

    private void sendResume() {
        if (selecting) return;
        markPadCommand();
        if (mirrored && padPrepared && localMatchesRemote()) {
            try {
                if (remote.known && remote.active) {
                    int ms = (int) remotePositionNow();
                    if (Math.abs(padPlayer.getCurrentPosition() - ms) > 300) {
                        padPlayer.seekTo(ms);
                    }
                }
                padPlayer.start();
            } catch (Exception ignored) {
            }
        }
        if (remote.known && remote.active) {
            remote.playing = true;
            remote.paused = false;
            remote.updated = System.currentTimeMillis();
            remote.positionTick = SystemClock.elapsedRealtime();
        }
        sendCommand("__resume__");
        renderPadPlayer();
    }

    private void sendSeek(long ms) {
        if (selecting) return;
        markPadCommand();
        if (mirrored && padPrepared && localMatchesRemote()) {
            try {
                padPlayer.seekTo(Math.max(0, ms), MediaPlayer.SEEK_PREVIOUS_SYNC);
            } catch (Exception ignored) {
            }
        }
        if (remote.known && remote.active) {
            remote.pos = Math.max(0, ms);
            remote.updated = System.currentTimeMillis();
            remote.positionTick = SystemClock.elapsedRealtime();
        }
        sendCommand("__seek__:" + ms);
        renderPadPlayer();
    }

    private void finishEdit(EditResult result) {
        if (result == null || !resumed || !uiLive()) return;
        edits.result.setValue(null);
        edits.busy = false;
        selected.removeAll(result.completed);
        // Never allow a stale row to send or reorder an already removed file.
        if (!result.completed.isEmpty()) {
            pendingScroll = padLayout.onSaveInstanceState();
            catalog = null;
            padAll.clear();
            padShown.clear();
            padAdapter.notifyDataSetChanged();
        }
        scanPad();
        if (selected.isEmpty()) exitSelection();
        else updateSelection();
        if (!result.errors.isEmpty()) showError(android.text.TextUtils.join("\n", result.errors));
    }

    private void toggleSelection(String file) {
        if (!selecting) {
            com.google.android.material.appbar.AppBarLayout header = findViewById(R.id.pad_header);
            header.setExpanded(true, true);
        }
        selecting = true;
        if (!selected.add(file)) selected.remove(file);
        updateSelection();
    }

    private void exitSelection() {
        selecting = false;
        selected.clear();
        updateSelection();
    }

    private void updateSelection() {
        selectionBack.setEnabled(selecting);
        categoryAction.setText(selecting ? R.string.category_assign : R.string.categories);
        categoryAction.setEnabled(!edits.busy && (!selecting || !selected.isEmpty()));
        toolbar.setTitleTextAppearance(this, selecting
            ? com.google.android.material.R.style.TextAppearance_Material3_TitleSmall
            : com.google.android.material.R.style.TextAppearance_Material3_TitleLarge);
        toolbar.setTitle(selecting ? getString(R.string.selection_count, selected.size())
            : getString(R.string.app_name));
        toolbar.setNavigationIcon(selecting ? androidx.appcompat.content.res.AppCompatResources.getDrawable(this, R.drawable.ic_close) : null);
        toolbar.setNavigationIconTint(com.google.android.material.color.MaterialColors.getColor(
            toolbar, com.google.android.material.R.attr.colorOnSurface));
        toolbar.setNavigationContentDescription(selecting ? getString(R.string.selection_close) : null);
        toolbar.getMenu().findItem(R.id.settings).setVisible(!selecting);
        toolbar.getMenu().findItem(R.id.pad_sort).setVisible(!selecting && padPage.getVisibility() == View.VISIBLE);
        toolbar.getMenu().findItem(R.id.pad_edit).setVisible(selecting && selected.size() == 1)
            .setEnabled(!edits.busy);
        toolbar.getMenu().findItem(R.id.pad_rename).setVisible(selecting && selected.size() == 1)
            .setEnabled(!edits.busy);
        toolbar.getMenu().findItem(R.id.pad_delete).setVisible(selecting && !selected.isEmpty())
            .setEnabled(!edits.busy);
        findViewById(R.id.selection_sort).setVisibility(selecting ? View.VISIBLE : View.GONE);
        findViewById(R.id.pad_add).setVisibility(selecting || keyboardVisible || edits.busy
            ? View.GONE : View.VISIBLE);
        if (selecting) {
            padSeeking = false;
            gestureTrack = null;
        }
        renderPadPlayer();
        updateToolbar();
        refreshPadRows();
    }

    private void rebuildCategories() {
        LinearLayout row = findViewById(R.id.category_chips);
        row.removeAllViews();
        List<String> ids = categories.ids(padCollator());
        if (ids.isEmpty()) return;
        ids.add(PadCategories.UNASSIGNED);
        for (String id : ids) {
            Chip chip = (Chip) getLayoutInflater().inflate(R.layout.item_category, row, false);
            chip.setText(id.isEmpty() ? getString(R.string.category_none) : categories.title(id));
            chip.setChecked(id.equals(categoryFilter));
            chip.setOnClickListener(v -> {
                categoryFilter = chip.isChecked() ? id : null;
                for (int i = 0; i < row.getChildCount(); i++) {
                    if (row.getChildAt(i) != chip) ((Chip) row.getChildAt(i)).setChecked(false);
                }
                loadPad();
            });
            row.addView(chip);
            if (chip.isChecked()) {
                chip.post(() -> {
                    if (chip.getParent() == row && chip.isChecked()) {
                        chip.requestRectangleOnScreen(new android.graphics.Rect(0, 0,
                            chip.getWidth(), chip.getHeight()), true);
                    }
                });
            }
        }
    }

    private void showCategories() {
        if (dragging || edits.busy) return;
        boolean assign = selecting && !selected.isEmpty();
        List<String> ids = categories.ids(padCollator());
        if (assign) ids.add(PadCategories.UNASSIGNED);
        String[] labels = new String[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            labels[i] = id.isEmpty() ? getString(R.string.category_none) : categories.title(id);
        }
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
            .setTitle(assign ? R.string.category_choose : R.string.categories)
            .setPositiveButton(R.string.category_new, (d, w) -> editCategory(null, assign))
            .setNegativeButton(R.string.cancel, null);
        if (ids.isEmpty()) dialog.setMessage(R.string.category_intro);
        else dialog.setItems(labels, (d, i) -> {
            String id = ids.get(i);
            if (assign) assignCategory(id);
            else manageCategory(id);
        });
        dialog.show();
    }

    private void assignCategory(String id) {
        if (!selecting || selected.isEmpty() || edits.busy || !categories.exists(id)) return;
        int count = selected.size();
        categories.assign(selected, id);
        exitSelection();
        loadPad();
        notifyUser(getString(R.string.category_done, count));
    }

    private void manageCategory(String id) {
        new MaterialAlertDialogBuilder(this)
            .setTitle(categories.title(id))
            .setItems(new String[]{getString(R.string.pad_rename), getString(R.string.delete_sound)},
                (d, which) -> {
                    if (which == 0) editCategory(id, false);
                    else new MaterialAlertDialogBuilder(this)
                        .setMessage(getString(R.string.category_remove, categories.title(id)))
                        .setPositiveButton(R.string.delete_sound, (dialog, button) -> {
                            categories.delete(id);
                            if (id.equals(categoryFilter) || categories.ids(padCollator()).isEmpty()) {
                                categoryFilter = null;
                            }
                            rebuildCategories();
                            loadPad();
                        })
                        .setNegativeButton(R.string.cancel, null).show();
                })
            .setNegativeButton(R.string.cancel, null).show();
    }

    private void editCategory(String id, boolean assign) {
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
        TextInputLayout field = new TextInputLayout(builder.getContext());
        field.setPadding(dp(24), dp(8), dp(24), 0);
        field.setHint(getString(R.string.category_name));
        EditText input = new com.google.android.material.textfield.TextInputEditText(builder.getContext());
        input.setSingleLine(true);
        input.setFilters(new android.text.InputFilter[]{ new android.text.InputFilter.LengthFilter(32) });
        if (id != null) {
            input.setText(categories.title(id));
            input.selectAll();
        }
        field.addView(input);
        androidx.appcompat.app.AlertDialog dialog = builder
            .setTitle(id == null ? R.string.category_new : R.string.pad_rename)
            .setView(field)
            .setPositiveButton(R.string.category_save, null)
            .setNegativeButton(R.string.cancel, null).show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = input.getText().toString().trim();
            if (name.matches("[\\s\\p{Z}]*")) {
                field.setError(getString(R.string.category_empty));
                return;
            }
            String saved = name.equalsIgnoreCase(getString(R.string.category_none))
                ? null : categories.save(id, name);
            if (saved == null) {
                field.setError(getString(R.string.category_exists));
                return;
            }
            dialog.dismiss();
            rebuildCategories();
            if (assign) assignCategory(saved);
        });
    }

    private void confirmDelete() {
        List<String> files = new ArrayList<>(selected);
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_sound)
            .setMessage(getString(R.string.pad_delete_count, files.size()))
            .setPositiveButton(R.string.delete_sound, (dialog, which) -> editFiles(files, null, null))
            .setNegativeButton(R.string.cancel, null)
            .show();
    }

    private boolean inCall(String file) {
        String name = "pad_" + file;
        return (remote.active && name.equals(remote.name))
            || (confirmed.active && name.equals(confirmed.name));
    }

    private void renameDialog(String file) {
        if (inCall(file)) {
            notifyUser(getString(R.string.pad_busy));
            return;
        }
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
        TextInputLayout field = new TextInputLayout(builder.getContext());
        field.setPadding(dp(24), dp(8), dp(24), 0);
        field.setHint(getString(R.string.pad_new_name));
        EditText input = new com.google.android.material.textfield.TextInputEditText(field.getContext());
        input.setSingleLine(true);
        input.setText(padDisplayName(file));
        input.setFilters(new android.text.InputFilter[] { new android.text.InputFilter.LengthFilter(80) });
        input.selectAll();
        field.addView(input);
        androidx.appcompat.app.AlertDialog dialog = builder.setTitle(R.string.pad_rename)
            .setView(field)
            .setPositiveButton(R.string.pad_rename, null)
            .setNegativeButton(R.string.cancel, null).show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String label = input.getText().toString().trim();
            if (label.matches("[\\s\\p{Z}]*")) {
                field.setError(getString(R.string.pad_empty_name));
                return;
            }
            String name = sanitizeName(label) + file.substring(stripExt(file).length());
            if (inCall(file)) {
                field.setError(getString(R.string.pad_busy));
                return;
            }
            if (conflicts(file, name, label, padAll)) {
                field.setError(getString(R.string.pad_name_taken));
                return;
            }
            dialog.dismiss();
            editFiles(Collections.singletonList(file), name, label);
        });
    }

    private boolean conflicts(String file, String name, String label, List<String> files) {
        for (String other : files) {
            if (file.equals(other)) continue;
            if (name.equals(other) || padDisplayName(other).equalsIgnoreCase(label)
                    || stripExt(other).equalsIgnoreCase(stripExt(name))) return true;
        }
        return false;
    }

    private void editFiles(List<String> files, String newName, String label) {
        if (!selecting || edits.busy) return;
        edits.busy = true;
        if (files.contains(padCurrent)) closePreviewQuiet();
        updateSelection();
        FILE_WRITES.execute(() -> {
            EditResult result = new EditResult();
            for (String file : files) {
                String error;
                try {
                    error = editFile(file, newName, label);
                } catch (RuntimeException failed) {
                    error = getString(R.string.pad_local_error);
                }
                if (error == null) result.completed.add(file);
                else result.errors.add(getString(R.string.pad_failed, padDisplayName(file), error));
            }
            edits.result.postValue(result);
        });
    }

    private static String dialerPath(String file) {
        return FileOperations.quote(CUSTOM_DIR + "/pad_" + file);
    }

    private static String moveCommand(String from, String to) {
        String src = dialerPath(from), dest = dialerPath(to);
        return "test -f " + src + " && test ! -L " + src
            + " && test ! -e " + dest + " && test ! -L " + dest
            + " && mv -n " + src + " " + dest + " && test ! -e " + src + " && test -f " + dest;
    }

    // FILE_WRITES serializes edits with imports. Do not hold ORDER_LOCK while waiting for root.
    private String editFile(String file, String newName, String label) {
        if (!FileOperations.padName(file) || (newName != null && !FileOperations.padName(newName)))
            return getString(R.string.pad_local_error);
        File source = new File(padDir(), file);
        if (!source.isFile() || Files.isSymbolicLink(source.toPath()))
            return getString(R.string.pad_local_error);
        boolean rename = newName != null;
        boolean move = rename && !file.equals(newName);
        if (rename) {
            if (conflicts(file, newName, label, listPadFiles())) return getString(R.string.pad_name_taken);
            RemoteState latest = RemoteState.parse(runSuRead("cat " + CUSTOM_DIR + "/state 2>/dev/null"));
            if (latest != null && fresh(latest) && latest.active && ("pad_" + file).equals(latest.name))
                return getString(R.string.pad_busy);
        }
        String path = dialerPath(file);
        if (!rename || move) {
            String cmd = move ? moveCommand(file, newName)
                : "rm -f " + path + " && test ! -e " + path;
            if (move) {
                String dest = dialerPath(newName);
                cmd = "if [ -e " + dest + " ] || [ -L " + dest
                    + " ]; then echo EXISTS; else " + cmd + "; fi";
            }
            RootExecutor.Result result = RootExecutor.run(this, cmd);
            if (result.error != null) return getString(R.string.pad_remote_error, result.error);
            if (move && "EXISTS".equals(result.output.trim())) return getString(R.string.pad_name_taken);
        }

        // Keep the original local name visible until the dialer operation has succeeded.
        synchronized (ORDER_LOCK) {
            List<String> order = manualOrder(listPadFiles(), false);
            int index = order.indexOf(file);
            try {
                if (index < 0) throw new IOException();
                if (move) Files.move(source.toPath(), new File(padDir(), newName).toPath());
                if (!rename) Files.delete(source.toPath());
            } catch (IOException | SecurityException failed) {
                index = -1;
            }
            if (index >= 0) {
                boolean favorite = prefs.getBoolean(FAVORITE_PREFIX + file, false);
                SharedPreferences.Editor change = prefs.edit().remove("pad_label_" + file)
                    .remove(FAVORITE_PREFIX + file);
                if (rename) {
                    order.set(index, newName);
                    if (favorite) change.putBoolean(FAVORITE_PREFIX + newName, true);
                    change.putString("pad_label_" + newName, label);
                } else {
                    order.remove(index);
                }
                categories.onFileEdited(change, file, newName);
                change.putString(KEY_PAD_ORDER, new JSONArray(order).toString()).apply();
                return null;
            }
        }
        String rollback = null;
        if (move) rollback = runSu(moveCommand(newName, file));
        else if (!rename && source.isFile()) rollback = runSu(FileOperations.directory()
            + FileOperations.publish(source.getAbsolutePath(), CUSTOM_DIR + "/pad_" + file, false));
        return getString(rollback == null ? R.string.pad_local_error : R.string.pad_rollback_error);
    }

    private boolean isPadPlaying() {
        try {
            return padPrepared && padPlayer != null && padPlayer.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    private final Runnable padTick = new Runnable() {
        @Override
        public void run() {
            if (!resumed || !uiLive()) return;
            expireRemote();
            long now = SystemClock.elapsedRealtime();
            long pollEvery = remote.active || now < padCommandHoldUntil ? 500
                : remote.ready || !remote.known ? 1000 : 2000;
            if (padPage != null && padPage.getVisibility() == View.VISIBLE
                    && now - lastRemotePoll >= pollEvery) {
                pollRemoteState();
            }
            renderPadPlayer();
            // The prepared callback and tab switch restart updates when needed.
            if (padPage.getVisibility() != View.VISIBLE && !emojiPrepared) return;
            long delay = emojiVisible() ? 200
                : (isPadPlaying() || (remote.known && remote.active)) ? 250 : 1000;
            padHandler.postDelayed(this, delay);
        }
    };

    private void pollRemoteState() {
        if (stateRead != null || !resumed || emojiVisible()) return;
        lastRemotePoll = SystemClock.elapsedRealtime();
        int generation = ++readGeneration;
        Object token = pollToken;
        stateRead = STATE_READS.submit(() -> {
            String out = runSuRead("cat " + CUSTOM_DIR + "/state 2>/dev/null");
            final RemoteState parsed = RemoteState.parse(out);
            runOnUiThread(() -> {
                if (generation != readGeneration) return;
                stateRead = null;
                if (!resumed || !uiLive() || token != pollToken) return;
                if (parsed != null && fresh(parsed)) {
                    applyRemoteState(parsed);
                } else if (confirmed.known) {
                    expireRemote();
                } else {
                    // No previous connection to lose on a new screen.
                    renderPadPlayer();
                }
            });
        });
    }

    private static boolean fresh(RemoteState state) {
        long age = state.wire == null ? System.currentTimeMillis() - state.updated
                : SystemClock.elapsedRealtime() - state.wire.elapsed;
        return age >= -1000 && age <= (state.active || state.ready ? 3000 : 12000);
    }

    // A resumed screen must read the dialer again before enabling a send.
    private void resetRemote() {
        readGeneration++;
        if (stateRead != null) stateRead.cancel(true);
        stateRead = null;
        pollToken = new Object();
        lastRemotePoll = 0;
        pendingCommand = 0;
        padCommandHoldUntil = 0;
        confirmed.copyFrom(new RemoteState());
        remote.copyFrom(confirmed);
        stateLost = false;
    }

    private void expireRemote() {
        if (stateLost || !confirmed.known) return;
        if (fresh(confirmed) && SystemClock.elapsedRealtime() - lastStateElapsed <=
                (confirmed.active || confirmed.ready ? 3000 : 12000)) return;
        stateLost = true;
        pendingCommand = 0;
        padCommandHoldUntil = 0;
        remote.copyFrom(new RemoteState());
        if (mirrored) closePreviewQuiet();
        // Keep a single live status. A Snackbar could outlast recovery.
        renderPadPlayer();
        refreshPadRows();
    }

    private void applyRemoteState(RemoteState state) {
        PadProtocol.State wire = state.wire;
        PadProtocol.State previous = confirmed.wire;
        boolean changed = previous == null ? wire != null : wire == null || !previous.session.equals(wire.session);
        if (!changed && wire != null && !"-".equals(wire.session) && wire.revision < previous.revision) return;
        long now = SystemClock.elapsedRealtime();
        if (changed) {
            pendingCommand = 0;
            padCommandHoldUntil = 0;
            pollToken = new Object();
            if (mirrored) closePreviewQuiet();
        } else if (pendingCommand != 0 && wire != null) {
            boolean timedOut = now >= padCommandHoldUntil;
            boolean answered = wire.ack == pendingCommand && !"running".equals(wire.result);
            if (answered || wire.ack > pendingCommand || timedOut || !state.ready) {
                pendingCommand = 0;
                padCommandHoldUntil = 0;
                if (answered && "rejected".equals(wire.result)) notifyUser(getString(R.string.command_rejected));
                else if ((answered && "expired".equals(wire.result))
                        || (!answered && state.ready && timedOut))
                    notifyUser(getString(R.string.command_expired));
            }
        }
        if (!confirmed.known || changed || (wire != null ? wire.revision != previous.revision
                : state.updated != confirmed.updated)) {
            lastStateElapsed = SystemClock.elapsedRealtime();
        } else if (stateLost) {
            return;
        }
        stateLost = false;
        confirmed.copyFrom(state);
        boolean wasDim = !remote.ready;
        if (!state.ready) {
            padCommandHoldUntil = 0;
            remote.copyFrom(state);
            remote.active = remote.playing = remote.paused = false;
        } else if (now >= padCommandHoldUntil) {
            remote.copyFrom(state);
        } else if (state.known) {
            // A command is in flight; keep the optimistic playback state but
            // refresh whether the dialer is ready.
            remote.known = true;
            remote.ready = state.ready;
        }
        boolean dim = !remote.ready;
        syncLocalWithRemote();
        renderPadPlayer();
        if (wasDim != dim) {
            refreshPadRows();
        }
    }

    /**
     * Keeps the local preview in step with the dialer while remote playback is
     * the source of truth. A difference below 300 ms is inaudible and ignored.
     */
    private void syncLocalWithRemote() {
        if (!mirrored) return;
        if (!remote.known || !remote.active || padPlayer == null || !localMatchesRemote()) {
            closePreviewQuiet();
            refreshPadRows();
            return;
        }
        if (!padPrepared) return;
        long rpos = remotePositionNow();
        try {
            if (remote.playing) {
                if (!padPlayer.isPlaying()) {
                    padPlayer.start();
                }
                int lpos = padPlayer.getCurrentPosition();
                if (Math.abs(lpos - rpos) > 300) {
                    padPlayer.seekTo((int) rpos);
                }
            } else if (remote.paused) {
                if (padPlayer.isPlaying()) {
                    padPlayer.pause();
                }
                int lpos = padPlayer.getCurrentPosition();
                if (Math.abs(lpos - rpos) > 300) {
                    padPlayer.seekTo((int) rpos);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private long remotePositionNow() {
        long shown = remote.pos;
        if (remote.playing && remote.updated > 0) {
            long elapsed = stateLost ? 0 : remote.wire == null ? System.currentTimeMillis() - remote.updated
                    : SystemClock.elapsedRealtime() - remote.positionTick;
            if (elapsed > 0) {
                shown += elapsed;
            }
        }
        if (remote.dur > 0) {
            shown = Math.min(remote.dur, shown);
        }
        return Math.max(0, shown);
    }

    private boolean localMatchesRemote() {
        return padPlayer != null && padCurrent != null && remote.name != null
            && remote.name.equals("pad_" + padCurrent);
    }

    /**
     * The mini-player has one source of position: the dialer state while the
     * call playback is active, otherwise the local preview player.
     */
    private void renderPadPlayer() {
        if (padPlayerView == null) {
            return;
        }
        if (!emojiVisible() && padPage.getVisibility() != View.VISIBLE) {
            padPlayerView.setVisibility(View.GONE);
            return;
        }
        if (emojiVisible()) {
            renderEmojiPlayer();
            return;
        }
        TextView status = findViewById(R.id.call_status);
        String message = edits.busy ? getString(R.string.pad_working)
            : selecting ? getString(R.string.selection_hint)
            : stateLost ? getString(R.string.dialer_unavailable)
            : !remote.known ? getString(R.string.waiting_for_dialer)
            : !remote.ready ? getString(R.string.preview_hint)
            : getString(R.string.send_hint);
        if (!message.contentEquals(status.getText())) status.setText(message);
        if (keyboardVisible || selecting) {
            padPlayerView.setVisibility(View.GONE);
            findViewById(R.id.pad_reopen).setVisibility(View.GONE);
            return;
        }
        if (padSeeking && !java.util.Objects.equals(gestureTrack, selectedTrack())) touchCancelled = true;
        boolean remoteOn = remote.known && remote.active && !previewOnly();
        findViewById(R.id.pad_reopen).setVisibility(remotePanelHidden && (remoteOn || padPlayer != null)
            ? View.VISIBLE : View.GONE);
        if (remoteOn) {
            if (remotePanelHidden) {
                padPlayerView.setVisibility(View.GONE);
                padSeeking = false;
                return;
            }
            padPlayerView.setVisibility(View.VISIBLE);
            padTitle.setText(displayPadName(remote.name));
            long dur = Math.max(0, remote.dur);
            long pos = remotePositionNow();
            updateSlider(pos, dur, remote.playing);
            padToggle.setEnabled(remote.ready && canTrimRemote());
            padStop.setEnabled(true);
            padSeek.setEnabled(remote.ready && canTrimRemote());
            return;
        }
        if (padPlayer != null) {
            if (remotePanelHidden) {
                padPlayerView.setVisibility(View.GONE);
                padSeeking = false;
                return;
            }
            padPlayerView.setVisibility(View.VISIBLE);
            int dur = 0;
            int pos = 0;
            if (padPrepared) {
                try {
                    dur = Math.max(0, padPlayer.getDuration());
                    pos = Math.max(0, padPlayer.getCurrentPosition());
                } catch (IllegalStateException ignored) {}
            }
            if (dur > 0) {
                pos = Math.min(pos, dur);
            }
            padTitle.setText(padDisplayName(padCurrent == null ? "" : padCurrent));
            updateSlider(pos, dur, isPadPlaying());
            padToggle.setEnabled(padPrepared);
            padStop.setEnabled(true);
            padSeek.setEnabled(dur > 0);
            return;
        }
        padPlayerView.setVisibility(View.GONE);
        padSeeking = false;
        updateToolbar();
    }

    private String displayPadName(String name) {
        if (name == null) {
            return "";
        }
        if (name.startsWith("pad_")) {
            name = name.substring(4);
        }
        return padDisplayName(name);
    }

    private static String fmtTime(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void setupPadPlayer() {
        padPlayerView = findViewById(R.id.pad_player);
        padPlayerView.addOnLayoutChangeListener((v, a, b, c, d, e, f, g, h) -> updateToolbar());
        padSeek = findViewById(R.id.pad_seek);
        padTitle = findViewById(R.id.pad_title);
        padTime = findViewById(R.id.pad_time);
        padToggle = findViewById(R.id.pad_toggle);
        padStop = findViewById(R.id.pad_stop);
        padToggle.setIconResource(R.drawable.ic_play);
        padToggle.setOnClickListener(v -> {
            if (emojiVisible()) controlEmoji(false);
            else remoteToggle();
        });
        padStop.setOnClickListener(v -> {
            if (emojiVisible()) {
                controlEmoji(true);
            } else if (previewOnly()) {
                closePreviewQuiet();
                refreshPadRows();
            } else if (remote.ready && remote.active) sendStop();
        });
        MaterialButton reopen = findViewById(R.id.pad_reopen);
        reopen.setText(getString(R.string.show_player));
        reopen.setOnClickListener(v -> {
            remotePanelHidden = false;
            renderPadPlayer();
        });
        findViewById(R.id.pad_close).setOnClickListener(v -> {
            if (emojiVisible()) {
                closeEmoji();
                return;
            }
            remotePanelHidden = true;
            padSeeking = false;
            renderPadPlayer();
            updateToolbar();
        });
        padSeek.setContentDescription(getString(R.string.seek));
        padStop.setContentDescription(getString(R.string.stop));
        findViewById(R.id.pad_close).setContentDescription(getString(R.string.hide_player));
        padSeek.setLabelFormatter(value -> fmtTime(Math.round((double) value * currentPadDuration())));
        padSeek.addOnChangeListener((slider, value, fromUser) -> {
            if (!fromUser || touchCancelled) return;
            long dur = padSeeking ? gestureDuration : currentPadDuration();
            if (dur <= 0) return;
            long pos = Math.round(dur * (double) value);
            padTime.setText(getString(R.string.time_position, fmtTime(pos), fmtTime(dur)));
            if (!padSeeking) seekSelected(pos); // keyboard or accessibility action
        });
        padSeek.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                touchCancelled = true;
                padSeeking = false;
                v.post(() -> {
                    touchCancelled = false;
                    renderPadPlayer();
                });
            }
            return false;
        });
        padSeek.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(Slider slider) {
                gestureTrack = selectedTrack();
                gestureDuration = currentPadDuration();
                touchCancelled = false;
                padSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(Slider slider) {
                boolean valid = padSeeking && !touchCancelled && gestureDuration > 0
                    && java.util.Objects.equals(gestureTrack, selectedTrack());
                padSeeking = false;
                touchCancelled = false;
                if (valid) seekSelected(Math.round((double) slider.getValue() * gestureDuration));
                renderPadPlayer();
            }
        });
    }

    private String selectedTrack() {
        if (emojiVisible()) return "emoji/" + emojiGeneration;
        if (previewOnly()) return "local/" + padCurrent;
        if (!remote.active) return null;
        return remote.wire == null ? remote.name + "/" + remote.start : remote.wire.session + "/" + remote.track;
    }

    private void updateSlider(long pos, long dur, boolean playing) {
        if (!padSeeking) {
            float value = dur <= 0 ? 0f : Math.min(1f, Math.max(0f, pos / (float) dur));
            if (padSeek.getValue() != value) padSeek.setValue(value);
            padTime.setText(getString(R.string.time_position, fmtTime(pos), fmtTime(dur)));
        }
        padToggle.setIconResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        padToggle.setContentDescription(playing ? getString(R.string.pause) : getString(R.string.play));
    }

    private void seekSelected(long progress) {
        if (emojiVisible()) {
            if (emojiPrepared && player != null) {
                try { player.seekTo(progress, MediaPlayer.SEEK_CLOSEST); }
                catch (IllegalStateException error) { closeEmoji(); }
            }
            return;
        }
        if (previewOnly()) {
            if (!padPrepared) return;
            try { padPlayer.seekTo(progress, MediaPlayer.SEEK_PREVIOUS_SYNC); } catch (IllegalStateException ignored) {}
        } else if (remote.active && remote.ready && canTrimRemote()) {
            sendSeek(progress);
        }
    }

    private long currentPadDuration() {
        if (emojiVisible()) {
            try { return emojiPrepared && player != null ? Math.max(0, player.getDuration()) : 0; }
            catch (IllegalStateException error) { return 0; }
        }
        if (remote.known && remote.active && !previewOnly()) {
            return Math.max(0, remote.dur);
        }
        if (padPrepared && padPlayer != null) {
            try {
                return Math.max(0, padPlayer.getDuration());
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    private void remoteToggle() {
        if (!previewOnly() && remote.active && remote.ready) {
            if (remote.playing) {
                sendPause();
            } else {
                sendResume();
            }
            return;
        }
        if (padPrepared && padPlayer != null) {
            try {
                if (padPlayer.isPlaying()) {
                    padPlayer.pause();
                } else {
                    padPlayer.start();
                }
            } catch (Exception ignored) {
            }
            renderPadPlayer();
            refreshPadRows();
        }
    }

    private void togglePreview(String file) {
        if (padPlayer != null && file.equals(padCurrent)) {
            closePreviewQuiet();
            refreshPadRows();
            return;
        }
        startPreview(file);
    }

    private void startPreview(String file) {
        startPreview(file, 0);
    }

    private void startPreview(String file, long startMs) {
        closePreviewQuiet();
        File f = new File(padDir(), file);
        if (!f.exists()) {
            return;
        }
        try {
            MediaPlayer mp = new MediaPlayer();
            padPlayer = mp;
            mp.setOnErrorListener((m, what, extra) -> {
                if (m == padPlayer) {
                    closePreviewQuiet();
                    refreshPadRows();
                }
                return true;
            });
            mp.setOnCompletionListener(m -> {
                if (m != padPlayer) return;
                closePreviewQuiet();
                refreshPadRows();
            });
            mp.setDataSource(f.getAbsolutePath());
            mp.setOnPreparedListener(m -> {
                if (m != padPlayer || !resumed || !uiLive()) return;
                padPrepared = true;
                try {
                    if (mirrored) {
                        // Pause, seek or stop may have arrived while preparing.
                        syncLocalWithRemote();
                    } else {
                        if (startMs > 0) m.seekTo((int) startMs);
                        m.start();
                    }
                } catch (IllegalStateException error) {
                    closePreviewQuiet();
                    notifyUser(getString(R.string.play_failed));
                }
                renderPadPlayer();
                refreshPadRows();
            });
            padCurrent = file;
            mp.prepareAsync();
            remotePanelHidden = false;
            renderPadPlayer();
            refreshPadRows();
            padHandler.removeCallbacks(padTick);
            padHandler.post(padTick);
        } catch (Exception e) {
            closePreviewQuiet();
            notifyUser(getString(R.string.play_failed));
        }
    }

    private void closePreviewQuiet() {
        padPrepared = false;
        if (padPlayer != null) {
            try {
                padPlayer.release();
            } catch (Exception ignored) {
            }
            padPlayer = null;
        }
        mirrored = false;
        padCurrent = null;
        renderPadPlayer();
    }

    private void refreshPadRows() {
        if (dragging) {
            reloadAfterDrag = true;
            return;
        }
        if (padAdapter != null) {
            padAdapter.notifyDataSetChanged();
        }
    }

    private void showError(String err) {
        if (!uiLive() || !resumed) return;
        android.util.Log.e("DialerPatchApp", "operation failed");
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(err);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(24), dp(12), dp(24), dp(12));
        sv.addView(tv);
        new MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.failed))
            .setView(sv)
            .setPositiveButton(android.R.string.ok, null)
            .show();
    }

    private String runSu(String cmd) {
        return RootExecutor.run(this, cmd).error;
    }

    private void syncInterruptMode() {
        InterruptMode.WRITES.execute(() -> {
            boolean desired = prefs.getBoolean(InterruptMode.PREFS_KEY, true);
            String error = runSu(FileOperations.syncSetting(InterruptMode.FILE_NAME,
                InterruptMode.FILE_VALUE, desired));
            if (error == null && !prefs.contains(InterruptMode.PREFS_KEY)) {
                prefs.edit().putBoolean(InterruptMode.PREFS_KEY, desired).apply();
            } else if (error != null) {
                android.util.Log.w("DialerPatchApp", "mode sync failed");
                return;
            }
            if (runSu(FileOperations.syncSetting(InterruptMode.CHIP, "1",
                    prefs.getBoolean(InterruptMode.CHIP, false))) != null) {
                android.util.Log.w("DialerPatchApp", "chip sync failed");
            }
        });
    }
}
