package org.unigram.android.settings;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;

import java.io.File;

public final class UnigramQrReader {
    private UnigramQrReader() {}

    public static void read(Activity activity, File file, Long frameMs, Theme.ResourcesProvider resources) {
        Utilities.globalQueue.postRunnable(() -> {
            String result = null;
            Bitmap image = null;
            try {
                if (file != null && file.isFile()) {
                    if (frameMs != null) {
                        image = SendMessagesHelper.createVideoThumbnailAtTime(file.getAbsolutePath(), frameMs * 1000);
                    } else {
                        BitmapFactory.Options options = new BitmapFactory.Options();
                        options.inJustDecodeBounds = true;
                        BitmapFactory.decodeFile(file.getAbsolutePath(), options);
                        options.inSampleSize = 1;
                        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 2048) options.inSampleSize *= 2;
                        options.inJustDecodeBounds = false;
                        image = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
                    }
                    if (image != null) {
                        int largest = Math.max(image.getWidth(), image.getHeight());
                        if (largest > 2048) {
                            Bitmap scaled = Bitmap.createScaledBitmap(image,
                                    Math.max(1, image.getWidth() * 2048 / largest),
                                    Math.max(1, image.getHeight() * 2048 / largest), true);
                            if (scaled != image) image.recycle();
                            image = scaled;
                        }
                        int width = image.getWidth(), height = image.getHeight();
                        int[] pixels = new int[width * height];
                        image.getPixels(pixels, 0, width, 0, 0, width, height);
                        result = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(width, height, pixels)))).getText();
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (image != null) image.recycle();
            }
            final String text = result;
            AndroidUtilities.runOnUIThread(() -> {
                if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
                AlertDialog.Builder dialog = new AlertDialog.Builder(activity, resources)
                        .setTitle(UnigramChatSettings.russian() ? "QR-код" : "QR code")
                        .setMessage(text == null ? (UnigramChatSettings.russian() ? "QR-код не найден" : "No QR code found") : text)
                        .setNegativeButton(LocaleController.getString(R.string.Close), null);
                if (text != null) {
                    dialog.setNeutralButton(LocaleController.getString(R.string.Copy), (d, which) -> AndroidUtilities.addToClipboard(text));
                    if (text.startsWith("https://") || text.startsWith("http://") || text.startsWith("tg://")) {
                        dialog.setPositiveButton(LocaleController.getString(R.string.Open), (d, which) ->
                                org.telegram.messenger.browser.Browser.openUrl(activity, text));
                    }
                }
                dialog.show();
            });
        });
    }
}
