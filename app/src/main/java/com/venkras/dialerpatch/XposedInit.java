package com.venkras.dialerpatch;

import android.content.pm.PackageInfo;
import android.os.Build;

import org.luckypray.dexkit.DexKitBridge;

import java.io.File;
import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class XposedInit implements IXposedHookLoadPackage, IXposedHookZygoteInit {

    private static final String TARGET_PACKAGE = "com.google.android.dialer";
    private static final String TARGET_METHOD = "a";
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
        StringBuilder summary = new StringBuilder();
        isolated("PixelFeatureHook", () -> PixelFeatureHook.install(lpparam));
        try {
            HookIndex index = resolveIndex(lpparam, summary);
            if (index == null) return;
            Method target = null;
            try {
                target = resolveTarget(lpparam, index);
            } catch (Throwable t) {
                XposedBridge.log("[DialerPatch] target: " + t.getClass().getSimpleName());
            }
            isolated("SonicHook", () -> SonicHook.install(index));
            isolated("SonicButtonHook", () -> SonicButtonHook.install(index));
            isolated("InterruptHook", () -> InterruptHook.install(lpparam, index));
            isolated("SoundpadHook", () -> SoundpadHook.install(lpparam, index));
            isolated("NoLockHook", () -> NoLockHook.install(index));
            isolated("RecordingHook", () -> RecordingHook.install(index));
            isolated("TtsFallbackHook", () -> TtsFallbackHook.install(index));
            isolated("SilenceAudioHook", () -> SilenceAudioHook.install(lpparam));
            isolated("HideCompanyChipHook", () -> HideCompanyChipHook.install(lpparam, index));
            if (target != null) {
                XposedBridge.hookMethod(target, XC_MethodReplacement.returnConstant(true));
                HookReport.installed(HookReport.Target.AudioEmoji);
                XposedBridge.log("[DialerPatch] enabled method=" + target);
            } else {
                XposedBridge.log("[DialerPatch] no unique enabled method");
            }
        } catch (Throwable t) {
            XposedBridge.log("[DialerPatch] startup: " + t.getClass().getSimpleName());
        } finally {
            long elapsed = elapsedMs(start);
            if (TARGET_PACKAGE.equals(lpparam.processName) && lpparam.appInfo != null
                    && lpparam.appInfo.dataDir != null) {
                try { HookReport.finish(lpparam.appInfo.dataDir, summary.toString(), elapsed); }
                catch (Throwable ignored) {}
            }
            cacheLog((summary.length() == 0 ? "UNAVAILABLE" : summary.toString())
                + " total=" + elapsed + "ms process=" + lpparam.processName);
        }
    }

    private static void isolated(String name, Runnable installer) {
        try {
            installer.run();
        } catch (Throwable t) {
            XposedBridge.log("[DialerPatch] " + name + " failed: " + t.getClass().getSimpleName());
        }
    }

    private static void cacheLog(String message) {
        XposedBridge.log("[DialerPatch/cache] " + message);
    }

    private HookIndex resolveIndex(XC_LoadPackage.LoadPackageParam lp, StringBuilder summary) {
        if (lp.appInfo == null || lp.appInfo.sourceDir == null) return null;
        long start = System.nanoTime();
        File file = null;
        String identity = null;
        String reason = "unavailable";
        try {
            file = getCacheFile(lp);
            if (file != null) identity = cacheIdentity(lp);
            if (identity != null) {
                reason = "absent";
                if (file.isFile()) {
                    HookIndex hit = HookIndex.load(file, identity, lp.classLoader);
                    if (hit != null) {
                        summary.append("HIT bridge=0 searches=0 lookup=").append(elapsedMs(start)).append("ms");
                        return hit;
                    }
                    reason = "changed";
                }
            }
        } catch (Throwable invalid) {
            reason = invalid.getClass().getSimpleName();
        }
        summary.append("MISS reason=").append(reason);
        if (!loadDexKitNativeLibrary()) {
            cacheLog("bridge unavailable");
            return null;
        }
        HookIndex index;
        DexKitBridge bridge = DexKitBridge.create(lp.appInfo.sourceDir);
        try {
            index = HookIndex.scan(bridge, lp.classLoader, XposedInit::cacheLog);
        } finally {
            closeBridge(bridge);
        }
        boolean saved = false;
        if (identity != null) {
            try {
                saved = index.save(file, identity);
            } catch (Throwable error) {
                cacheLog("write failed: " + error.getClass().getSimpleName());
            }
        }
        summary.append(" SCAN bridge=1 searches=").append(HookIndex.Target.values().length)
            .append(" saved=").append(saved).append(" lookup=").append(elapsedMs(start)).append("ms");
        return index;
    }

    private Method resolveTarget(XC_LoadPackage.LoadPackageParam lp, HookIndex index) {
        Method match = null;
        for (String name : index.classes(HookIndex.Target.ENABLED)) {
            Class<?> cls = XposedHelpers.findClassIfExists(name, lp.classLoader);
            if (cls == null) continue;
            Method candidate = findTargetMethod(cls);
            if (candidate == null) continue;
            if (match != null) return null;
            match = candidate;
        }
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

    private Method findTargetMethod(Class<?> cls) {
        Method fallback = null;
        int count = 0;
        for (Method m : cls.getDeclaredMethods()) {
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
        File libDir = new File(new File(MODULE_PATH).getParentFile(), "lib");
        for (String abi : Build.SUPPORTED_ABIS) {
            String sub = abi.startsWith("arm64") ? "arm64" : (abi.startsWith("armeabi") ? "arm" : abi);
            File so = new File(libDir, sub + "/libdexkit.so");
            if (so.exists()) {
                try {
                    System.load(so.getAbsolutePath());
                    dexkitLoaded = true;
                    return true;
                } catch (Throwable t) {
                    XposedBridge.log("[DialerPatch] System.load failed: " + t);
                }
            }
        }
        XposedBridge.log("[DialerPatch] libdexkit.so not found in " + libDir);
        return false;
    }

    private static String cacheIdentity(XC_LoadPackage.LoadPackageParam lp) {
        Object thread = XposedHelpers.callStaticMethod(
            XposedHelpers.findClass("android.app.ActivityThread", null), "currentActivityThread");
        Object context = XposedHelpers.callMethod(thread, "getSystemContext");
        Object pm = XposedHelpers.callMethod(context, "getPackageManager");
        PackageInfo info = (PackageInfo) XposedHelpers.callMethod(pm, "getPackageInfo", lp.packageName, 0);
        long version = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            ? info.getLongVersionCode() : info.versionCode;
        StringBuilder id = new StringBuilder().append(version).append(':').append(info.lastUpdateTime)
            .append(':').append(lp.processName);
        if (MODULE_PATH == null) return null;
        // The module can be replaced without a versionCode change (e.g. debug builds).
        appendApk(id, MODULE_PATH);
        appendApk(id, lp.appInfo.sourceDir);
        if (lp.appInfo.splitSourceDirs != null) {
            for (String split : lp.appInfo.splitSourceDirs) appendApk(id, split);
        }
        return id.toString();
    }

    private static void appendApk(StringBuilder id, String path) {
        File apk = new File(path);
        id.append('|').append(path).append(':').append(apk.length()).append(':').append(apk.lastModified());
    }

    private static File getCacheFile(XC_LoadPackage.LoadPackageParam lp) {
        String base = lp.appInfo.deviceProtectedDataDir;
        if (base == null) base = lp.appInfo.dataDir;
        if (base == null) return null;
        File dir = new File(base, "cache");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return null;
        String suffix = TARGET_PACKAGE.equals(lp.processName) ? "" :
            "-" + Integer.toHexString(String.valueOf(lp.processName).hashCode());
        return new File(dir, "dialer_patch_index" + suffix + ".cache");
    }
}
