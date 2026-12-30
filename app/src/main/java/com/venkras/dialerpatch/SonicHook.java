package com.venkras.dialerpatch;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

public class SonicHook {

    private static final String KEY_PREFIX = "SONIC_KEY_";
    private static final String PATH_MARK = "datadownloadfile";

    static void install(HookIndex index) {
        if (index == null) {
            return;
        }
        Method target = null;
        try {
            List<Method> found = index.methods(HookIndex.Target.SONIC);
            XposedBridge.log("[SonicHook] methods found: " + found.size());
            target = PlaybackUtils.unique(found, PlaybackUtils::callable);
        } catch (Throwable t) {
            XposedBridge.log("[SonicHook] search error: " + t);
        }
        if (target == null) {
            XposedBridge.log("[SonicHook] play method not found");
            return;
        }
        XposedBridge.log("[SonicHook] hooking " + target.getDeclaringClass().getName() + "." + target.getName());
        XposedBridge.hookMethod(target, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    Object self = param.thisObject;
                    if (!PlaybackUtils.sonicBranch(self)) return;
                    String emoji = null;
                    Field pathField = null;
                    boolean pathIsFuture = false;
                    String originalPath = null;

                    for (Field f : self.getClass().getDeclaredFields()) {
                        f.setAccessible(true);
                        Object raw = f.get(self);
                        Object v = raw;
                        boolean isFuture = false;
                        if (raw instanceof Future && ((Future<?>) raw).isDone()) {
                            try {
                                v = ((Future<?>) raw).get();
                                isFuture = true;
                            } catch (Throwable t) {
                                v = null;
                            }
                        }
                        String s = String.valueOf(v);
                        if (s.startsWith("Optional[" + KEY_PREFIX) && s.endsWith("]")) {
                            emoji = s.substring(9 + KEY_PREFIX.length(), s.length() - 1).toLowerCase(java.util.Locale.ROOT);
                        } else if (v instanceof String && s.contains(PATH_MARK)) {
                            pathField = f;
                            pathIsFuture = isFuture;
                            originalPath = s;
                        }
                    }

                    if (emoji == null || pathField == null) {
                        return;
                    }

                    int idx = originalPath.indexOf("/files/");
                    if (idx < 0) {
                        return;
                    }
                    File custom = new File(originalPath.substring(0, idx) + "/files/custom_sounds/" + emoji + ".ogg");
                    if (!custom.isFile() || !custom.canRead() || custom.length() == 0) {
                        XposedBridge.log("[SonicHook] " + emoji + ": no custom file, playing original");
                        return;
                    }

                    String newPath = custom.getAbsolutePath();
                    if (pathIsFuture) {
                        pathField.set(self, CompletableFuture.completedFuture(newPath));
                    } else {
                        pathField.set(self, newPath);
                    }
                    XposedBridge.log("[SonicHook] " + emoji + ": custom audio");
                } catch (Throwable t) {
                    XposedBridge.log("[SonicHook] replace error: " + t);
                }
            }
        });
        HookReport.installed(HookReport.Target.SonicHook);
    }
}
