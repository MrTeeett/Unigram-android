package org.unigram.android.security;

import android.content.Context;
import android.util.AtomicFile;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

public final class UnigramEncryptionMode {
    private static volatile boolean enabled = true;
    private static volatile boolean choiceRequired;
    private static volatile boolean disabling;
    private static volatile boolean enabling;

    private UnigramEncryptionMode() { }

    private static AtomicFile choice(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "unigram-encryption-mode"));
    }

    private static AtomicFile pending(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "unigram-encryption-pending"));
    }

    static boolean load(Context context, boolean protectedProfile) throws IOException {
        byte[] mode = UnigramDeviceProfile.exists(choice(context)) ? UnigramDeviceProfile.read(choice(context)) : new byte[0];
        if (mode.length != 0 && !Arrays.equals(mode, bytes("enabled")) && !Arrays.equals(mode, bytes("disabled"))) {
            throw new IOException("Invalid encryption mode");
        }
        enabled = !Arrays.equals(mode, bytes("disabled"));
        choiceRequired = mode.length == 0 && !protectedProfile;
        disabling = false;
        enabling = false;
        if (UnigramDeviceProfile.exists(pending(context))) {
            byte[] request = UnigramDeviceProfile.read(pending(context));
            if (Arrays.equals(request, bytes("enable"))) {
                UnigramDeviceProfile.write(choice(context), bytes("enabled"));
                enabled = true;
                choiceRequired = false;
                enabling = true;
            } else if (UnigramDeviceProfile.isProtected(request)) {
                if (protectedProfile) {
                    enabled = true;
                    disabling = true;
                    choiceRequired = false;
                } else if (!enabled && !choiceRequired) {
                    pending(context).delete();
                } else throw new IOException("Encryption transition is unavailable");
            } else throw new IOException("Invalid encryption transition");
        }
        if (!choiceRequired && !enabled && protectedProfile && !disabling) {
            throw new IOException("A protected profile cannot skip its device key");
        }
        return !choiceRequired;
    }

    static void authorizeDisable(Context context) throws IOException {
        byte[] request = UnigramDeviceProfile.open("encryption-mode", UnigramDeviceProfile.read(pending(context)));
        try {
            if (!Arrays.equals(request, bytes("disable"))) throw new IOException("Invalid encryption transition");
            enabled = false;
        } finally { Arrays.fill(request, (byte) 0); }
    }

    static void complete(Context context) throws IOException {
        UnigramDeviceProfile.write(choice(context), bytes(enabled ? "enabled" : "disabled"));
        pending(context).delete();
        if (UnigramDeviceProfile.exists(pending(context))) throw new IOException("Encryption transition was not removed");
        disabling = false;
        enabling = false;
    }

    static void commitDisabled(Context context) throws IOException {
        UnigramDeviceProfile.write(choice(context), bytes("disabled"));
    }

    public static boolean isEnabled() { return enabled; }
    public static boolean needsChoice() { return choiceRequired; }
    static boolean isDisabling() { return disabling; }
    static boolean isEnabling() { return enabling; }

    public static void choose(Context context, boolean useEncryption) throws IOException {
        if (!choiceRequired) throw new IOException("Encryption choice is already saved");
        UnigramDeviceProfile.write(choice(context), bytes(useEncryption ? "enabled" : "disabled"));
        choiceRequired = false;
    }

    public static void requestChange(Context context, boolean useEncryption) throws Exception {
        UnigramDeviceProfile.requireReady();
        if (useEncryption == enabled) return;
        UnigramEncryptedPreferences.flushAll();
        UnigramEncryptedPreferences.rememberLegacyNames(context);
        UnigramDeviceProfile.write(pending(context), useEncryption ? bytes("enable")
                : UnigramDeviceProfile.seal("encryption-mode", bytes("disable")));
    }

    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    public static String label(String ru, String en) {
        Locale locale = UnigramDeviceProfile.isReady()
                ? org.telegram.messenger.LocaleController.getInstance().getCurrentLocale() : Locale.getDefault();
        return locale.getLanguage().equals("ru") ? ru : en;
    }
}
