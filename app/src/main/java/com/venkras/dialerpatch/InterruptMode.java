package com.venkras.dialerpatch;

/**
 * Single source of truth for the "Interrupt previous sound" setting.
 *
 * The setting is stored twice: as a boolean in the app's SharedPreferences and
 * as the presence of the dialer's custom_sounds/mode file containing
 * "interrupt". The file is what InterruptHook reads inside the dialer process.
 */
final class InterruptMode {

    static final java.util.concurrent.ExecutorService WRITES =
        java.util.concurrent.Executors.newSingleThreadExecutor();
    static final String CHIP = "hide_company_chip";
    static final String PREFS_KEY = "interrupt";
    static final String FILE_NAME = "mode";
    static final String FILE_VALUE = "interrupt";

    private InterruptMode() {
    }

}
