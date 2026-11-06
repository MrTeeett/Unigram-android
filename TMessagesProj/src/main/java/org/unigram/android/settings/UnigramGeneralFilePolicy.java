package org.unigram.android.settings;

import java.util.Locale;

/** Applies only to automatic document downloads, never to an explicit save. */
public final class UnigramGeneralFilePolicy {
    private static final String[] EXECUTABLE_SUFFIXES = {".exe", ".msi", ".com", ".scr"};
    private static final String[] EXECUTABLE_TYPES = {
            "application/x-msdownload", "application/vnd.microsoft.portable-executable"};
    private static final String[] ARCHIVE_SUFFIXES = {
            ".zip", ".rar", ".7z", ".tar", ".gz", ".bz2", ".xz", ".tgz", ".zst"};
    private static final String[] ARCHIVE_TYPES = {
            "application/zip", "application/x-rar-compressed", "application/vnd.rar",
            "application/x-7z-compressed", "application/x-tar", "application/gzip",
            "application/x-bzip2", "application/x-xz", "application/zstd"};

    private UnigramGeneralFilePolicy() {}

    public static boolean blocked(String filename, String mime, boolean blockExecutables, boolean blockArchives) {
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        String type = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        return blockExecutables && matches(name, type, EXECUTABLE_SUFFIXES, EXECUTABLE_TYPES)
                || blockArchives && matches(name, type, ARCHIVE_SUFFIXES, ARCHIVE_TYPES);
    }

    private static boolean matches(String name, String mime, String[] suffixes, String[] types) {
        for (String suffix : suffixes) if (name.endsWith(suffix)) return true;
        for (String type : types) if (mime.equals(type)) return true;
        return false;
    }
}
