package org.unigram.android.security;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.IOException;

/** Resolves Android directory aliases without accepting links in private storage. */
public final class UnigramPrivateStorage {
    private UnigramPrivateStorage() { }

    public static File noBackupDirectory(File filesDirectory, File suppliedDirectory) {
        try {
            if (filesDirectory == null || filesDirectory.getParentFile() == null || suppliedDirectory == null) {
                throw new IOException("Missing private storage directory");
            }
            try {
                if (Os.readlink(suppliedDirectory.getPath()) != null) {
                    throw new IOException("Private storage contains a symbolic link");
                }
            } catch (ErrnoException error) {
                if (error.errno != OsConstants.ENOENT && error.errno != OsConstants.EINVAL) {
                    throw new IOException(error);
                }
            }
            // /data/user/0 and /data/data can refer to the same app directory.
            // Trust the canonical app root, then validate its no-backup child.
            File app = filesDirectory.getParentFile().getCanonicalFile();
            File directory = new File(app, suppliedDirectory.getName());
            if (!suppliedDirectory.getCanonicalFile().equals(directory)
                    || directory.exists() && !directory.isDirectory()) {
                throw new IOException("Private storage is outside the application directory");
            }
            return directory;
        } catch (IOException error) {
            // Context's directory API cannot propagate a checked IOException.
            throw new IllegalStateException("Private storage directory is unavailable", error);
        }
    }
}
