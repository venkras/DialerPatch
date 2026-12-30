package com.venkras.dialerpatch;

import android.content.Intent;
import android.telecom.Call;
import android.telecom.InCallService;

import java.lang.ref.WeakReference;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/** Telecom owns the calls. Only publish an active interval to the soundpad worker. */
final class SoundpadCalls {
    static final class Interval {
        final long since = System.currentTimeMillis();
        final WeakReference<Call> call;
        Interval(Call call) { this.call = new WeakReference<>(call); }
    }

    private static volatile Interval active;
    private static WeakReference<InCallService> owner = new WeakReference<>(null);

    static Interval current() {
        Interval interval = active;
        Call call = interval == null ? null : interval.call.get();
        // Reject a disconnect even while its main-thread callback is still queued.
        try {
            return call != null && call.getState() == Call.STATE_ACTIVE ? interval : null;
        } catch (Throwable unavailable) {
            return null;
        }
    }

    // All changes originate on the service main thread. Never wait for audio or disk here.
    private static void publish(Call next) {
        Interval old = active;
        if (next == null ? old == null : old != null && old.call.get() == next) return;
        active = next == null ? null : new Interval(next);
        SoundpadHook.callChanged();
    }

    private static void refresh(Call removed) {
        try {
            InCallService service = owner.get();
            if (service != null) {
                for (Call call : service.getCalls()) {
                    if (call != removed && call.getState() == Call.STATE_ACTIVE) {
                        publish(call);
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {}
        publish(null);
    }

    private static final Call.Callback CALLBACK = new Call.Callback() {
        @Override public void onStateChanged(Call call, int state) { refresh(null); }
        @Override public void onCallDestroyed(Call call) { refresh(call); }
    };

    static void install(ClassLoader loader) {
        try {
            Class<?> type = Class.forName("com.android.incallui.InCallServiceImpl", false, loader)
                .asSubclass(InCallService.class);
            XC_MethodHook reset = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (owner.get() == p.thisObject) {
                        owner.clear();
                        publish(null);
                    }
                }
            };
            XposedBridge.hookMethod(type.getDeclaredMethod("onUnbind", Intent.class), reset);
            XposedBridge.hookMethod(type.getDeclaredMethod("onDestroy"), reset);
            XposedBridge.hookMethod(type.getDeclaredMethod("onCallRemoved", Call.class), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    Call call = (Call) p.args[0];
                    if (owner.get() == p.thisObject) refresh(call);
                    try { call.unregisterCallback(CALLBACK); } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookMethod(type.getDeclaredMethod("onCallAdded", Call.class), new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) return;
                    owner = new WeakReference<>((InCallService) p.thisObject);
                    try {
                        ((Call) p.args[0]).registerCallback(CALLBACK);
                        refresh(null);
                    } catch (Throwable ignored) {
                        publish(null);
                    }
                }
            });
            HookReport.installed(HookReport.Target.SoundpadCalls);
            XposedBridge.log("[Soundpad] call monitor installed");
        } catch (Throwable t) {
            XposedBridge.log("[Soundpad] call monitor unavailable: " + t.getClass().getSimpleName());
        }
    }

    private SoundpadCalls() {}
}
