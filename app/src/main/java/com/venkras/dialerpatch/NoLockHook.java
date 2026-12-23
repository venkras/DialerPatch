package com.venkras.dialerpatch;

import java.lang.reflect.Method;
import java.util.List;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class NoLockHook {

    private static final String ANCHOR = "state change to blocking";

    static void install(XC_LoadPackage.LoadPackageParam lpparam, DexKitBridge bridge) {
        if (bridge == null) {
            return;
        }
        try {
            List<MethodData> found = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().usingStrings(ANCHOR)
                )
            );
            Method state = PlaybackUtils.unique(found, lpparam.classLoader, PlaybackUtils::playerAnchor);
            if (state == null) {
                XposedBridge.log("[NoLockHook] no unique player anchor, matches=" + found.size());
                return;
            }
            Class<?> cls = state.getDeclaringClass();
            Method target = null;
            int count = 0;
            for (Method m : cls.getDeclaredMethods()) {
                if (m.getParameterTypes().length == 0 && m.getReturnType() == boolean.class) {
                    target = m;
                    count++;
                }
            }
            if (count != 1) {
                XposedBridge.log("[NoLockHook] expected one busy-check method in " + cls.getName() + ", found " + count);
                return;
            }
            XposedBridge.hookMethod(target, XC_MethodReplacement.returnConstant(false));
            XposedBridge.log("[NoLockHook] hooked " + cls.getName() + "." + target.getName() + " -> never busy");
        } catch (Throwable t) {
            XposedBridge.log("[NoLockHook] error: " + t);
        }
    }
}
