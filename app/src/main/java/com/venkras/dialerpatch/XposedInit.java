package com.venkras.dialerpatch;

import android.content.pm.PackageInfo;
import android.os.Build;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.result.ClassData;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class XposedInit implements IXposedHookLoadPackage, IXposedHookZygoteInit {

    private static final String TARGET_PACKAGE = "com.google.android.dialer";
    private static final String TARGET_METHOD = "a";
    private static final String TARGET_STRING = "com/android/dialer/sonic/impl/SonicEnabledFn";
    private static final String CACHE_FILE_NAME = "dialer_patch_class.cache";

    private static String MODULE_PATH = null;
    private static boolean dexkitLoaded = false;

    @Override
    public void initZygote(StartupParam startupParam) throws Throwable {
        MODULE_PATH = startupParam.modulePath;
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam.packageName.equals("android")) {
            PhoneStateHook.install(lpparam);
            return;
        }
        if (!lpparam.packageName.equals(TARGET_PACKAGE)) {
            return;
        }

        long start = System.nanoTime();
        XposedBridge.log("[DialerPatch] process=" + lpparam.processName);
        isolated("PixelFeatureHook", () -> PixelFeatureHook.install(lpparam));
        DexKitBridge bridge = null;
        try {
            long create = System.nanoTime();
            if (loadDexKitNativeLibrary() && lpparam.appInfo != null
                    && lpparam.appInfo.sourceDir != null) {
                try {
                    bridge = DexKitBridge.create(lpparam.appInfo.sourceDir);
                } catch (Throwable t) {
                    XposedBridge.log("[DialerPatch] bridge: " + t.getClass().getSimpleName());
                }
            }
            XposedBridge.log("[DialerPatch/timing] DexKitBridge.create: " + elapsedMs(create) + " ms");
            final DexKitBridge index = bridge;
            java.lang.reflect.Method target = null;
            long search = System.nanoTime();
            try {
                target = resolveTarget(lpparam, index);
            } catch (Throwable t) {
                XposedBridge.log("[DialerPatch] target: " + t.getClass().getSimpleName());
            }
            XposedBridge.log("[DialerPatch/timing] class search: " + elapsedMs(search) + " ms");
            long install = System.nanoTime();
            if (index != null) {
                isolated("SonicHook", () -> SonicHook.install(lpparam, index));
                isolated("SonicButtonHook", () -> SonicButtonHook.install(lpparam, index));
                isolated("InterruptHook", () -> InterruptHook.install(lpparam, index));
                isolated("SoundpadHook", () -> SoundpadHook.install(lpparam, index));
                isolated("NoLockHook", () -> NoLockHook.install(lpparam, index));
                isolated("RecordingHook", () -> RecordingHook.install(lpparam, index));
                isolated("TtsFallbackHook", () -> TtsFallbackHook.install(lpparam, index));
                isolated("SilenceAudioHook", () -> SilenceAudioHook.install(lpparam));
                isolated("HideCompanyChipHook", () -> HideCompanyChipHook.install(lpparam, index));
            } else {
                XposedBridge.log("[DialerPatch] bridge unavailable");
            }
            if (target != null) {
                XposedBridge.hookMethod(target, XC_MethodReplacement.returnConstant(true));
                XposedBridge.log("[DialerPatch] enabled method=" + target);
            } else {
                XposedBridge.log("[DialerPatch] no unique enabled method");
            }
            XposedBridge.log("[DialerPatch/timing] hook install: " + elapsedMs(install) + " ms");
        } catch (Throwable t) {
            XposedBridge.log("[DialerPatch] startup: " + t.getClass().getSimpleName());
        } finally {
            closeBridge(bridge);
            XposedBridge.log("[DialerPatch/timing] total: " + elapsedMs(start) + " ms");
        }
    }

    private static void isolated(String name, Runnable installer) {
        try {
            installer.run();
        } catch (Throwable t) {
            XposedBridge.log("[DialerPatch] " + name + " failed: " + t.getClass().getSimpleName());
        }
    }

    private java.lang.reflect.Method resolveTarget(XC_LoadPackage.LoadPackageParam lp, DexKitBridge bridge) {
        long version = getAppVersionCode(lp);
        File file = getCacheFile(lp);
        boolean cacheable = version != -1 && file != null;
        if (cacheable && file.isFile()) {
            String name = readCache(file, version);
            if (name != null) {
                try {
                    Class<?> cls = XposedHelpers.findClassIfExists(name, lp.classLoader);
                    java.lang.reflect.Method cached = cls == null ? null : findTargetMethod(cls);
                    if (cached != null) return cached;
                } catch (Throwable ignored) {
                    // A stale descriptor should not prevent a fresh search.
                }
                XposedBridge.log("[DialerPatch] incompatible cached target");
            }
        }
        if (bridge == null) return null;
        List<ClassData> classes = bridge.findClass(FindClass.create()
            .matcher(ClassMatcher.create().usingStrings(TARGET_STRING)));
        java.lang.reflect.Method match = null;
        for (ClassData data : classes) {
            Class<?> cls = XposedHelpers.findClassIfExists(data.getName(), lp.classLoader);
            if (cls == null) continue;
            java.lang.reflect.Method candidate = findTargetMethod(cls);
            if (candidate == null) continue;
            if (match != null) return null;
            match = candidate;
        }
        if (cacheable && match != null) writeCache(file, version, match.getDeclaringClass().getName());
        return match;
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private static void closeBridge(DexKitBridge bridge) {
        if (bridge == null) {
            return;
        }
        try {
            bridge.close();
        } catch (Throwable t) {
            XposedBridge.log("[DialerPatch] bridge close error: " + t);
        }
    }

    private java.lang.reflect.Method findTargetMethod(Class<?> cls) {
        java.lang.reflect.Method fallback = null;
        int count = 0;
        for (java.lang.reflect.Method m : cls.getDeclaredMethods()) {
            if (m.getParameterTypes().length == 0 && m.getReturnType() == boolean.class) {
                if (m.getName().equals(TARGET_METHOD)) {
                    return m;
                }
                fallback = m;
                count++;
            }
        }
        return count == 1 ? fallback : null;
    }

    private synchronized boolean loadDexKitNativeLibrary() {
        if (dexkitLoaded) {
            return true;
        }
        if (MODULE_PATH == null) {
            XposedBridge.log("[DialerPatch] MODULE_PATH is null");
            return false;
        }
        XposedBridge.log("[DialerPatch] MODULE_PATH=" + MODULE_PATH);
        File libDir = new File(new File(MODULE_PATH).getParentFile(), "lib");
        for (String abi : Build.SUPPORTED_ABIS) {
            String sub = abi.startsWith("arm64") ? "arm64" : (abi.startsWith("armeabi") ? "arm" : abi);
            File so = new File(libDir, sub + "/libdexkit.so");
            if (so.exists()) {
                try {
                    System.load(so.getAbsolutePath());
                    dexkitLoaded = true;
                    XposedBridge.log("[DialerPatch] Loaded " + so.getAbsolutePath());
                    return true;
                } catch (Throwable t) {
                    XposedBridge.log("[DialerPatch] System.load failed: " + t);
                }
            }
        }
        XposedBridge.log("[DialerPatch] libdexkit.so not found in " + libDir);
        return false;
    }

    private long getAppVersionCode(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Object currentActivityThread = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("android.app.ActivityThread", null),
                "currentActivityThread"
            );
            Object systemContext = XposedHelpers.callMethod(currentActivityThread, "getSystemContext");
            Object packageManager = XposedHelpers.callMethod(systemContext, "getPackageManager");

            PackageInfo pInfo = (PackageInfo) XposedHelpers.callMethod(
                packageManager,
                "getPackageInfo",
                lpparam.packageName,
                0
            );

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return pInfo.getLongVersionCode();
            } else {
                return pInfo.versionCode;
            }
        } catch (Throwable t) {
            XposedBridge.log("[DialerPatch] Failed to resolve versionCode: " + t.getMessage());
            return -1;
        }
    }

    private File getCacheFile(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            if (lpparam.appInfo == null || lpparam.appInfo.dataDir == null) {
                XposedBridge.log("[DialerPatch] appInfo.dataDir is null, unable to build cache path");
                return null;
            }
            String baseDir = lpparam.appInfo.deviceProtectedDataDir != null ? lpparam.appInfo.deviceProtectedDataDir : lpparam.appInfo.dataDir;
            File cacheDir = new File(baseDir, "cache");
            if (!cacheDir.exists()) {
                cacheDir.mkdirs();
            }
            return new File(cacheDir, CACHE_FILE_NAME);
        } catch (Throwable t) {
            XposedBridge.log("[DialerPatch] Failed to get cache directory: " + t.getMessage());
            return null;
        }
    }

    private String readCache(File cacheFile, long currentVersionCode) {
        try (FileInputStream fis = new FileInputStream(cacheFile)) {
            if (cacheFile.length() > 4096) return null;
            byte[] data = new byte[(int) cacheFile.length()];
            int bytesRead = fis.read(data);
            if (bytesRead <= 0) return null;

            String content = new String(data, 0, bytesRead, StandardCharsets.UTF_8).trim();
            String[] parts = content.split(":", 2);
            if (parts.length == 2) {
                long cachedVersion = Long.parseLong(parts[0]);
                if (cachedVersion == currentVersionCode) {
                    return parts[1];
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void writeCache(File cacheFile, long currentVersionCode, String className) {
        try (FileOutputStream fos = new FileOutputStream(cacheFile)) {
            String content = currentVersionCode + ":" + className;
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            XposedBridge.log("[DialerPatch] Cache updated for versionCode " + currentVersionCode + " with class " + className);
        } catch (Throwable t) {
            XposedBridge.log("[DialerPatch] Failed to write cache: " + t.getMessage());
        }
    }
}
