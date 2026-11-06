package org.unigram.android.security;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Runs the production directory resolver against real filesystem aliases. */
public final class PrivateStoragePathTest {
    private static final byte[] SENTINEL = {1, 2, 3, 4};

    private static final class Fixture {
        final Path app;
        final Path alias;
        final Path noBackup;
        final Path outside;

        Fixture(Path root) throws IOException {
            app = Files.createDirectories(root.resolve("data/data/fixture"));
            Files.createDirectories(app.resolve("files"));
            noBackup = Files.createDirectories(app.resolve("no_backup"));
            outside = Files.createDirectories(root.resolve("outside"));
            Path user = Files.createDirectories(root.resolve("data/user"));
            Files.createSymbolicLink(user.resolve("0"), Path.of("../data"));
            alias = user.resolve("0/fixture");
        }

        File resolve(Path backup) {
            return UnigramPrivateStorage.noBackupDirectory(alias.resolve("files").toFile(), backup.toFile());
        }

        File resolve() { return resolve(alias.resolve("no_backup")); }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void rejected(Fixture fixture, Path supplied) {
        try { fixture.resolve(supplied); }
        catch (IllegalStateException expected) {
            check(expected.getCause() instanceof IOException, "Directory errors must retain their cause");
            return;
        }
        throw new AssertionError("Unsafe private directory was accepted");
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Fixture fresh = new Fixture(root.resolve("fresh"));
        File resolved = fresh.resolve();
        check(resolved.equals(fresh.noBackup.toFile()), "Android user-zero alias must resolve inside the app");
        File record = new File(resolved, "state.bin");
        check(record.getCanonicalFile().equals(record.getAbsoluteFile()),
                "A child of the returned directory must pass canonical startup checks");
        check(!record.exists(), "Resolving the directory must not create private records or keys");
        check(resolved.equals(fresh.resolve(resolved.toPath())), "Directory normalization must be idempotent");
        check(resolved.equals(UnigramPrivateStorage.noBackupDirectory(
                fresh.app.resolve("files").toFile(), fresh.noBackup.toFile())),
                "The canonical app directory must remain supported");

        Fixture external = new Fixture(root.resolve("external-link"));
        Files.delete(external.noBackup);
        Files.createSymbolicLink(external.noBackup, external.outside);
        rejected(external, external.alias.resolve("no_backup"));
        check(Files.isSymbolicLink(external.noBackup), "Rejected links must be preserved");

        Fixture internal = new Fixture(root.resolve("internal-link"));
        Path target = Files.createDirectory(internal.app.resolve("other"));
        Files.delete(internal.noBackup);
        Files.createSymbolicLink(internal.noBackup, target);
        rejected(internal, internal.alias.resolve("no_backup"));

        Fixture dangling = new Fixture(root.resolve("dangling-link"));
        Files.delete(dangling.noBackup);
        Files.createSymbolicLink(dangling.noBackup, dangling.outside.resolve("missing"));
        rejected(dangling, dangling.alias.resolve("no_backup"));

        Fixture escaped = new Fixture(root.resolve("escaped-root"));
        rejected(escaped, Files.createDirectory(escaped.outside.resolve("no_backup")));

        Fixture ordinaryFile = new Fixture(root.resolve("ordinary-file"));
        Files.delete(ordinaryFile.noBackup);
        Files.write(ordinaryFile.noBackup, SENTINEL);
        rejected(ordinaryFile, ordinaryFile.alias.resolve("no_backup"));
        check(Arrays.equals(SENTINEL, Files.readAllBytes(ordinaryFile.noBackup)), "Rejected files must be preserved");

        System.out.println("Production private storage: Android aliases accepted; unsafe directories rejected; files preserved");
    }
}
