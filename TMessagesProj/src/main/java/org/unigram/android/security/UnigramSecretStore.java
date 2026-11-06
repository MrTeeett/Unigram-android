package org.unigram.android.security;

import android.annotation.TargetApi;
import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Small Android-only secret store backed by a non-exportable AndroidKeyStore
 * key. Only authenticated ciphertext is written to the app's no-backup area.
 * API levels without AES/GCM AndroidKeyStore support fail closed.
 */
public final class UnigramSecretStore {
    private static final Object LOCK = new Object();
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "unigram.secrets.aes_gcm.v1";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final String DIRECTORY = "unigram-secrets-v1";
    private static final String AAD_PREFIX = "unigram-secret-v1:";
    private static final int MAGIC = 0x55475331;
    private static final int FORMAT_VERSION = 1;
    private static final int GCM_TAG_BITS = 128;
    private static final int MAX_SECRET_BYTES = 16 * 1024;
    private static final int MAX_CIPHERTEXT_BYTES = MAX_SECRET_BYTES + 1024;

    public static final class StoreException extends Exception {
        public StoreException() {
            super("Secure storage is unavailable");
        }
    }

    private static final class MalformedBlobException extends Exception {
    }

    private static final class MissingKeyException extends GeneralSecurityException {
    }

    private UnigramSecretStore() {
    }

    public static boolean isAvailable(Context context) {
        if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return false;
        }
        try {
            final KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
            keyStore.load(null);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static boolean contains(Context context, String secretId) {
        synchronized (LOCK) {
            if (!isAvailable(context)) {
                return false;
            }
            try (DataInputStream ignored = new DataInputStream(
                    atomicFile(context, secretId).openRead())) {
                return true;
            } catch (StoreException | IOException | RuntimeException ignored) {
                return false;
            }
        }
    }

    public static void put(Context context, String secretId, String value)
            throws StoreException {
        if (value == null || value.isEmpty()) {
            delete(context, secretId);
            return;
        }
        synchronized (LOCK) {
            requireAvailable(context);
            final byte[] plaintext = value.getBytes(StandardCharsets.UTF_8);
            byte[] ciphertext = null;
            if (plaintext.length > MAX_SECRET_BYTES) {
                Arrays.fill(plaintext, (byte) 0);
                throw new StoreException();
            }
            try {
                final Cipher cipher = Cipher.getInstance(CIPHER);
                cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
                cipher.updateAAD(aad(secretId));
                ciphertext = cipher.doFinal(plaintext);
                writeBlob(atomicFile(context, secretId), cipher.getIV(), ciphertext);
            } catch (GeneralSecurityException | IOException | RuntimeException e) {
                throw new StoreException();
            } finally {
                Arrays.fill(plaintext, (byte) 0);
                if (ciphertext != null) {
                    Arrays.fill(ciphertext, (byte) 0);
                }
            }
        }
    }

    public static String get(Context context, String secretId)
            throws StoreException {
        synchronized (LOCK) {
            requireAvailable(context);
            final AtomicFile file = atomicFile(context, secretId);
            byte[] ciphertext = null;
            byte[] plaintext = null;
            try (DataInputStream input = new DataInputStream(file.openRead())) {
                if (input.readInt() != MAGIC || input.readInt() != FORMAT_VERSION) {
                    throw new MalformedBlobException();
                }
                final int ivLength = input.readInt();
                if (ivLength < 12 || ivLength > 32) {
                    throw new MalformedBlobException();
                }
                final byte[] iv = new byte[ivLength];
                input.readFully(iv);
                final int ciphertextLength = input.readInt();
                if (ciphertextLength < 16 || ciphertextLength > MAX_CIPHERTEXT_BYTES) {
                    throw new MalformedBlobException();
                }
                ciphertext = new byte[ciphertextLength];
                input.readFully(ciphertext);
                if (input.read() != -1) {
                    throw new MalformedBlobException();
                }

                final SecretKey key = getExistingKey();
                if (key == null) {
                    throw new MissingKeyException();
                }
                final Cipher cipher = Cipher.getInstance(CIPHER);
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
                cipher.updateAAD(aad(secretId));
                plaintext = cipher.doFinal(ciphertext);
                if (plaintext.length > MAX_SECRET_BYTES) {
                    throw new MalformedBlobException();
                }
                return new String(plaintext, StandardCharsets.UTF_8);
            } catch (FileNotFoundException e) {
                return null;
            } catch (EOFException | MalformedBlobException
                    | MissingKeyException | BadPaddingException e) {
                discardInvalidRecord(file);
                throw new StoreException();
            } catch (GeneralSecurityException | IOException | RuntimeException e) {
                if (isPermanentKeyFailure(e)) {
                    discardInvalidRecord(file);
                }
                throw new StoreException();
            } finally {
                if (ciphertext != null) {
                    Arrays.fill(ciphertext, (byte) 0);
                }
                if (plaintext != null) {
                    Arrays.fill(plaintext, (byte) 0);
                }
            }
        }
    }

    public static void delete(Context context, String secretId) throws StoreException {
        synchronized (LOCK) {
            validateSecretId(secretId);
            if (context == null) {
                throw new StoreException();
            }
            try {
                atomicFile(context, secretId).delete();
            } catch (RuntimeException e) {
                throw new StoreException();
            }
        }
    }

    private static void requireAvailable(Context context) throws StoreException {
        if (!isAvailable(context)) {
            throw new StoreException();
        }
    }

    private static byte[] aad(String secretId) throws StoreException {
        validateSecretId(secretId);
        return (AAD_PREFIX + secretId).getBytes(StandardCharsets.UTF_8);
    }

    private static AtomicFile atomicFile(Context context, String secretId)
            throws StoreException {
        validateSecretId(secretId);
        if (context == null) {
            throw new StoreException();
        }
        try {
            final File directory = new File(context.getNoBackupFilesDir(), DIRECTORY);
            if ((!directory.isDirectory() && !directory.mkdirs()) || !directory.isDirectory()) {
                throw new StoreException();
            }
            return new AtomicFile(new File(directory, secretId + ".bin"));
        } catch (RuntimeException e) {
            throw new StoreException();
        }
    }

    private static void validateSecretId(String secretId) throws StoreException {
        if (secretId == null || !secretId.matches("[a-z0-9_]{1,64}")) {
            throw new StoreException();
        }
    }

    private static void discardInvalidRecord(AtomicFile file) {
        try {
            file.delete();
        } catch (RuntimeException ignored) {
            // The caller still receives no plaintext. A later read retries deletion.
        }
    }

    private static boolean isPermanentKeyFailure(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if ("android.security.keystore.KeyPermanentlyInvalidatedException"
                    .equals(current.getClass().getName())) {
                return true;
            }
        }
        return false;
    }

    private static SecretKey getExistingKey() throws GeneralSecurityException, IOException {
        final KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
        keyStore.load(null);
        final java.security.Key key = keyStore.getKey(KEY_ALIAS, null);
        return key instanceof SecretKey ? (SecretKey) key : null;
    }

    @TargetApi(Build.VERSION_CODES.M)
    private static SecretKey getOrCreateKey() throws GeneralSecurityException, IOException {
        final SecretKey existing = getExistingKey();
        if (existing != null) {
            return existing;
        }
        final KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build());
        return generator.generateKey();
    }

    private static void writeBlob(AtomicFile file, byte[] iv, byte[] ciphertext)
            throws IOException {
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            final DataOutputStream output = new DataOutputStream(stream);
            output.writeInt(MAGIC);
            output.writeInt(FORMAT_VERSION);
            output.writeInt(iv.length);
            output.write(iv);
            output.writeInt(ciphertext.length);
            output.write(ciphertext);
            output.flush();
            file.finishWrite(stream);
        } catch (IOException | RuntimeException e) {
            if (stream != null) {
                file.failWrite(stream);
            }
            throw e;
        }
    }
}
