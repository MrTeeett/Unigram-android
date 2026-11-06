package org.unigram.android.settings;

import java.util.Locale;

public final class UnigramGeneralFilePolicyTest {
    private static void check(boolean expected, String file, String mime, boolean exe, boolean archive) {
        if (UnigramGeneralFilePolicy.blocked(file, mime, exe, archive) != expected) {
            throw new AssertionError("Unexpected automatic download decision for " + file);
        }
    }

    public static void main(String[] args) {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        for (String suffix : new String[]{"exe", "msi", "com", "scr"}) {
            check(true, "FILE." + suffix.toUpperCase(Locale.ROOT), null, true, false);
            check(false, "file." + suffix, null, false, true);
        }
        for (String suffix : new String[]{"zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "zst"}) {
            check(true, "FILE." + suffix.toUpperCase(Locale.ROOT), null, false, true);
            check(false, "file." + suffix, null, true, false);
        }
        check(true, "photo.jpg", "application/vnd.microsoft.portable-executable", true, false);
        check(true, "download", "APPLICATION/ZIP", false, true);
        check(false, "photo.jpg", "image/jpeg", true, true);
        check(false, "file.exe.txt", "text/plain", true, true);
        check(false, "exe", "text/plain", true, true);
        check(false, "file.exe", "application/zip", false, false);
        check(false, null, null, true, true);
        System.out.println("Unigram general automatic-download policy: passed");
    }
}
