#!/usr/bin/env python3
"""Source gates for profile storage boundaries. Does not compile or load JNI."""

import json
import re
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
JAVA = "TMessagesProj/src/main/java/"
NATIVE = "TMessagesProj/jni/"
SECURITY = JAVA + "org/unigram/android/security/"
ANDROID = "{http://schemas.android.com/apk/res/android}"


def read(path):
    return (ROOT / path).read_text(encoding="utf-8")


def require(condition, message):
    if not condition:
        raise SystemExit(message)


profile = read(SECURITY + "UnigramDeviceProfile.java")
prefs = read(SECURITY + "UnigramEncryptedPreferences.java")
loader = read(JAVA + "org/telegram/messenger/ApplicationLoader.java")
wrapper = read(NATIVE + "SqliteWrapper.cpp")
api = read(NATIVE + "unigram/profile/sqlcipher_api.cpp")
header = read(NATIVE + "unigram/profile/sqlcipher_api.h")
cmake = read(NATIVE + "CMakeLists.txt")
config = read(NATIVE + "tgnet/Config.cpp")
native_connection = read(NATIVE + "tgnet/ConnectionsManager.cpp")
profile_jni = read(NATIVE + "unigram/profile/profile_jni.cpp")

# NativeLoader writes to FileLog in debug builds. Its initialization reads
# AndroidUtilities, whose static initializer logs too; initialize the utility first.
boot = loader.split("public void onCreate()", 1)[1].split("private boolean profileStartupCompleted", 1)[0]
preparation = profile.split("public static synchronized void prepareAsync", 1)[1].split("private static void migratePreferences", 1)[0]
for startup in (boot, preparation):
    require(startup.index("AndroidUtilities.getHelloWorld()") < startup.index("NativeLoader.initNativeLibs"),
            "Migration startup must initialize AndroidUtilities before NativeLoader logging")

# Every SQLite function used by the legacy JNI must resolve to the same SQLCipher
# library, including error paths. A missing pointer otherwise fails only at runtime.
calls = set(re.findall(r"\b(sqlite3_\w+)\s*\(", wrapper)) - {"sqlite3_exception"}
mapped = set(re.findall(r"^#define (sqlite3_\w+) ", header, re.M))
loaded = set(re.findall(r'dlsym\(library, "(sqlite3_\w+)"\)', api))
require(calls <= mapped and calls <= loaded, "JNI has an unresolved SQLite call")
checked = set(re.findall(r"&& result\.api_(sqlite3_\w+)", api))
require(calls <= checked, "SQLCipher availability check misses a JNI function")
require('dlopen("libsqlcipher.so", RTLD_NOW | RTLD_LOCAL)' in api,
        "SQLCipher must load its own library explicitly")
require(not re.search(r"add_library\(sqlite\b|sqlite/sqlite3\.c", cmake),
        "Plain SQLite must not be compiled as a fallback")
require(not re.search(r"^\s+sqlite\s*$", cmake, re.M), "Plain SQLite is still linked")
dependency = json.loads(read(".fork/sqlcipher.json"))
require("implementation '" + dependency["dependency"] + "'" in read("TMessagesProj/build.gradle"),
        "SQLCipher dependency and provenance differ")
require(set(dependency["native_sha256"]) == {
    "jni/" + abi + "/libsqlcipher.so"
    for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
}, "SQLCipher provenance must cover every APK ABI")

require("KeyGenerator.getInstance(" in profile and '"AndroidKeyStore"' in profile
        and ".setRandomizedEncryptionRequired(true)" in profile
        and "new SecureRandom().nextBytes(databaseKey)" in profile,
        "Keys must be randomly generated through Keystore and SecureRandom")
require("if (hasFile && !(existing instanceof SecretKey)) throw" in profile,
        "A missing existing Keystore key must not be replaced")
require(profile.index("rejectUnsupportedProfile(context)") < profile.index("UnigramEncryptionMode.load(context")
        and profile.index("if (!hasFile && protectedProfile) throw") < profile.index("master = existing"),
        "Unsupported profiles and removed markers must fail before any mode or key is created")
require('"unigram.profile.aes_gcm.v1"' in profile
        and "{'U', 'G', 'P', 'F', 0, 0, 0, 1}" in profile
        and '"nx-' not in profile and '"nx.' not in profile,
        "The new local profile must use only Unigram key and format names")
require("hasProtectedFiles(context.getFilesDir())" in profile,
        "Deleting the key file must not permit a fresh key for encrypted data")
require("getEncoded()" not in profile, "The Keystore master key must not be exported")
require("Os.fchmod(output.getFD(), 0600)" in profile,
        "AtomicFile permissions must apply to its open descriptor, including .new")
require("cipher.updateAAD(aad(version, purpose))" in profile
        and "cipher.updateAAD(aad(2, purpose))" in profile
        and "RANDOM.nextBytes(iv)" in profile and "cipher.getIV()" in profile,
        "Records must authenticate their format/purpose and use fresh random IVs")
require('deriveRecordKey(databaseKey)' in profile
        and 'Mac.getInstance("HmacSHA256")' in profile
        and '"unigram-profile-record-key-v2"' in profile
        and 'decryptLegacy("database-key", read(keyFile))' in profile,
        "The fast data key must derive from the existing Keystore-wrapped random root, never APK constants")
seal = profile.split("public static byte[] seal(", 1)[1].split("public static byte[] open(", 1)[0]
encrypt = profile.split("private static byte[] encrypt(", 1)[1].split("private static byte[] encryptLegacy(", 1)[0]
require("synchronized (LOCK)" not in seal and "synchronized (LOCK)" not in encrypt
        and "Cipher.ENCRYPT_MODE, recordKey" in encrypt and "master" not in encrypt,
        "Frequent writes must not use hardware Keystore or its global monitor")
initialization = profile.split("public static boolean initialize(", 1)[1]
require(initialization.index("if (initialized) return !locked;") < initialization.index("synchronized (LOCK)"),
        "Cached availability checks must not wait behind legacy hardware decryption")
require("if (!canMigrate() && !(datacenterMigration" in profile
        and "isDatacenterConfig(file.getBaseFile().getName())" in profile
        and "return legacyMigration && !locked" in profile
        and "CanMigrate(env) && Migrate" in api,
        "An old completion marker may permit only omitted datacenter configs, not plaintext sessions/databases")
require("Arrays.equals(state, READY_V4)) { ready = true; privateFileMigration = false; }" in profile
        and "Arrays.equals(state, READY_V3)) ready = false" in profile
        and "Arrays.equals(state, READY_V2)) ready = false" in profile
        and "Arrays.equals(state, MAGIC)) datacenterMigration = true" in profile
        and 'seal("profile-ready", READY_V4)' in profile
        and "if (isLegacyRecord(blob)) write(file, seal(purpose, data))" in profile,
        "Upgrade must protect legacy configs and private files before V4 account startup")

# Config is a shared native store, not just tgnet.dat. Check both producers and
# their int32 filename range against the allowlist that caused the startup crash.
engine = read(NATIVE + "tgnet/ConnectionsManagerEngine.cpp")
require('new Config(instanceNum, "tgnet.dat")' in native_connection
        and 'new Config(instanceNum, "tgnet_engine.dat")' in engine
        and 'name.equals("tgnet_engine.dat")' in profile and 'name.equals("tgnet.dat")' in profile,
        "Revisit the protected config allowlist when native config producers change")
pattern = re.search(r'DATACENTER_CONFIG = Pattern.compile\(("[^"\n]+")\)', profile)
require(pattern is not None, "Datacenter config allowlist is missing")
allowed = re.compile(json.loads(pattern[1]))
for name in ("dc1conf.dat", "dc2conf.dat", "dc203conf.dat", "dc0conf.dat",
             "dc2147483647conf.dat", "dc-2147483648conf.dat"):
    require(allowed.fullmatch(name), "Native datacenter filename rejected: " + name)
for name in ("../dc2conf.dat", "dc2conf.dat.bak", "dc2confXdat", "cache4.db",
             "dc2conf.dat/child", "dc21474836470conf.dat", "dc2conf.dat\x00"):
    require(not allowed.fullmatch(name), "Unexpected datacenter filename accepted: " + repr(name))
require("configName(file.getName())" in profile
        and 'name.endsWith(".bak")' in profile
        and "file.getPath().startsWith(prefix)" in profile,
        "Config migration must cover backups while preserving canonical path containment")
require(api.index('"PRAGMA integrity_check"') < api.index("::rename(temporary"),
        "Migration must verify the encrypted export before replacing the old database")
require("encrypted == (encrypt ? 1 : 0)" in api
        and "if (ok && encrypt) ok = api.key(handle" in api
        and '"SELECT count(*) FROM sqlite_master"' in api,
        "Database startup must verify the selected encryption mode and key validity")
require("fopen" not in config and "unlink" not in config and "unigram::profile::ReadConfig" in config,
        "Native session I/O must go through the protected store")
require(native_connection.index("if (!loadConfig()) return;")
        < native_connection.index("pthread_create", native_connection.index("void ConnectionsManager::init(")),
        "Network threads must not start if session decryption fails")
require("if (!unigram::profile::IsReady()) return false;" in native_connection
        and "if (!unigram::profile::IsReady()) return;\n    pthread_create" in native_connection,
        "A datacenter or config write failure must also stop native account startup")
require("LockProfile(env);" in profile_jni.split("if (env->ExceptionCheck()) {\n        // Config", 1)[1]
        .split("if (!array)", 1)[0],
        "Native config reads must clear a pending exception before the next JNI call")
require('"isReady", "()Z"' in profile_jni,
        "Native startup readiness must use the Java profile state")
require("UnigramEncryptedPreferences.get(" in loader and "UnigramDeviceProfile.isReady()" in loader,
        "Application startup must use encrypted preferences and the migration gate")
for path in ("org/telegram/messenger/MessagesStorage.java", "org/telegram/messenger/FilePathDatabase.java"):
    source = read(JAVA + path)
    require("if (e instanceof org.unigram.android.security.UnigramDeviceProfile.LockedException)" in source,
            path + " must bypass destructive database recovery on key failures")
require("persistedGeneration >= version" in prefs and "save(snapshot)" in prefs,
        "Preference commits must wait for their own generation or a newer durable one")
require(prefs.index("catch (UnigramDeviceProfile.LockedException e)", prefs.index("private Future<Boolean> submit("))
        < prefs.index("values.clear()", prefs.index("private Future<Boolean> submit("))
        and "return completed(false);" in prefs,
        "Late preference writes on a blocked profile must fail without mutating values or crashing callers")
require("static synchronized SharedPreferences get" not in prefs
        and "INSTANCES.get(name)" in prefs and "synchronized (loading)" in prefs,
        "A file load must not serialize reads of all cached preference files")
require("if (!changed.isEmpty()) ++generation" in prefs
        and "WRITER.schedule(pendingWrite, APPLY_DELAY_MS" in prefs
        and "scheduledWrite.cancel(false)" in prefs
        and "submit(true).get()" in prefs
        and "activeGeneration >= version" in prefs,
        "Apply bursts must share a bounded delayed snapshot; no-op commits must still await pending durability")
require("rewriteLegacy = UnigramDeviceProfile.isLegacyRecord(blob)" in prefs
        and "if (rewriteLegacy)" in prefs and "enqueueWrite(false)" in prefs,
        "Old preference records must be rewritten once, keeping their authenticated values")
require("legacy.get().edit().clear().commit()" in prefs and "backup.delete()" in prefs,
        "Plain preference files and cached values must be removed after encrypted persistence")
for path in ("org/telegram/ui/LaunchActivity.java", "org/telegram/ui/ExternalActionActivity.java",
             "org/telegram/ui/PopupNotificationActivity.java"):
    require("if (!org.unigram.android.security.UnigramDeviceProfile.startApplication())" in read(JAVA + path),
            path + " must handle a profile failure discovered during account initialization")

manifest = ET.fromstring(read("TMessagesProj/src/main/AndroidManifest.xml"))
application = manifest.find("application")
require(application.get(ANDROID + "allowBackup") == "false"
        and application.get(ANDROID + "backupAgent") is None,
        "System backup must not export device-bound session data")
for xml, groups in (("unigram_backup_rules.xml", (None,)),
                    ("unigram_data_extraction_rules.xml", ("cloud-backup", "device-transfer"))):
    rules = ET.fromstring(read("TMessagesProj/src/main/res/xml/" + xml))
    for group in groups:
        node = rules if group is None else rules.find(group)
        excluded = {(entry.get("domain"), entry.get("path")) for entry in node.findall("exclude")}
        require({(domain, ".") for domain in ("root", "file", "database", "sharedpref", "external")}
                <= excluded, xml + " permits profile data transfer")
for path in ROOT.glob("TMessagesProj*/build.gradle"):
    require(all(int(value) >= 23 for value in re.findall(r"minSdkVersion\s+(\d+)", path.read_text())),
            str(path) + " permits unsupported pre-Keystore Android versions")

mode = read(SECURITY + "UnigramEncryptionMode.java")
gate = read(SECURITY + "UnigramProfileActivity.java")
require("if (running) handler.postDelayed(this, 500);" in gate
        and "handler.removeCallbacks(refresh);" in gate.split("void onPause()", 1)[1].split("}", 1)[0]
        and "handler.post(refresh);" in gate.split("void onResume()", 1)[1].split("}", 1)[0],
        "The profile gate must poll only during visible preparation and stop callbacks while paused")
require('UnigramEncryptionMode.load(context, protectedProfile)' in profile
        and profile.index('UnigramEncryptionMode.load(context, protectedProfile)') < profile.index('KeyStore.getInstance("AndroidKeyStore")')
        and "UnigramEncryptionMode.needsChoice()" in gate,
        "First-run encryption choice must precede device-key creation and account startup")
require('UnigramDeviceProfile.seal("encryption-mode", bytes("disable"))' in mode
        and 'UnigramDeviceProfile.open("encryption-mode"' in mode
        and "protectedProfile && !disabling" in mode,
        "A protected profile may only disable encryption through an authenticated request")
require("keySize == 32 && CanMigrate(env) && Migrate(path, key, false)" in api
        and 'encrypt ? key.c_str() : ""' in api,
        "Plaintext database conversion must require the original key and explicit migration state")
require(profile.index("migrateFiles(context.getFilesDir())")
        < profile.index('new AtomicFile(new File(context.getFilesDir(), "unigram-device-profile.key")).delete()')
        and "UnigramEncryptedPreferences.migrateContainers(context)" in profile
        and "UnigramEncryptedMedia.migrateKeys(context.getCacheDir())" in profile,
        "Private files, preference containers, databases and cache keys must migrate before removing the root key")
print("device-profile Android source gates passed (no build/runtime verification)")
