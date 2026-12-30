package com.venkras.dialerpatch;

import java.lang.reflect.Method;
import java.util.List;

import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;

public class RecordingHook {

    static void install(HookIndex index) {
        if (index == null) {
            return;
        }
        try {
            hookTrue(index, HookIndex.Target.RECORD, "CanRecord");
            hookTrue(index, HookIndex.Target.GEOFENCE, "Geofence");
        } catch (Throwable t) {
            XposedBridge.log("[RecordingHook] error: " + t);
        }
    }

    private static void hookTrue(HookIndex index, HookIndex.Target anchor, String label) {
        try {
            List<Method> found = index.methods(anchor);
            Method m = PlaybackUtils.unique(found,
                candidate -> candidate.getParameterCount() == 0 && candidate.getReturnType() == boolean.class);
            if (m == null) {
                XposedBridge.log("[RecordingHook] " + label + ": no unique boolean(), matches=" + found.size());
                return;
            }
            XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(true));
            HookReport.installed(anchor == HookIndex.Target.RECORD
                ? HookReport.Target.CanRecord : HookReport.Target.Geofence);
            XposedBridge.log("[RecordingHook] " + label + ": hooked " + m.getDeclaringClass().getName() + "." + m.getName());
        } catch (Throwable t) {
            XposedBridge.log("[RecordingHook] " + label + " error: " + t);
        }
    }
}
