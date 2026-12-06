package com.venkras.dialerpatch;

import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Runs in system_server. On Pixel the Dialer is a privileged system app; elsewhere it is a
 * regular app and audioserver refuses it two permissions:
 * - MODIFY_PHONE_STATE: Audio Emoji reach the other person through the Telephony Tx device,
 *   otherwise playback fails with "modify phone state not allowed".
 * - CAPTURE_AUDIO_OUTPUT: call recording reads the VOICE_CALL source, otherwise it fails with
 *   "missing perms for source 4".
 * This reports both permissions to audioserver for the Dialer only; the Dialer does not get them
 * anywhere else.
 */
public class PhoneStateHook {

    private static final String DIALER = "com.google.android.dialer";
    private static final Set<String> PERMISSIONS = new HashSet<>(Arrays.asList(
        "android.permission.MODIFY_PHONE_STATE",
        "android.permission.CAPTURE_AUDIO_OUTPUT"
    ));
    private static final String PROVIDER = "com.android.server.audio.AudioServerPermissionProvider";

    static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> providerClass = XposedHelpers.findClass(PROVIDER, lpparam.classLoader);
            int hooked = 0;

            // Hook every constructor that takes exactly one BiPredicate: that is the permission
            // callback. The exact class is required (not a subtype), because the replacement
            // below is a plain lambda.
            for (Constructor<?> constructor : providerClass.getDeclaredConstructors()) {
                final int callbackIndex = predicateIndex(constructor.getParameterTypes());
                if (callbackIndex < 0) continue;

                XposedBridge.hookMethod(constructor, new XC_MethodHook() {
                    @Override
                    @SuppressWarnings("unchecked")
                    protected void beforeHookedMethod(MethodHookParam param) {
                        final Object self = param.thisObject;
                        final BiPredicate<Integer, String> original =
                            (BiPredicate<Integer, String>) param.args[callbackIndex];
                        param.args[callbackIndex] = (BiPredicate<Integer, String>) (uid, perm) ->
                            original.test(uid, perm)
                                || (PERMISSIONS.contains(perm) && isDialer(self, uid));
                    }
                });
                hooked++;
                XposedBridge.log("[PhoneStateHook] hooked constructor "
                    + Arrays.toString(constructor.getParameterTypes())
                    + " (permission callback at argument " + callbackIndex + ")");
            }

            if (hooked == 0) {
                StringBuilder signatures = new StringBuilder();
                for (Constructor<?> constructor : providerClass.getDeclaredConstructors()) {
                    if (signatures.length() > 0) signatures.append("; ");
                    signatures.append(Arrays.toString(constructor.getParameterTypes()));
                }
                XposedBridge.log("[PhoneStateHook] no usable constructor in " + PROVIDER
                    + "; available: " + signatures + "; permission override not applied");
            }
        } catch (Throwable t) {
            XposedBridge.log("[PhoneStateHook] error: " + t);
        }
    }

    /** Index of the single parameter whose type is exactly BiPredicate, or -1 if none or several. */
    private static int predicateIndex(Class<?>[] types) {
        int found = -1;
        for (int i = 0; i < types.length; i++) {
            if (types[i] == BiPredicate.class) {
                if (found >= 0) return -1;
                found = i;
            }
        }
        return found;
    }

    private static volatile boolean lookupErrorLogged;

    private static boolean isDialer(Object provider, Integer uid) {
        try {
            Map<?, ?> packages =
                (Map<?, ?>) XposedHelpers.getObjectField(provider, "mPackageMap");
            Object entry = packages.get(uid % 100000);
            if (entry instanceof Collection) {
                return ((Collection<?>) entry).contains(DIALER);
            }
            if (entry instanceof Map) {
                return ((Map<?, ?>) entry).containsKey(DIALER);
            }
            return false;
        } catch (Throwable t) {
            if (!lookupErrorLogged) {
                lookupErrorLogged = true;
                XposedBridge.log("[PhoneStateHook] lookup error (logged once): " + t);
            }
            return false;
        }
    }
}
