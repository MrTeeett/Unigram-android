package org.unigram.android.settings;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.Utilities;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/** Clipboard snapshots live in the application's cache, never beside the source file. */
public final class UnigramMediaClipboard {
    private UnigramMediaClipboard() {}

    public static File source(MessageObject message) {
        File file = FileLoader.getInstance(message.currentAccount).getPathToMessage(message.messageOwner);
        if (!file.isFile() && message.messageOwner.attachPath != null && !message.messageOwner.attachPath.isEmpty()) {
            file = new File(message.messageOwner.attachPath);
        }
        return file;
    }

    public static void copy(File source, boolean sticker, Long frameMs, java.util.function.Consumer<Boolean> done) {
        Utilities.globalQueue.postRunnable(() -> {
            Bitmap bitmap = null;
            File output = null;
            boolean success = false;
            try {
                if (source == null || !source.isFile()) throw new java.io.IOException("Media is not downloaded");
                File directory = new File(ApplicationLoader.applicationContext.getFilesDir(), "cache/nx-clipboard");
                if (!directory.isDirectory() && !directory.mkdirs()) throw new java.io.IOException("Clipboard cache unavailable");
                File[] old = directory.listFiles();
                if (old != null) {
                    java.util.Arrays.sort(old, java.util.Comparator.comparingLong(File::lastModified).reversed());
                    for (int i = 7; i < old.length; i++) old[i].delete();
                }
                String extension = frameMs != null ? ".png" : sticker ? ".webp" : source.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".webp") ? ".webp"
                        : source.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".png") ? ".png" : ".jpg";
                output = File.createTempFile("media-", extension, directory);
                if (frameMs != null || sticker) {
                    if (frameMs != null) {
                        bitmap = SendMessagesHelper.createVideoThumbnailAtTime(source.getAbsolutePath(), frameMs * 1000);
                    } else {
                        BitmapFactory.Options options = new BitmapFactory.Options();
                        options.inJustDecodeBounds = true;
                        BitmapFactory.decodeFile(source.getAbsolutePath(), options);
                        options.inSampleSize = 1;
                        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 1024) options.inSampleSize *= 2;
                        options.inJustDecodeBounds = false;
                        bitmap = BitmapFactory.decodeFile(source.getAbsolutePath(), options);
                    }
                    if (bitmap == null) throw new java.io.IOException("Unable to decode media");
                    int bound = sticker ? 512 : 1280;
                    int largest = Math.max(bitmap.getWidth(), bitmap.getHeight());
                    if (largest > bound) {
                        Bitmap scaled = Bitmap.createScaledBitmap(bitmap, Math.max(1, bitmap.getWidth() * bound / largest),
                                Math.max(1, bitmap.getHeight() * bound / largest), true);
                        if (scaled != bitmap) bitmap.recycle();
                        bitmap = scaled;
                    }
                    try (FileOutputStream stream = new FileOutputStream(output)) {
                        Bitmap.CompressFormat format = frameMs != null ? Bitmap.CompressFormat.PNG
                                : Build.VERSION.SDK_INT >= 30 ? Bitmap.CompressFormat.WEBP_LOSSLESS : Bitmap.CompressFormat.WEBP;
                        if (!bitmap.compress(format, 100, stream)) throw new java.io.IOException("Unable to encode media");
                    }
                } else {
                    if (source.length() > 32L * 1024 * 1024) throw new java.io.IOException("Image is too large for clipboard");
                    try (FileInputStream in = new FileInputStream(source); FileOutputStream out = new FileOutputStream(output)) {
                        byte[] buffer = new byte[32 * 1024];
                        int size, total = 0;
                        while ((size = in.read(buffer)) >= 0) {
                            total += size;
                            if (total > 32 * 1024 * 1024) throw new java.io.IOException("Image is too large for clipboard");
                            out.write(buffer, 0, size);
                        }
                    }
                }
                success = true;
            } catch (Exception e) {
                FileLog.e(e);
                if (output != null) output.delete();
            } finally {
                if (bitmap != null) bitmap.recycle();
            }
            final File snapshot = output;
            final boolean ready = success;
            AndroidUtilities.runOnUIThread(() -> {
                boolean copied = false;
                if (ready) {
                    try {
                        Context context = ApplicationLoader.applicationContext;
                        Uri uri = FileProvider.getUriForFile(context, ApplicationLoader.getApplicationId() + ".provider", snapshot);
                        ((ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE))
                                .setPrimaryClip(ClipData.newUri(context.getContentResolver(), "Image", uri));
                        copied = true;
                    } catch (Exception e) { FileLog.e(e); }
                }
                if (done != null) done.accept(copied);
            });
        });
    }
}
