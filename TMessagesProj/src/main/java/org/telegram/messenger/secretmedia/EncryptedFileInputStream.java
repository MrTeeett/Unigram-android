/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.messenger.secretmedia;

import org.telegram.messenger.SecureDocumentKey;
import org.telegram.messenger.Utilities;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;

public class EncryptedFileInputStream extends FileInputStream {

    private byte[] key = new byte[32];
    private byte[] iv = new byte[16];
    private int fileOffset;
    private int currentMode;
    private org.unigram.android.security.UnigramEncryptedMedia.Reader authenticated;

    private final static int MODE_CTR = 0;
    private final static int MODE_CBC = 1;

    public EncryptedFileInputStream(File file, File keyFile) throws Exception {
        super(file);

        currentMode = MODE_CTR;
        try { authenticated = new org.unigram.android.security.UnigramEncryptedMedia.Reader(file, keyFile); }
        catch (Exception e) { super.close(); throw e; }
    }

    public EncryptedFileInputStream(File file, SecureDocumentKey secureDocumentKey) throws Exception {
        super(file);

        currentMode = MODE_CBC;
        System.arraycopy(secureDocumentKey.file_key, 0, key, 0, key.length);
        System.arraycopy(secureDocumentKey.file_iv, 0, iv, 0, iv.length);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (currentMode == MODE_CTR) {
            int result = authenticated.readAt(fileOffset, b, off, len);
            if (result > 0) fileOffset += result;
            return result;
        }
        if (currentMode == MODE_CBC && fileOffset == 0) {
            byte[] temp = new byte[32];
            super.read(temp, 0, 32);
            Utilities.aesCbcEncryptionByteArraySafe(b, key, iv, off, len, fileOffset, 0);
            fileOffset += 32;
            skip((temp[0] & 0xff) - 32);
        }
        int result = super.read(b, off, len);
        if (currentMode == MODE_CBC) {
            Utilities.aesCbcEncryptionByteArraySafe(b, key, iv, off, len, fileOffset, 0);
        }
        if (result > 0) fileOffset += result;
        return result;
    }

    @Override
    public int read() throws IOException {
        byte[] value = new byte[1];
        return read(value, 0, 1) == -1 ? -1 : value[0] & 0xff;
    }

    @Override
    public int read(byte[] value) throws IOException { return read(value, 0, value.length); }

    @Override
    public void close() throws IOException {
        try { if (authenticated != null) authenticated.close(); }
        finally { super.close(); }
    }

    @Override
    public long skip(long n) throws IOException {
        if (currentMode == MODE_CTR) {
            long amount = Math.max(0, Math.min(n, authenticated.size() - fileOffset));
            fileOffset += amount;
            return amount;
        }
        long amount = super.skip(n);
        fileOffset += amount;
        return amount;
    }

    public static void decryptBytesWithKeyFile(byte[] bytes, int offset, int length, SecureDocumentKey secureDocumentKey) {
        Utilities.aesCbcEncryptionByteArraySafe(bytes, secureDocumentKey.file_key, secureDocumentKey.file_iv, offset, length, 0, 0);
    }

    public static void decryptBytesWithKeyFile(byte[] bytes, int offset, int length, File keyFile) throws Exception {
        org.unigram.android.security.UnigramEncryptedMedia.decryptBuffer(bytes, offset, length, keyFile);
    }
}
