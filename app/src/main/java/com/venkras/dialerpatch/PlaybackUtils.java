package com.venkras.dialerpatch;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Small reflection helpers shared by the audio hooks. Dialer's playback handle
 * is an obfuscated interface with four no-argument methods: three return a
 * future and one is the void "cancel/stop" method.
 */
final class PlaybackUtils {

    private PlaybackUtils() {
    }

    static Method unique(java.util.List<org.luckypray.dexkit.result.MethodData> methods,
                         ClassLoader loader, java.util.function.Predicate<Method> accepts) {
        Method selected = null;
        for (org.luckypray.dexkit.result.MethodData data : methods) {
            try {
                Method method = data.getMethodInstance(loader);
                if (!accepts.test(method)) continue;
                if (selected != null) return null;
                selected = method;
            } catch (Throwable ignored) {
                // Method not present in this process.
            }
        }
        return selected;
    }

    static boolean callable(Method m) {
        return !Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 0
            && "call".equals(m.getName()) && java.util.concurrent.Callable.class
                .isAssignableFrom(m.getDeclaringClass()) && m.getReturnType() == Object.class;
    }

    static boolean playerAnchor(Method m) {
        return !Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
            && java.util.concurrent.Future.class.isAssignableFrom(m.getReturnType());
    }

    static boolean sonicBranch(Object self) {
        if (self == null) return false;
        try {
            Field id = self.getClass().getDeclaredField("$cid");
            id.setAccessible(true);
            return id.getType() == int.class && id.getInt(self) == 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isFramework(Class<?> c) {
        String n = c.getName();
        return n.startsWith("java.") || n.startsWith("android.") || n.startsWith("javax.")
            || n.startsWith("kotlin.") || n.startsWith("dalvik.") || n.startsWith("j$.");
    }

    static Object findDirectField(Object owner, Class<?> type) {
        if (owner == null) {
            return null;
        }
        for (Field f : owner.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            try {
                f.setAccessible(true);
                Object v = f.get(owner);
                if (v != null && type.isInstance(v)) {
                    return v;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** Looks in the owner's fields and then one level down. */
    static Object findNestedField(Object owner, Class<?> type) {
        if (owner == null) {
            return null;
        }
        Object direct = findDirectField(owner, type);
        if (direct != null) {
            return direct;
        }
        for (Field f : owner.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            try {
                f.setAccessible(true);
                Object v = f.get(owner);
                if (v == null || isFramework(v.getClass())) {
                    continue;
                }
                Object nested = findDirectField(v, type);
                if (nested != null) {
                    return nested;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static Method cancelMethod(Class<?> c) {
        if (c == null) {
            return null;
        }
        Method selected = null;
        for (Class<?> i : c.getInterfaces()) {
            Method m = cancelMethodInInterface(i);
            if (m == null) continue;
            if (selected != null) return null;
            selected = m;
        }
        return selected;
    }

    private static Method cancelMethodInInterface(Class<?> i) {
        Method[] methods = i.getDeclaredMethods();
        if (methods.length != 4) {
            return null;
        }
        Method voidMethod = null;
        int nonVoid = 0;
        for (Method m : methods) {
            if (m.getParameterTypes().length != 0 || Modifier.isStatic(m.getModifiers())) {
                return null;
            }
            if (m.getReturnType() == void.class) {
                if (voidMethod != null) {
                    return null;
                }
                voidMethod = m;
            } else {
                if (!java.util.concurrent.Future.class.isAssignableFrom(m.getReturnType())) return null;
                nonVoid++;
            }
        }
        return (voidMethod != null && nonVoid == 3) ? voidMethod : null;
    }

    static boolean stopHandle(Object handle) {
        if (handle == null) {
            return false;
        }
        Method m = cancelMethod(handle.getClass());
        if (m == null) {
            return false;
        }
        try {
            m.setAccessible(true);
            m.invoke(handle);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
