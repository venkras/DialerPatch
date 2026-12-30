package com.venkras.dialerpatch;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class UwupadKey {
    private static final String ALIAS = "dialerpatch.uwupad.v1";
    private static File file(Context c) { return new File(c.getNoBackupFilesDir(), "uwupad.key"); }
    static boolean exists(Context c) { return file(c).isFile(); }

    private static SecretKey secret(boolean create) throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (keys.containsAlias(ALIAS)) return (SecretKey) keys.getKey(ALIAS, null);
        if (!create) throw new IOException();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }

    static synchronized void save(Context c, String key) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, secret(true));
        byte[] iv = cipher.getIV();
        if (iv.length != 12) throw new IOException();
        byte[] ciphertext = cipher.doFinal(key.getBytes(StandardCharsets.UTF_8));
        File tmp = File.createTempFile("uw-", ".tmp", c.getNoBackupFilesDir());
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(iv);
                out.write(ciphertext);
                out.getFD().sync();
            }
            Files.move(tmp.toPath(), file(c).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { tmp.delete(); }
    }

    static synchronized String read(Context c) throws UwupadClient.Failure {
        try {
            if (file(c).length() > 1024) throw new IOException();
            byte[] data = Files.readAllBytes(file(c).toPath());
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secret(false), new GCMParameterSpec(128, data, 0, 12));
            return new String(cipher.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8);
        } catch (Exception failure) { throw new UwupadClient.Failure(R.string.uw_storage); }
    }

    static synchronized void remove(Context c) throws Exception {
        Files.deleteIfExists(file(c).toPath());
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        keys.deleteEntry(ALIAS);
    }
}
