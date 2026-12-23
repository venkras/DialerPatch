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

public class RecordingHook {

    private static final String CAN_RECORD_ANCHOR = "Call recording is disabled in the current country";
    private static final String GEOFENCE_ANCHOR = "withinCallRecordingGeoFence";

    static void install(XC_LoadPackage.LoadPackageParam lpparam, DexKitBridge bridge) {
        if (bridge == null) {
            return;
        }
        try {
            hookTrue(bridge, lpparam, CAN_RECORD_ANCHOR, "CanRecord");
            hookTrue(bridge, lpparam, GEOFENCE_ANCHOR, "Geofence");
        } catch (Throwable t) {
            XposedBridge.log("[RecordingHook] error: " + t);
        }
    }

    private static void hookTrue(DexKitBridge bridge, XC_LoadPackage.LoadPackageParam lpparam,
                                 String anchor, String label) {
        try {
            List<MethodData> found = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().usingStrings(anchor)
                )
            );
            Method m = PlaybackUtils.unique(found, lpparam.classLoader,
                candidate -> candidate.getParameterCount() == 0 && candidate.getReturnType() == boolean.class);
            if (m == null) {
                XposedBridge.log("[RecordingHook] " + label + ": no unique boolean(), matches=" + found.size());
                return;
            }
            XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(true));
            XposedBridge.log("[RecordingHook] " + label + ": hooked " + m.getDeclaringClass().getName() + "." + m.getName());
        } catch (Throwable t) {
            XposedBridge.log("[RecordingHook] " + label + " error: " + t);
        }
    }
}
