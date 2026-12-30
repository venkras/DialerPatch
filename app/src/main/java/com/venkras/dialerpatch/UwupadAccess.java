package com.venkras.dialerpatch;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.LifecycleOwner;

final class UwupadAccess {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    static void show(SettingsActivity a) {
        Context app = a.getApplicationContext();
        boolean saved = UwupadKey.exists(a);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * a.getResources().getDisplayMetrics().density);
        body.setPadding(padding, padding / 2, padding, 0);
        TextInputLayout field = new TextInputLayout(a);
        field.setHint(a.getString(R.string.uw_token));
        TextInputEditText input = new TextInputEditText(a);
        input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(512)});
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setSaveEnabled(false);
        field.addView(input);
        body.addView(field);
        com.google.android.material.button.MaterialButton web = new com.google.android.material.button.MaterialButton(
                a, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        web.setText(R.string.uw_open);
        web.setOnClickListener(v -> {
            try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://v0.uwupad.me/"))); }
            catch (RuntimeException missing) { field.setError(a.getString(R.string.uw_network)); }
        });
        body.addView(web);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(a)
                .setTitle(saved ? R.string.uw_replace : R.string.uw_connect)
                .setMessage(R.string.uw_instructions).setView(body)
                .setPositiveButton(R.string.uw_verify, null).setNegativeButton(R.string.cancel, null);
        if (saved) builder.setNeutralButton(R.string.uw_remove, null);
        AlertDialog dialog = builder.create();
        // All transitions between validation and storage run on the UI thread.
        class Request implements LifecycleEventObserver {
            Future<?> validation;

            @Override public void onStateChanged(LifecycleOwner owner, Lifecycle.Event event) {
                if (event == Lifecycle.Event.ON_DESTROY) dialog.dismiss();
            }

            void close() {
                a.getLifecycle().removeObserver(this);
                if (validation != null) validation.cancel(true);
                input.setText(null);
            }

            boolean open() {
                return dialog.isShowing() && !a.isDestroyed() && !a.isFinishing();
            }

            void validate(String key) {
                validation = WORKER.submit(() -> {
                    try {
                        UwupadClient.search(key, "", false, 1, "");
                        a.runOnUiThread(() -> { if (open()) store(key); });
                    } catch (UwupadClient.Failure error) {
                        a.runOnUiThread(() -> failed(error.message));
                    } catch (Exception error) {
                        a.runOnUiThread(() -> failed(R.string.uw_network));
                    }
                });
            }

            void store(String key) {
                boolean remove = key == null;
                dialog.setCancelable(false);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                WORKER.execute(() -> {
                    try {
                        if (remove) UwupadKey.remove(app);
                        else UwupadKey.save(app, key);
                    } catch (Exception problem) {
                        a.runOnUiThread(() -> failed(R.string.uw_storage));
                        return;
                    }
                    a.runOnUiThread(() -> {
                        if (!open()) return;
                        dialog.dismiss();
                        Appearance.message(a, a.getString(remove ? R.string.uw_removed : R.string.uw_saved), null);
                    });
                });
            }

            void failed(int message) {
                if (!open()) return;
                dialog.setCancelable(true);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                if (saved) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                input.setEnabled(true);
                web.setEnabled(true);
                field.setHelperText(null);
                field.setError(a.getString(message));
            }
        }
        Request request = new Request();
        a.getLifecycle().addObserver(request);
        dialog.setOnDismissListener(d -> request.close());
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        View.OnClickListener action = v -> {
            boolean remove = v == dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            String key = remove ? "" : input.getText().toString().trim();
            if (!remove && key.isEmpty()) { field.setError(a.getString(R.string.uw_invalid)); return; }
            input.setEnabled(false);
            web.setEnabled(false);
            field.setError(null);
            field.setHelperText(a.getString(R.string.uw_working));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            if (saved) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
            if (remove) request.store(null);
            else request.validate(key);
        };
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(action);
        if (saved) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(action);
    }
}
