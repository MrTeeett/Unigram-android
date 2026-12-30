package org.unigram.android.security;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.AtomicFile;

import org.telegram.messenger.ApplicationLoader;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;

public final class UnigramProfileFiles {
    public static final int MAX_BYTES = 128 * 1024 * 1024;
    private UnigramProfileFiles() { }

    private static boolean privateName(String name) {
        name = name.toLowerCase(Locale.ROOT);
        return name.startsWith("news_translations_") && name.endsWith(".dat")
                || name.endsWith(".attheme") || name.endsWith(".wp")
                || (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png")) && (name.contains("_wp") || name.contains("wallpaper")
                || name.endsWith("_v5.jpg") || name.endsWith("_v8_debug.jpg"));
    }

    public static boolean isPrivate(File file) {
        return isPrivate(file, ApplicationLoader.applicationContext.getFilesDir());
    }

    static boolean isPrivate(File file, File directory) {
        if (file == null || !privateName(file.getName())) return false;
        String root = directory.getAbsolutePath() + File.separator;
        if (file.getAbsolutePath().startsWith(root)) return true;
        try { return file.getCanonicalPath().startsWith(root); }
        catch (IOException e) { throw new UnigramDeviceProfile.LockedException(); }
    }

    private static String purpose(File file) throws IOException {
        String root = ApplicationLoader.applicationContext.getFilesDir().getCanonicalPath() + File.separator;
        String path = file.getCanonicalPath();
        if (!path.startsWith(root)) throw new IOException();
        return "private-file:" + path.substring(root.length());
    }

    private static byte[] read(AtomicFile file) throws IOException {
        try (InputStream input = file.openRead(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int amount;
            while ((amount = input.read(buffer)) != -1) {
                if (output.size() > MAX_BYTES + 128 - amount) throw new IOException();
                output.write(buffer, 0, amount);
            }
            return output.toByteArray();
        }
    }

    public static void write(File file, byte[] data) throws IOException {
        UnigramDeviceProfile.write(new AtomicFile(file), UnigramDeviceProfile.sealFile(purpose(file), data));
    }

    public static void migrate(File directory) throws IOException {
        File[] files = directory.listFiles();
        if (files == null) throw new IOException();
        HashSet<File> names = new HashSet<>();
        for (File file : files) {
            String name = file.getName();
            if (name.endsWith(".bak") || name.endsWith(".new")) name = name.substring(0, name.length() - 4);
            File base = new File(directory, name);
            if (isPrivate(base)) names.add(base);
        }
        for (File file : names) {
            AtomicFile atomic = new AtomicFile(file);
            byte[] blob = read(atomic);
            if (UnigramDeviceProfile.isProtected(blob)) {
                byte[] plaintext = UnigramDeviceProfile.openFile(purpose(file), blob);
                try { if (!UnigramDeviceProfile.isEncryptionEnabled()) write(file, plaintext); }
                finally { Arrays.fill(plaintext, (byte) 0); }
            } else {
                if (!UnigramDeviceProfile.canMigratePrivateFiles()) throw new IOException();
                try { write(file, blob); }
                finally { Arrays.fill(blob, (byte) 0); }
            }
        }
    }

    public static OutputStream output(String path) throws IOException { return output(new File(path)); }

    public static OutputStream output(File file) throws IOException {
        if (!isPrivate(file)) return new FileOutputStream(file);
        return new ByteArrayOutputStream() {
            private boolean closed;
            private boolean failed;
            @Override public synchronized void write(byte[] value, int offset, int length) {
                if (closed || failed || length > MAX_BYTES - count) {
                    failed = true;
                    throw new UnigramDeviceProfile.LockedException();
                }
                super.write(value, offset, length);
            }
            @Override public synchronized void write(int value) {
                if (closed || failed || count == MAX_BYTES) { failed = true; throw new UnigramDeviceProfile.LockedException(); }
                super.write(value);
            }
            @Override public void close() throws IOException {
                if (closed) return;
                closed = true;
                try {
                    if (failed) throw new IOException();
                    UnigramProfileFiles.write(file, toByteArray());
                } finally { Arrays.fill(buf, (byte) 0); reset(); }
            }
        };
    }

    public static Input input(String path) throws IOException { return input(new File(path)); }
    public static Input input(File file) throws IOException { return new Input(file); }

    public static final class Input extends InputStream {
        private final RandomAccessFile file;
        private final byte[] bytes;
        private int position;
        private boolean closed;

        private Input(File path) throws IOException {
            if (isPrivate(path)) {
                bytes = UnigramDeviceProfile.openFile(purpose(path), UnigramProfileFiles.read(new AtomicFile(path)));
                file = null;
            } else { file = new RandomAccessFile(path, "r"); bytes = null; }
        }

        private void requireOpen() throws IOException { if (closed) throw new IOException("Private file reader is closed"); }
        public long length() throws IOException { requireOpen(); return bytes != null ? bytes.length : file.length(); }
        public FileDescriptor getFD() throws IOException {
            requireOpen();
            if (file == null) throw new IOException("Protected files have no plaintext descriptor");
            return file.getFD();
        }
        public void position(long value) throws IOException { seek(value); }
        public void seek(long value) throws IOException {
            requireOpen();
            if (value < 0 || bytes != null && value > bytes.length) throw new IOException();
            if (file != null) file.seek(value);
            else position = (int) value;
        }
        @Override public int read() throws IOException {
            requireOpen();
            return file != null ? file.read() : position == bytes.length ? -1 : bytes[position++] & 0xff;
        }
        @Override public int read(byte[] value, int offset, int length) throws IOException {
            requireOpen();
            if (offset < 0 || length < 0 || offset > value.length - length) throw new IndexOutOfBoundsException();
            if (length == 0) return 0;
            if (file != null) return file.read(value, offset, length);
            if (position == bytes.length) return -1;
            int amount = Math.min(length, bytes.length - position);
            System.arraycopy(bytes, position, value, offset, amount);
            position += amount;
            return amount;
        }
        @Override public long skip(long amount) throws IOException {
            long current = file != null ? file.getFilePointer() : position;
            long count = Math.max(0, Math.min(amount, length() - current));
            seek(current + count);
            return count;
        }
        @Override public int available() throws IOException {
            return (int) Math.min(Integer.MAX_VALUE, length() - (file != null ? file.getFilePointer() : position));
        }
        @Override public void close() throws IOException {
            if (closed) return;
            closed = true;
            if (file != null) file.close();
            else Arrays.fill(bytes, (byte) 0);
        }
    }

    public static Bitmap decodeFile(String path, BitmapFactory.Options options) {
        if (!isPrivate(new File(path))) return BitmapFactory.decodeFile(path, options);
        try (Input input = input(path)) { return BitmapFactory.decodeStream(input, null, options); }
        catch (IOException e) { return null; }
    }

    public static Bitmap decodeFile(String path) { return decodeFile(path, null); }

    public static Drawable drawable(String path) {
        if (!isPrivate(new File(path))) return Drawable.createFromPath(path);
        Bitmap bitmap = decodeFile(path);
        return bitmap == null ? null : new BitmapDrawable(ApplicationLoader.applicationContext.getResources(), bitmap);
    }
}
