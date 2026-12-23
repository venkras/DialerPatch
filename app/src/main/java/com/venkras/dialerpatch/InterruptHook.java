package com.venkras.dialerpatch;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class InterruptHook {

    private static final String PLAY_ANCHOR = "playAudioForLocalOrRemoteInternal";
    private static final String PLAYER_ANCHOR = "state change to blocking";
    private static volatile boolean loggedTarget = false;
    private static volatile boolean loggedMissing = false;

    static void install(final XC_LoadPackage.LoadPackageParam lpparam, DexKitBridge bridge) {
        if (lpparam.appInfo == null || lpparam.appInfo.sourceDir == null || lpparam.appInfo.dataDir == null
                || bridge == null) {
            return;
        }
        final File modeFile = new File(lpparam.appInfo.dataDir, "files/custom_sounds/mode");
        try {
            List<MethodData> play = bridge.findMethod(FindMethod.create()
                .matcher(MethodMatcher.create().usingStrings(PLAY_ANCHOR)));
            List<MethodData> anchor = bridge.findMethod(FindMethod.create()
                .matcher(MethodMatcher.create().usingStrings(PLAYER_ANCHOR)));
            Method playMethod = PlaybackUtils.unique(play, lpparam.classLoader, PlaybackUtils::callable);
            Method state = PlaybackUtils.unique(anchor, lpparam.classLoader, PlaybackUtils::playerAnchor);
            if (playMethod == null || state == null) {
                XposedBridge.log("[InterruptHook] ambiguous or missing: play=" + play.size() + " player=" + anchor.size());
                return;
            }
            final Class<?> playerClass = state.getDeclaringClass();
            XposedBridge.hookMethod(playMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!PlaybackUtils.sonicBranch(param.thisObject) || !isInterrupt(modeFile)) {
                            return;
                        }
                        Object player = PlaybackUtils.findDirectField(param.thisObject, playerClass);
                        if (player == null) {
                            return;
                        }
                        cancelCurrent(player);
                    } catch (Throwable t) {
                        XposedBridge.log("[InterruptHook] error: " + t);
                    }
                }
            });
            XposedBridge.log("[InterruptHook] hooked " + playMethod.getDeclaringClass().getName() + "." + playMethod.getName());
        } catch (Throwable t) {
            XposedBridge.log("[InterruptHook] install error: " + t);
        }
    }

    private static boolean isInterrupt(File f) {
        if (!f.exists()) {
            return false;
        }
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String s = r.readLine();
            return s != null && "interrupt".equals(s.trim());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Cancels the currently active session held by the Sonic player. Returns
     * true when a session was found and its cancel method invoked.
     */
    static boolean cancelCurrent(Object player) {
        List<Object[]> hits = new ArrayList<>();
        for (Field pf : player.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(pf.getModifiers())) {
                continue;
            }
            try {
                pf.setAccessible(true);
                Object o = pf.get(player);
                if (o == null || PlaybackUtils.isFramework(o.getClass())) {
                    continue;
                }
                for (Field vf : o.getClass().getDeclaredFields()) {
                    if (Modifier.isStatic(vf.getModifiers())) {
                        continue;
                    }
                    try {
                        vf.setAccessible(true);
                        Object v = vf.get(o);
                        if (v == null) {
                            continue;
                        }
                        Method m = PlaybackUtils.cancelMethod(v.getClass());
                        if (m != null) {
                            hits.add(new Object[] {v, m,
                                pf.getName() + "." + vf.getName() + " (" + v.getClass().getName() + ")"});
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (hits.isEmpty()) {
            if (!loggedMissing) {
                loggedMissing = true;
                XposedBridge.log("[InterruptHook] no active playback session");
            }
            return false;
        }
        if (hits.size() != 1) {
            if (!loggedTarget) {
                loggedTarget = true;
                XposedBridge.log("[InterruptHook] cancel target not unique: " + hits.size());
                for (Object[] h : hits) {
                    XposedBridge.log("[InterruptHook]   candidate " + h[2]);
                }
            }
            return false;
        }
        Object[] h = hits.get(0);
        if (!loggedTarget) {
            loggedTarget = true;
            XposedBridge.log("[InterruptHook] cancel target: " + h[2]);
        }
        try {
            ((Method) h[1]).invoke(h[0]);
            return true;
        } catch (Throwable t) {
            XposedBridge.log("[InterruptHook] cancel failed: " + t);
            return false;
        }
    }
}
