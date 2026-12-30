package com.venkras.dialerpatch;

import android.content.Context;
import android.media.MediaPlayer;
import android.net.Uri;

import java.io.FileDescriptor;
import java.util.regex.Pattern;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class SilenceAudioHook {

    private static final String TAG = "[SilenceAudioHook] ";
    private static final String FLAG = "mute_this_player";

    private static final String[] MARKERS = {
            "callrecordingprompt",
            "starting.wav",
            "ending.wav",
            "call_recording",
            "recording_disclosure",
    };

    private static final String[] AUDIOINJECTOR_MARKERS = {
            "starting_beep_sound",
            "ending_beep_sound",
            "starting_voice",
            "ending_voice",
    };

    private static final Pattern NUMERIC_AUDIO_FILE =
            Pattern.compile("^\\d+(_[a-z0-9_-]+)?(\\.[a-z0-9]+)?$");

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            hookStringDataSource();
            hookUriDataSource();
            hookFdDataSource();
            hookStart();
            HookReport.installed(HookReport.Target.SilenceAudioHook);
            XposedBridge.log(TAG + "hooked audio for [" + MediaPlayer.class.getName() + "]");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "registration failed: " + t.getClass().getSimpleName());
        }
    }

    private static void hookStringDataSource() {
        XposedHelpers.findAndHookMethod(
                MediaPlayer.class, "setDataSource", String.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        String path = (String) param.args[0];
                        if (isPrompt(path)) {
                            flag(param);
                            XposedBridge.log(TAG + "Flagged (String)");
                        }
                    }
                });
    }

    private static void hookUriDataSource() {
        XposedHelpers.findAndHookMethod(
                MediaPlayer.class, "setDataSource", Context.class, Uri.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Uri uri = (Uri) param.args[1];  
                        if (uri != null && isPrompt(uri.toString())) {
                            flag(param);
                            XposedBridge.log(TAG + "Flagged (Uri)");
                        }
                    }
                });
    }

    private static void hookFdDataSource() {
        try {
            XposedHelpers.findAndHookMethod(
                    MediaPlayer.class, "setDataSource", FileDescriptor.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            String resolved = resolveFd((FileDescriptor) param.args[0]);
                            if (resolved != null && isPrompt(resolved)) {
                                flag(param);
                                XposedBridge.log(TAG + "Flagged (FD)");
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "FD hook skipped: " + t.getClass().getSimpleName());
        }
    }

    private static void hookStart() {
        XposedHelpers.findAndHookMethod(
                MediaPlayer.class, "start",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Object f = XposedHelpers.getAdditionalInstanceField(
                                param.thisObject, FLAG);
                        if (!Boolean.TRUE.equals(f)) return;

                        try {
                            ((MediaPlayer) param.thisObject).setVolume(0f, 0f);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "pre-start mute error: " + t.getMessage());
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object f = XposedHelpers.getAdditionalInstanceField(
                                param.thisObject, FLAG);
                        if (!Boolean.TRUE.equals(f)) return;

                        XposedHelpers.removeAdditionalInstanceField(
                                param.thisObject, FLAG);

                        if (param.hasThrowable()) {
                            XposedBridge.log(TAG + "start failed");
                            return;
                        }
                        MediaPlayer mp = (MediaPlayer) param.thisObject;
                        try {
                            mp.setVolume(0f, 0f);

                            int dur = mp.getDuration();
                            if (dur > 0) {
                                mp.seekTo(dur);
                            } else {
                                mp.seekTo(Integer.MAX_VALUE);
                            }
                            XposedBridge.log(TAG + "Silenced + seeked to end (dur=" + dur + ")");
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "post-start error: " + t.getMessage());
                        }
                    }
                });
    }


    private static void flag(XC_MethodHook.MethodHookParam param) {
        if (Boolean.TRUE.equals(XposedHelpers.getAdditionalInstanceField(param.thisObject, FLAG))) {
            XposedBridge.log(TAG + "player already flagged");
        }
        XposedHelpers.setAdditionalInstanceField(param.thisObject, FLAG, Boolean.TRUE);
    }

    private static boolean isPrompt(String s) {
        if (s == null) return false;
        String lower = s.toLowerCase();
        for (String m : MARKERS) {
            if (lower.contains(m)) return true;
        }

        if (lower.contains("/audioinjector/")) {
            String name = lower.substring(lower.lastIndexOf('/') + 1);
            if (NUMERIC_AUDIO_FILE.matcher(name).matches()) return true;
            for (String m : AUDIOINJECTOR_MARKERS) {
                if (name.contains(m)) return true;
            }
        }
        return false;
    }

    private static String resolveFd(FileDescriptor fd) {
        if (fd == null) return null;
        try {
            java.lang.reflect.Field f =
                    FileDescriptor.class.getDeclaredField("descriptor");
            f.setAccessible(true);
            int num = f.getInt(fd);
            return new java.io.File("/proc/self/fd/" + num).getCanonicalPath();
        } catch (Throwable t) {
            return null;
        }
    }
}
