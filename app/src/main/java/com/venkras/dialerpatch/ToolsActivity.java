package com.venkras.dialerpatch;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public final class ToolsActivity extends AppCompatActivity {
    static final String DIAGNOSTICS = "diagnostics";
    private static final int EXPORT = 10, IMPORT = 11, IDLE = -1;
    private Jobs jobs;
    private boolean diagnostic;
    private final OnBackPressedCallback blockBack = new OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() {
            Appearance.message(ToolsActivity.this, getString(R.string.backup_working), null);
        }
    };

    public static final class Jobs extends ViewModel {
        final MutableLiveData<Integer> result = new MutableLiveData<>();
        volatile LibraryBackup pending;
        volatile String report;
        boolean busy;

        void start(Context context, int action, Uri uri) {
            if (busy) return;
            busy = true;
            result.setValue(0);
            Context app = context.getApplicationContext();
            // Wait for earlier settings and import writes before taking the snapshot.
            InterruptMode.WRITES.execute(() -> {
                try {
                    int message = MainActivity.FILE_WRITES.submit(() -> execute(app, action, uri)).get();
                    result.postValue(message);
                } catch (Exception error) { result.postValue(R.string.backup_failed); }
            });
        }

        private int execute(Context app, int action, Uri uri) {
            try {
                if (action == R.id.diag_refresh) {
                    report = DiagnosticReport.read(app);
                    return R.string.diagnostics;
                }
                if (!LibraryBackup.recover(app)) return R.string.restore_recovery;
                if (action == EXPORT) {
                    new LibraryBackup(app).exportTo(uri);
                    return R.string.backup_success;
                }
                if (action == IMPORT) {
                    pending = new LibraryBackup(app);
                    pending.inspect(uri);
                    return R.string.restore_confirm;
                }
                pending.restore();
                pending = null;
                return R.string.restore_success;
            } catch (Exception error) {
                cancel();
                if (action == IMPORT) return R.string.backup_invalid;
                if (action == R.id.restore_backup) {
                    return app.getSharedPreferences("settings", 0).contains(LibraryBackup.PENDING)
                        ? R.string.restore_recovery : R.string.restore_failed;
                }
                return action == R.id.diag_refresh ? R.string.diag_unknown : R.string.backup_failed;
            }
        }

        void cancel() {
            LibraryBackup old = pending;
            pending = null;
            if (old != null) MainActivity.FILE_WRITES.execute(old::discard);
        }

        @Override protected void onCleared() {
            InterruptMode.WRITES.execute(this::cancel);
        }
    }

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(Appearance.localized(base));
    }

    @Override protected void onCreate(Bundle state) {
        Appearance.applyNightMode(getSharedPreferences("settings", 0));
        super.onCreate(state);
        Appearance.applyBeforeContent(this, getSharedPreferences("settings", 0));
        setContentView(R.layout.activity_tools);
        Appearance.applyInsets(this);
        jobs = new ViewModelProvider(this).get(Jobs.class);
        diagnostic = getIntent().getBooleanExtra(DIAGNOSTICS, false);
        MaterialToolbar toolbar = findViewById(R.id.tools_toolbar);
        toolbar.setTitle(diagnostic ? R.string.diagnostics : R.string.backup);
        toolbar.setNavigationContentDescription(R.string.back);
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        getOnBackPressedDispatcher().addCallback(this, blockBack);
        findViewById(R.id.backup_panel).setVisibility(diagnostic ? View.GONE : View.VISIBLE);
        findViewById(R.id.diag_panel).setVisibility(diagnostic ? View.VISIBLE : View.GONE);
        findViewById(R.id.create_backup).setOnClickListener(v -> pick(true));
        findViewById(R.id.restore_backup).setOnClickListener(v -> pick(false));
        findViewById(R.id.diag_refresh).setOnClickListener(v -> jobs.start(this, R.id.diag_refresh, null));
        findViewById(R.id.diag_copy).setOnClickListener(v -> {
            if (jobs.report == null) return;
            getSystemService(ClipboardManager.class).setPrimaryClip(
                ClipData.newPlainText(getString(R.string.diagnostics), jobs.report));
            Appearance.message(this, getString(R.string.diag_copied), null);
        });
        jobs.result.observe(this, this::render);
        if (diagnostic && jobs.result.getValue() == null) jobs.start(this, R.id.diag_refresh, null);
    }

    private void pick(boolean export) {
        Intent intent = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(export ? "application/zip" : "*/*");
        if (export) intent.putExtra(Intent.EXTRA_TITLE, "DialerPatch-" + System.currentTimeMillis() + ".zip");
        try { startActivityForResult(intent, export ? EXPORT : IMPORT); }
        catch (RuntimeException unavailable) { Appearance.message(this, getString(R.string.backup_failed), null); }
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (code != RESULT_OK || data == null || data.getData() == null
                || (request != EXPORT && request != IMPORT)) return;
        if (!"content".equals(data.getData().getScheme())) {
            Appearance.message(this, getString(R.string.backup_invalid), null);
            return;
        }
        jobs.start(this, request, data.getData());
    }

    private void render(int message) {
        boolean busy = message == 0;
        jobs.busy = busy;
        blockBack.setEnabled(busy && !diagnostic);
        findViewById(R.id.tools_progress).setVisibility(busy ? View.VISIBLE : View.GONE);
        for (int id : new int[]{R.id.create_backup, R.id.restore_backup, R.id.diag_refresh})
            findViewById(id).setEnabled(!busy);
        findViewById(R.id.diag_copy).setEnabled(!busy && jobs.report != null);
        if (jobs.report != null) ((TextView) findViewById(R.id.diag_text)).setText(jobs.report);
        if (busy || message == IDLE || message == R.string.diagnostics) return;
        if (message == R.string.restore_confirm && jobs.pending != null) {
            new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.restore_backup)
                .setMessage(getString(message, jobs.pending.sounds, jobs.pending.emoji))
                .setPositiveButton(R.string.restore_replace, (d, w) -> jobs.start(this, R.id.restore_backup, null))
                .setNegativeButton(R.string.cancel, (d, w) -> jobs.cancel())
                .setOnCancelListener(d -> jobs.cancel()).show();
        } else if (message == R.string.restore_success || message == R.string.restore_recovery) {
            String notice = getString(message);
            if (message == R.string.restore_recovery) notice += "\n\n" + LibraryBackup.details(this);
            new MaterialAlertDialogBuilder(this).setMessage(notice).setCancelable(false)
                .setPositiveButton(android.R.string.ok, (d, w) -> startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK))).show();
        } else if (message != R.string.restore_confirm) {
            String description = getString(message);
            if (message == R.string.restore_failed) description += "\n\n" + LibraryBackup.details(this);
            new MaterialAlertDialogBuilder(this).setMessage(description)
                .setPositiveButton(android.R.string.ok, null)
                .setOnDismissListener(d -> {
                    if (!isChangingConfigurations() && !isFinishing()) jobs.result.setValue(IDLE);
                }).show();
        }
    }
}
