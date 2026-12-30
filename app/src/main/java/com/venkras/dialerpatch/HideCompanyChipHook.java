package com.venkras.dialerpatch;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Hides the "Was this a business?" chip in the call log.
 *
 * The hook is always installed while the dialer is running. Whether it does
 * anything is decided per call from a small file inside the dialer's
 * custom_sounds directory, so toggling the setting does not require a dialer
 * restart.
 */
public class HideCompanyChipHook {

    private static final String TAG = "[HideCompanyChip]";
    private static final String ANCHOR = HookIndex.Target.CHIP.anchor;
    private static final long CACHE_MS = 1000;

    private static volatile boolean loggedHidden = false;

    private static volatile boolean cachedEnabled = false;
    private static volatile long cachedAt = 0;

    private static volatile Field chipTagField = null;

    static void install(final XC_LoadPackage.LoadPackageParam lpparam, HookIndex index) {
        if (lpparam.appInfo == null || lpparam.appInfo.sourceDir == null || lpparam.appInfo.dataDir == null
                || index == null) {
            XposedBridge.log(TAG + " no app info, hook not installed");
            return;
        }
        final File settingFile =
            new File(lpparam.appInfo.dataDir, "files/custom_sounds/hide_company_chip");
        try {
            List<Method> found = index.methods(HookIndex.Target.CHIP);

            List<Method> factories = new ArrayList<>();
            for (Method method : found) {
                try {
                    if (method.getParameterTypes().length == 1
                            && !method.getReturnType().isPrimitive()) {
                        factories.add(method);
                    }
                } catch (Throwable ignored) {
                }
            }

            if (factories.size() != 1) {
                XposedBridge.log(TAG + " expected one chip factory, found "
                    + factories.size() + " (anchor matches " + found.size() + ")");
                return;
            }

            final Method factory = factories.get(0);
            final String factoryName = factory.getDeclaringClass().getName() + "." + factory.getName();
            XposedBridge.hookMethod(factory, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.hasThrowable() || !isEnabled(settingFile)) return;
                        Object chip = param.getResult();
                        if (chip == null || !hasCompanyTag(chip)) {
                            return;
                        }
                        param.setResult(null);
                        if (!loggedHidden) {
                            loggedHidden = true;
                            XposedBridge.log(TAG + " chip hidden");
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + " error: " + t);
                    }
                }
            });
            HookReport.installed(HookReport.Target.HideCompanyChipHook);
            XposedBridge.log(TAG + " hooked " + factoryName);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " install error: " + t);
        }
    }

    private static boolean hasCompanyTag(Object chip) {
        Field field = chipTagField;
        if (field != null) {
            try {
                return ANCHOR.equals(field.get(chip));
            } catch (Throwable ignored) {
                chipTagField = null;
            }
        }

        Class<?> cls = chip.getClass();
        while (cls != null) {
            for (Field f : cls.getDeclaredFields()) {
                if (f.getType() != String.class || Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    if (ANCHOR.equals(f.get(chip))) {
                        chipTagField = f;
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
            cls = cls.getSuperclass();
        }
        return false;
    }

    private static boolean isEnabled(File file) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (cachedAt != 0 && now - cachedAt < CACHE_MS) {
            return cachedEnabled;
        }
        synchronized (HideCompanyChipHook.class) {
            now = android.os.SystemClock.elapsedRealtime();
            if (cachedAt != 0 && now - cachedAt < CACHE_MS) {
                return cachedEnabled;
            }
            cachedEnabled = readEnabled(file);
            cachedAt = now;
            return cachedEnabled;
        }
    }

    private static boolean readEnabled(File file) {
        if (!file.exists()) {
            return false;
        }
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line = reader.readLine();
            if (line == null) {
                return false;
            }
            String value = line.trim();
            return "1".equals(value) || "on".equalsIgnoreCase(value)
                || "true".equalsIgnoreCase(value);
        } catch (Throwable t) {
            return false;
        }
    }
}
