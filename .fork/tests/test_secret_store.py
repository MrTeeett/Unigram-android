#!/usr/bin/env python3

from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
STORE = JAVA / "org/unigram/android/security/UnigramSecretStore.java"
CONFIG = JAVA / "org/unigram/android/translation/donor/config/ConfigItem.java"
FEATURE = ROOT / ".fork/features/secret-storage.yml"


def read(path):
    return path.read_text(encoding="utf-8")


def yaml_list(source, key):
    match = re.search(
        rf"(?m)^{re.escape(key)}:\n((?:  - [^\n]+\n)+)",
        source,
    )
    if not match:
        return []
    return [
        line.removeprefix("  - ")
        for line in match.group(1).splitlines()
        if line.startswith("  - ")
    ]


class SecretStoreImplementationTests(unittest.TestCase):
    def test_new_installation_uses_only_unigram_key_and_record_names(self):
        source = read(STORE)
        for token in ('"unigram.secrets.aes_gcm.v1"', '"unigram-secrets-v1"',
                      '"unigram-secret-v1:"', '0x55475331'):
            self.assertIn(token, source)
        self.assertNotIn('"nx.', source)
        self.assertNotIn('"nx-', source)

    def test_android_keystore_aes_gcm_is_non_exportable_and_api23_gated(self):
        source = read(STORE)
        for marker in (
            'KEYSTORE = "AndroidKeyStore"',
            'CIPHER = "AES/GCM/NoPadding"',
            "Build.VERSION.SDK_INT < Build.VERSION_CODES.M",
            "KeyProperties.KEY_ALGORITHM_AES",
            "KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT",
            ".setKeySize(256)",
            ".setBlockModes(KeyProperties.BLOCK_MODE_GCM)",
            ".setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)",
            ".setRandomizedEncryptionRequired(true)",
            ".setUserAuthenticationRequired(false)",
            "new GCMParameterSpec(GCM_TAG_BITS, iv)",
        ):
            self.assertIn(marker, source)
        self.assertNotIn("SecretKeySpec", source)
        self.assertNotIn("getEncoded()", source)

    def test_ciphertext_is_atomic_authenticated_bounded_and_no_backup(self):
        source = read(STORE)
        for marker in (
            "context.getNoBackupFilesDir()",
            "new AtomicFile(",
            "file.startWrite()",
            "file.finishWrite(stream)",
            "file.failWrite(stream)",
            "cipher.updateAAD(aad(secretId))",
            "MAX_SECRET_BYTES = 16 * 1024",
            "MAX_CIPHERTEXT_BYTES",
            "input.read() != -1",
            "file.delete()",
        ):
            self.assertIn(marker, source)
        for forbidden in (
            "getFilesDir()",
            "getExternalFilesDir",
            "SharedPreferences",
            "Base64",
            "android.util.Log",
            "FileLog",
            "printStackTrace",
        ):
            self.assertNotIn(forbidden, source)

    def test_plaintext_and_ciphertext_arrays_are_wiped_on_all_put_paths(self):
        source = read(STORE)
        put_method = source.split("public static void put", 1)[1].split(
            "public static String get", 1
        )[0]
        finally_block = put_method.split("finally", 1)[1]
        self.assertIn("Arrays.fill(plaintext, (byte) 0)", finally_block)
        self.assertIn("Arrays.fill(ciphertext, (byte) 0)", finally_block)
        self.assertLess(
            put_method.index("byte[] ciphertext = null"),
            put_method.index("try {")
        )
        self.assertNotIn("FileInputStream", source)

    def test_transient_read_or_keystore_failure_does_not_destroy_ciphertext(self):
        source = read(STORE)
        get_method = source.split("public static String get", 1)[1].split(
            "public static void delete", 1
        )[0]
        for marker in (
            "EOFException | MalformedBlobException",
            "MissingKeyException | BadPaddingException",
            "discardInvalidRecord(file)",
            "isPermanentKeyFailure(e)",
            "KeyPermanentlyInvalidatedException",
        ):
            self.assertIn(marker, get_method if marker != "KeyPermanentlyInvalidatedException" else source)
        generic = get_method.split(
            "catch (GeneralSecurityException | IOException | RuntimeException e)", 1
        )[1].split("finally", 1)[0]
        self.assertIn("if (isPermanentKeyFailure(e))", generic)
        self.assertNotRegex(generic, r"(?m)^\s*file\.delete\(\);")
        self.assertEqual(1, source.count("file.delete();"))

    def test_interrupted_atomic_write_backup_remains_discoverable(self):
        source = read(STORE)
        contains_method = source.split("public static boolean contains", 1)[1].split(
            "public static void put", 1
        )[0]
        get_method = source.split("public static String get", 1)[1].split(
            "public static void delete", 1
        )[0]
        self.assertIn("atomicFile(context, secretId).openRead()", contains_method)
        self.assertIn("file.openRead()", get_method)
        self.assertIn("catch (FileNotFoundException e)", get_method)
        self.assertNotIn("getBaseFile().isFile()", contains_method)
        self.assertNotIn("getBaseFile().isFile()", get_method)

    def test_donor_keys_use_os_store_and_never_plain_preferences(self):
        source = read(CONFIG)
        self.assertIn('endsWith("key")', source)
        getter = source.split("public String String()", 1)[1].split("public boolean toggleConfigBool", 1)[0]
        self.assertIn('if (!secret) return preferences().getString', getter)
        self.assertIn("UnigramSecretStore.get", getter)
        setter = source.split("public void setConfigString", 1)[1].split("private static synchronized void save", 1)[0]
        secret_branch, plain_branch = setter.split("} else {", 1)
        self.assertIn("UnigramSecretStore.put", secret_branch)
        self.assertIn(".remove(key)", secret_branch)
        self.assertNotIn("putString", secret_branch)
        self.assertIn("putString(key, value)", plain_branch)
        self.assertIn('"migrated_" + key', getter + setter)
        self.assertIn('"translation_deepl"', getter)
        self.assertIn('"translation_google_cloud"', getter)

    def test_manifest_owns_only_secret_store_slice_and_declares_no_endpoint(self):
        feature = read(FEATURE)
        self.assertEqual(
            {
                ".fork/features/secret-storage.yml",
                ".fork/tests/test_secret_store.py",
                STORE.relative_to(ROOT).as_posix(),
            },
            set(yaml_list(feature, "owned_paths")),
        )
        self.assertIn("F-SEC-001", feature)
        self.assertIn("external_endpoints: []", feature)
        self.assertIn("feature: unigram-foundation", feature)
        self.assertIn("id: secret-store-api23-runtime", feature)
        self.assertIn("id: secret-store-fail-closed-runtime", feature)
        self.assertIn("id: secret-store-transient-durability", feature)


if __name__ == "__main__":
    unittest.main()
