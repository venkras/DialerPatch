package com.venkras.dialerpatch;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.wrap.DexMethod;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.CRC32;

/** One snapshot per handleLoadPackage. No bridge or native search result escapes scan(). */
final class HookIndex {
    enum Target {
        ENABLED("com/android/dialer/sonic/impl/SonicEnabledFn", true),
        SONIC("playAudioForLocalOrRemoteInternal"),
        BUTTON("call is RTT call, not showing sonic"),
        PLAYER("state change to blocking"),
        PLAY("playAllowingMutedCall(%s)"),
        RECORD("Call recording is disabled in the current country"),
        GEOFENCE("withinCallRecordingGeoFence"),
        TTS("com/android/dialer/audio/audioinjector/fileprovider/BaseTtsInstance", true),
        CHIP("caller_id_crowdsourcing_opt_in_chip");

        final String anchor;
        final boolean classes;

        Target(String anchor) { this(anchor, false); }

        Target(String anchor, boolean classes) {
            this.anchor = anchor;
            this.classes = classes;
        }
    }

    private static final int SCHEMA = 1;
    private static final int MAX_BYTES = 65536;
    private static final int MAX_MATCHES = 64;
    private final EnumMap<Target, List<String>> names = new EnumMap<>(Target.class);
    private final EnumMap<Target, List<Method>> methods = new EnumMap<>(Target.class);
    private boolean complete = true;

    List<Method> methods(Target key) {
        return methods.getOrDefault(key, Collections.emptyList());
    }

    List<String> classes(Target key) {
        return names.getOrDefault(key, Collections.emptyList());
    }

    static HookIndex scan(DexKitBridge bridge, ClassLoader loader, Consumer<String> log) {
        HookIndex index = new HookIndex();
        for (Target key : Target.values()) {
            try {
                if (key.classes) {
                    List<String> found = new ArrayList<>();
                    for (ClassData data : bridge.findClass(FindClass.create()
                            .matcher(ClassMatcher.create().usingStrings(key.anchor)))) {
                        found.add(data.getName());
                    }
                    index.names.put(key, found);
                } else {
                    List<Method> found = new ArrayList<>();
                    for (MethodData data : bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create().usingStrings(key.anchor)))) {
                        try {
                            found.add(data.getMethodInstance(loader));
                        } catch (Throwable unavailable) {
                            // Preserve usable matches for this launch, retry the search next time.
                            index.complete = false;
                            log.accept(key + " method unavailable: " + unavailable.getClass().getSimpleName());
                        }
                    }
                    index.methods.put(key, found);
                }
            } catch (Throwable error) {
                index.complete = false;
                log.accept(key + " search failed: " + error.getClass().getSimpleName());
            }
            int count = key.classes ? index.classes(key).size() : index.methods(key).size();
            if (count == 0 || count > MAX_MATCHES) {
                index.complete = false;
                log.accept(key + " unexpected match count=" + count);
            }
        }
        return index;
    }

    // Keep every candidate. Installers must apply the same signature and uniqueness checks on hits.
    boolean save(File file, String identity) throws IOException {
        if (!complete) return false;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(SCHEMA);
            out.writeUTF(identity);
            for (Target key : Target.values()) {
                out.writeUTF(key.anchor);
                if (key.classes) {
                    out.writeInt(classes(key).size());
                    for (String name : classes(key)) out.writeUTF(name);
                } else {
                    out.writeInt(methods(key).size());
                    for (Method method : methods(key)) out.writeUTF(new DexMethod(method).toString());
                }
            }
            CRC32 crc = new CRC32();
            crc.update(bytes.toByteArray());
            out.writeLong(crc.getValue());
        }
        if (bytes.size() > MAX_BYTES) return false;
        File temp = File.createTempFile(".dialer-index-", ".tmp", file.getParentFile());
        try {
            Files.write(temp.toPath(), bytes.toByteArray());
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
            return true;
        } finally {
            temp.delete();
        }
    }

    static HookIndex load(File file, String identity, ClassLoader loader) throws IOException, ReflectiveOperationException {
        byte[] bytes;
        try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
            long length = file.length();
            if (length < 12 || length > MAX_BYTES) throw new IOException("size");
            bytes = new byte[(int) length];
            input.readFully(bytes);
            if (input.read() != -1) throw new IOException("size changed");
        }
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, bytes.length - 8);
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes, bytes.length - 8, 8))) {
            if (input.readLong() != crc.getValue()) throw new IOException("checksum");
        }
        HookIndex index = new HookIndex();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes, 0, bytes.length - 8))) {
            if (in.readInt() != SCHEMA || !identity.equals(in.readUTF())) return null;
            for (Target key : Target.values()) {
                if (!key.anchor.equals(in.readUTF())) return null;
                int count = in.readInt();
                if (count < 1 || count > MAX_MATCHES) throw new IOException("count");
                if (key.classes) {
                    List<String> found = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        String name = in.readUTF();
                        Class.forName(name, false, loader);
                        found.add(name);
                    }
                    index.names.put(key, found);
                } else {
                    List<Method> found = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        String descriptor = in.readUTF();
                        Method method = new DexMethod(descriptor).getMethodInstance(loader);
                        if (!descriptor.equals(new DexMethod(method).toString())) return null;
                        found.add(method);
                    }
                    index.methods.put(key, found);
                }
            }
            if (in.available() != 0) throw new IOException("trailing bytes");
        }
        return index;
    }
}
