package com.venkras.dialerpatch;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Keeps the Audio Emoji button visible in a call when the dialer cannot yet tell
 * whether the number belongs to a business.
 *
 * <p>The dialer decides whether to show the button in an anonymous Callable
 * (SonicPreconditions). It waits for 12 futures and then checks them one by one.
 * For the business check it uses {@code Optional<Boolean>.orElse(true)}, so an
 * <em>empty</em> Optional ("still checking") hides the button. On some builds the
 * lookup never finishes, and the button never appears.
 *
 * <p>This hook lets the dialer finish its own evaluation first. Only if the result
 * is false, the business Optional is empty, and every other condition passes, the
 * result is changed to true. A real "yes, it is a business" answer is never touched.
 *
 * <p>The Callable's fields are obfuscated, so they are found by type and by their
 * declaration order, which follows the order in which the dialer reads them:
 * <pre>
 *  0 RTT call          4 business (Optional)   8 atlas upgrade (Optional)
 *  1 emergency call    5 voicemail number      9 MDD resources downloaded
 *  2 emergency callback 6 conference call     10 Sonic enabled in settings
 *  3 video call        7 xatu upgrade (Optional) 11 call state (not needed)
 * </pre>
 * Before changing anything the hook replays the dialer's own logic on these values
 * and compares it with the real result. If the layout is not as expected, or the
 * replay disagrees with the dialer, the hook does nothing and logs one warning.
 */
final class SonicButtonHook {

    private static final String TAG = "[DialerPatch] SonicButton: ";
    private static final String ANCHOR = "call is RTT call, not showing sonic";

    private static final int FUTURE_COUNT = 12;
    private static final int RTT = 0;
    private static final int EMERGENCY = 1;
    private static final int EMERGENCY_CALLBACK = 2;
    private static final int VIDEO = 3;
    private static final int BUSINESS = 4;
    private static final int VOICEMAIL = 5;
    private static final int CONFERENCE = 6;
    private static final int XATU = 7;
    private static final int ATLAS = 8;
    private static final int MDD_READY = 9;
    private static final int SETTING_ON = 10;
    private static final int CALL_STATE = 11;

    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private SonicButtonHook() {
    }

    static void install(XC_LoadPackage.LoadPackageParam lpparam, DexKitBridge bridge) {
        if (bridge == null) {
            return;
        }
        Method call = findCallMethod(bridge, lpparam.classLoader);
        if (call == null) {
            return;
        }
        XposedBridge.hookMethod(call, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (!param.hasThrowable() && shouldForceTrue(param.thisObject, param.getResult())) {
                        param.setResult(Boolean.TRUE);
                        XposedBridge.log(TAG + "business lookup still pending, showing button");
                    }
                } catch (Throwable t) {
                    warnOnce("unexpected error: " + t);
                }
            }
        });
        XposedBridge.log(TAG + "hooked " + call);
    }

    private static Method findCallMethod(DexKitBridge bridge, ClassLoader classLoader) {
        try {
            List<MethodData> found = bridge.findMethod(
                FindMethod.create().matcher(MethodMatcher.create().usingStrings(ANCHOR)));
            Method method = PlaybackUtils.unique(found, classLoader, PlaybackUtils::callable);
            if (method == null) XposedBridge.log(TAG + "no unique Callable, matches=" + found.size());
            return method;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "could not find the target method: " + t);
            return null;
        }
    }

    private static boolean shouldForceTrue(Object callable, Object result) throws Exception {
        if (!Boolean.FALSE.equals(result) || callable == null) {
            return false;
        }
        Boolean[] v = readConditions(callable);
        if (v == null) {
            return false;
        }
        if (replay(v)) {
            // Our copy of the logic says "show", the dialer said "hide": layout is wrong.
            warnOnce("replay disagrees with the dialer, skipping this invocation");
            return false;
        }
        if (v[BUSINESS] != null) {
            return false; // lookup finished, this is a real answer
        }
        v[BUSINESS] = Boolean.FALSE;
        return replay(v);
    }

    /** The dialer's own checks, in its own order. A null Optional value means "empty". */
    private static boolean replay(Boolean[] v) {
        if (v[RTT] || v[EMERGENCY] || v[EMERGENCY_CALLBACK] || v[VIDEO]) {
            return false;
        }
        if (v[BUSINESS] == null || v[BUSINESS]) {
            return false; // empty counts as "business" in the dialer
        }
        if (v[VOICEMAIL] || v[CONFERENCE]) {
            return false;
        }
        if (Boolean.TRUE.equals(v[XATU]) || Boolean.TRUE.equals(v[ATLAS])) {
            return false;
        }
        return v[MDD_READY] && v[SETTING_ON];
    }

    /** Reads the finished futures. Returns null if anything is not as expected. */
    private static Boolean[] readConditions(Object callable) throws Exception {
        Field[] fields = futureFields(callable.getClass());
        if (fields.length != FUTURE_COUNT) {
            warnOnce("expected " + FUTURE_COUNT + " futures, found " + fields.length);
            return null;
        }
        Boolean[] v = new Boolean[FUTURE_COUNT];
        for (int i = 0; i < FUTURE_COUNT; i++) {
            if (i == CALL_STATE) {
                continue;
            }
            Object value = doneValue(fields[i], callable);
            boolean isOptional = i == BUSINESS || i == XATU || i == ATLAS;
            boolean ok = isOptional ? readOptional(value, v, i) : readBoolean(value, v, i);
            if (!ok) {
                warnOnce("unexpected value type at position " + i);
                return null;
            }
        }
        return v;
    }

    /** Future fields of the Callable, ordered by obfuscated name (a, b, ... m). */
    private static Field[] futureFields(Class<?> cls) {
        List<Field> list = new ArrayList<>();
        for (Field f : cls.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && Future.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                list.add(f);
            }
        }
        list.sort(Comparator.comparingInt((Field f) -> f.getName().length())
            .thenComparing(Field::getName));
        return list.toArray(new Field[0]);
    }

    /** The dialer only runs the Callable after all futures finished, so this never waits. */
    private static Object doneValue(Field field, Object owner) throws Exception {
        Object future = field.get(owner);
        if (!(future instanceof Future) || !((Future<?>) future).isDone()) {
            return null;
        }
        return ((Future<?>) future).get();
    }

    private static boolean readBoolean(Object value, Boolean[] out, int index) {
        if (!(value instanceof Boolean)) {
            return false;
        }
        out[index] = (Boolean) value;
        return true;
    }

    /** The dialer uses the desugared j$.util.Optional, so it is read by reflection. */
    private static boolean readOptional(Object value, Boolean[] out, int index)
            throws ReflectiveOperationException {
        if (value == null || !value.getClass().getName().endsWith("Optional")) {
            return false;
        }
        boolean present = (Boolean) value.getClass().getMethod("isPresent").invoke(value);
        if (!present) {
            out[index] = null;
            return true;
        }
        Object inner = value.getClass().getMethod("get").invoke(value);
        if (!(inner instanceof Boolean)) {
            return false;
        }
        out[index] = (Boolean) inner;
        return true;
    }

    private static void warnOnce(String message) {
        if (WARNED.compareAndSet(false, true)) {
            XposedBridge.log(TAG + message);
        }
    }
}
