package com.venkras.dialerpatch;

import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.io.File;
import java.io.FileOutputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.result.ClassData;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Before call recording starts the Dialer synthesizes a disclosure with the default TTS engine
 * (except for the few countries with a built-in file). If the engine has no voice for the
 * language, the Dialer fails with "Language not available for TTS" and cancels the recording.
 * When that happens, report the language as available to the Dialer's TTS wrapper and write a
 * short silent WAV instead of synthesizing, for any language.
 */
public class TtsFallbackHook {

    private static final String TTS_WRAPPER_ANCHOR = "com/android/dialer/audio/audioinjector/fileprovider/BaseTtsInstance";
    private static final String AUDIO_DIR = "/audioinjector/";
    private static final String UNSUPPORTED = "dialerpatch_tts_unsupported";

    static void install(XC_LoadPackage.LoadPackageParam lpparam, DexKitBridge bridge) {
        if (bridge == null) {
            return;
        }
        // The wrapper and its coroutine lambdas all reference the anchor string.
        final Set<String> wrapper = new HashSet<>();
        try {
            List<ClassData> found = bridge.findClass(FindClass.create()
                .matcher(ClassMatcher.create().usingStrings(TTS_WRAPPER_ANCHOR)));
            for (ClassData c : found) {
                wrapper.add(c.getName());
            }
            if (wrapper.isEmpty()) {
                XposedBridge.log("[TtsFallbackHook] TTS wrapper class not found");
                return;
            }
        } catch (Throwable t) {
            XposedBridge.log("[TtsFallbackHook] search error: " + t);
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(TextToSpeech.class, "isLanguageAvailable", Locale.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable()) return;
                    Object result = param.getResult();
                    if (!(result instanceof Integer) || !calledFrom(wrapper)) return;
                    XposedHelpers.removeAdditionalInstanceField(param.thisObject, UNSUPPORTED);
                    if ((Integer) result >= TextToSpeech.LANG_AVAILABLE) return;
                    XposedHelpers.setAdditionalInstanceField(param.thisObject, UNSUPPORTED, Boolean.TRUE);
                    XposedBridge.log("[TtsFallbackHook] " + param.args[0] + " not supported by TTS (" + result + "), using silence");
                    param.setResult(TextToSpeech.LANG_AVAILABLE);
                }
            });
            XposedHelpers.findAndHookMethod(TextToSpeech.class, "synthesizeToFile",
                CharSequence.class, Bundle.class, File.class, String.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        File file = (File) param.args[2];
                        if (file == null || !file.getAbsolutePath().contains(AUDIO_DIR)
                                || !Boolean.TRUE.equals(XposedHelpers.getAdditionalInstanceField(param.thisObject, UNSUPPORTED))) {
                            return;
                        }
                        XposedHelpers.removeAdditionalInstanceField(param.thisObject, UNSUPPORTED);
                        try {
                            Object listener = XposedHelpers.getObjectField(param.thisObject, "mUtteranceProgressListener");
                            if (!(listener instanceof UtteranceProgressListener)) {
                                XposedBridge.log("[TtsFallbackHook] missing listener, keeping platform behavior");
                                return;
                            }
                            writeSilence(file);
                            notifyDone((UtteranceProgressListener) listener, (String) param.args[3]);
                        } catch (Throwable t) {
                            XposedBridge.log("[TtsFallbackHook] fallback failed: " + t.getClass().getSimpleName());
                            return;
                        }
                        param.setResult(TextToSpeech.SUCCESS);
                    }
                });
            XposedBridge.log("[TtsFallbackHook] hooked TTS for " + wrapper);
        } catch (Throwable t) {
            XposedBridge.log("[TtsFallbackHook] error: " + t);
        }
    }

    private static boolean calledFrom(Set<String> classNames) {
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            if (classNames.contains(e.getClassName())) {
                return true;
            }
        }
        return false;
    }

    // The Dialer waits for onDone of the utterance, as it would after real synthesis.
    private static void notifyDone(UtteranceProgressListener listener, String utteranceId) {
        new Thread(() -> {
            try {
                Thread.sleep(50);
                listener.onStart(utteranceId);
                listener.onDone(utteranceId);
            } catch (Throwable t) {
                XposedBridge.log("[TtsFallbackHook] listener error: " + t);
            }
        }, "DialerPatchTts").start();
    }

    // 0.3 s of 16-bit mono PCM silence at 16 kHz.
    private static void writeSilence(File file) throws Exception {
        int rate = 16000;
        int dataLen = rate * 2 * 3 / 10;
        byte[] wav = new byte[44 + dataLen];
        putAscii(wav, 0, "RIFF");
        putInt(wav, 4, 36 + dataLen);
        putAscii(wav, 8, "WAVE");
        putAscii(wav, 12, "fmt ");
        putInt(wav, 16, 16);
        putShort(wav, 20, 1);
        putShort(wav, 22, 1);
        putInt(wav, 24, rate);
        putInt(wav, 28, rate * 2);
        putShort(wav, 32, 2);
        putShort(wav, 34, 16);
        putAscii(wav, 36, "data");
        putInt(wav, 40, dataLen);
        File dir = file.getParentFile();
        if (dir != null) {
            dir.mkdirs();
        }
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(wav);
        }
    }

    private static void putAscii(byte[] b, int off, String s) {
        for (int i = 0; i < s.length(); i++) {
            b[off + i] = (byte) s.charAt(i);
        }
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    private static void putShort(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
    }
}
