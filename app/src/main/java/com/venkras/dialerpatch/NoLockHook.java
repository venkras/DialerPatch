package com.venkras.dialerpatch;

import java.lang.reflect.Method;
import java.util.List;

import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;

public class NoLockHook {

    static void install(HookIndex index) {
        if (index == null) {
            return;
        }
        try {
            List<Method> found = index.methods(HookIndex.Target.PLAYER);
            Method state = PlaybackUtils.unique(found, PlaybackUtils::playerAnchor);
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
            HookReport.installed(HookReport.Target.NoLockHook);
            XposedBridge.log("[NoLockHook] hooked " + cls.getName() + "." + target.getName() + " -> never busy");
        } catch (Throwable t) {
            XposedBridge.log("[NoLockHook] error: " + t);
        }
    }
}
