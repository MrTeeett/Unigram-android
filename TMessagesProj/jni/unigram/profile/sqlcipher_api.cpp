#include "sqlcipher_api.h"
#include "profile_jni.h"

#include <dlfcn.h>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <mutex>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <openssl/crypto.h>

namespace unigram {
namespace profile {
namespace {

std::mutex openMutex;

void Error(JNIEnv *env) {
    if (env->ExceptionCheck()) return;
    const auto type = env->FindClass("org/telegram/SQLite/SQLiteException");
    if (type) env->ThrowNew(type, "Unigram protected database could not be opened; files preserved");
}

bool Exec(sqlite3 *db, const char *sql) {
    return SqlCipher().api_sqlite3_exec(db, sql, nullptr, nullptr, nullptr) == SQLITE_OK;
}

bool Scalar(sqlite3 *db, const char *sql, int &value) {
    auto &api = SqlCipher();
    sqlite3_stmt *stmt = nullptr;
    if (api.api_sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK) return false;
    const auto result = api.api_sqlite3_step(stmt) == SQLITE_ROW;
    if (result) value = api.api_sqlite3_column_int(stmt, 0);
    api.api_sqlite3_finalize(stmt);
    return result;
}

bool Plain(const std::string &path) {
    const auto fd = ::open(path.c_str(), O_RDONLY);
    if (fd < 0) return false;
    char header[16] = {};
    const auto count = ::read(fd, header, sizeof(header));
    ::close(fd);
    return count == sizeof(header) && std::string(header, 16) == std::string("SQLite format 3\0", 16);
}

bool RemoveSidecars(const std::string &path) {
    for (const auto suffix : { "-wal", "-shm", "-journal" }) {
        const auto name = path + suffix;
        if (::unlink(name.c_str()) != 0 && errno != ENOENT) return false;
    }
    return true;
}

bool Migrate(const std::string &path, const std::string &key, bool encrypt = true) {
    auto &api = SqlCipher();
    sqlite3 *db = nullptr;
    if (api.api_sqlite3_open(path.c_str(), &db) != SQLITE_OK) {
        if (db) api.api_sqlite3_close(db);
        return false;
    }
    const auto temporary = path + (encrypt ? ".unigram-encrypted" : ".unigram-plain");
    auto version = 0;
    auto ok = (encrypt || api.key(db, key.data(), key.size()) == SQLITE_OK)
            && Exec(db, "PRAGMA temp_store = MEMORY")
            && Exec(db, "PRAGMA wal_checkpoint(TRUNCATE)")
            && Scalar(db, "PRAGMA user_version", version);
    if (ok && ::unlink(temporary.c_str()) != 0 && errno != ENOENT) ok = false;
    if (ok) ok = RemoveSidecars(temporary);
    if (ok) {
        const auto sql = api.api_sqlite3_mprintf("ATTACH DATABASE %Q AS unigram_encrypted KEY %Q",
                temporary.c_str(), encrypt ? key.c_str() : "");
        ok = sql && Exec(db, sql);
        if (sql) {
            OPENSSL_cleanse(sql, strlen(sql));
            api.api_sqlite3_free(sql);
        }
    }
    if (ok) ok = Exec(db, "SELECT sqlcipher_export('unigram_encrypted')");
    if (ok) {
        const auto sql = api.api_sqlite3_mprintf("PRAGMA unigram_encrypted.user_version = %d", version);
        ok = sql && Exec(db, sql);
        api.api_sqlite3_free(sql);
    }
    if (ok) ok = Exec(db, "DETACH DATABASE unigram_encrypted");
    if (api.api_sqlite3_close(db) != SQLITE_OK) ok = false;
    if (!ok) return false; // The original plaintext database is still intact.

    // Verify both encryption and the complete exported database before replacing it.
    db = nullptr;
    ok = api.api_sqlite3_open(temporary.c_str(), &db) == SQLITE_OK;
    if (ok && encrypt) ok = api.key(db, key.data(), key.size()) == SQLITE_OK;
    auto encrypted = 0;
    if (ok) ok = Scalar(db, "PRAGMA cipher_status", encrypted) && encrypted == (encrypt ? 1 : 0);
    sqlite3_stmt *check = nullptr;
    if (ok) ok = api.api_sqlite3_prepare_v2(db, "PRAGMA integrity_check", -1, &check, nullptr) == SQLITE_OK;
    if (ok) {
        ok = api.api_sqlite3_step(check) == SQLITE_ROW;
        const auto text = ok ? api.api_sqlite3_column_text(check, 0) : nullptr;
        ok = text && std::string(reinterpret_cast<const char*>(text)) == "ok"
                && api.api_sqlite3_step(check) == SQLITE_DONE;
    }
    if (check) api.api_sqlite3_finalize(check);
    if (db && api.api_sqlite3_close(db) != SQLITE_OK) ok = false;
    if (!ok) return false;
    const auto fd = ::open(temporary.c_str(), O_RDONLY);
    if (fd < 0) return false;
    ok = ::fchmod(fd, 0600) == 0 && ::fsync(fd) == 0;
    ::close(fd);
    if (!ok || !RemoveSidecars(path)) return false;
    if (::rename(temporary.c_str(), path.c_str()) != 0) return false;
    const auto directory = path.substr(0, path.find_last_of('/'));
    const auto parent = ::open(directory.c_str(), O_RDONLY | O_DIRECTORY);
    if (parent < 0) return false;
    ok = ::fsync(parent) == 0;
    ::close(parent);
    return ok;
}

} // namespace

SqlCipherApi &SqlCipher() {
    static auto api = [] {
        SqlCipherApi result;
        const auto library = dlopen("libsqlcipher.so", RTLD_NOW | RTLD_LOCAL);
        if (!library) return result;
        result.api_sqlite3_bind_blob = reinterpret_cast<decltype(result.api_sqlite3_bind_blob)>(dlsym(library, "sqlite3_bind_blob"));
        result.api_sqlite3_bind_double = reinterpret_cast<decltype(result.api_sqlite3_bind_double)>(dlsym(library, "sqlite3_bind_double"));
        result.api_sqlite3_bind_int = reinterpret_cast<decltype(result.api_sqlite3_bind_int)>(dlsym(library, "sqlite3_bind_int"));
        result.api_sqlite3_bind_int64 = reinterpret_cast<decltype(result.api_sqlite3_bind_int64)>(dlsym(library, "sqlite3_bind_int64"));
        result.api_sqlite3_busy_handler = reinterpret_cast<decltype(result.api_sqlite3_busy_handler)>(dlsym(library, "sqlite3_busy_handler"));
        result.api_sqlite3_db_config = reinterpret_cast<decltype(result.api_sqlite3_db_config)>(dlsym(library, "sqlite3_db_config"));
        result.api_sqlite3_db_mutex = reinterpret_cast<decltype(result.api_sqlite3_db_mutex)>(dlsym(library, "sqlite3_db_mutex"));
        result.api_sqlite3_extended_errcode = reinterpret_cast<decltype(result.api_sqlite3_extended_errcode)>(dlsym(library, "sqlite3_extended_errcode"));
        result.api_sqlite3_interrupt = reinterpret_cast<decltype(result.api_sqlite3_interrupt)>(dlsym(library, "sqlite3_interrupt"));
        result.api_sqlite3_mutex_leave = reinterpret_cast<decltype(result.api_sqlite3_mutex_leave)>(dlsym(library, "sqlite3_mutex_leave"));
        result.api_sqlite3_mutex_try = reinterpret_cast<decltype(result.api_sqlite3_mutex_try)>(dlsym(library, "sqlite3_mutex_try"));
        result.api_sqlite3_sleep = reinterpret_cast<decltype(result.api_sqlite3_sleep)>(dlsym(library, "sqlite3_sleep"));
        result.api_sqlite3_txn_state = reinterpret_cast<decltype(result.api_sqlite3_txn_state)>(dlsym(library, "sqlite3_txn_state"));
        result.api_sqlite3_bind_null = reinterpret_cast<decltype(result.api_sqlite3_bind_null)>(dlsym(library, "sqlite3_bind_null"));
        result.api_sqlite3_bind_text = reinterpret_cast<decltype(result.api_sqlite3_bind_text)>(dlsym(library, "sqlite3_bind_text"));
        result.api_sqlite3_close = reinterpret_cast<decltype(result.api_sqlite3_close)>(dlsym(library, "sqlite3_close"));
        result.api_sqlite3_column_blob = reinterpret_cast<decltype(result.api_sqlite3_column_blob)>(dlsym(library, "sqlite3_column_blob"));
        result.api_sqlite3_column_bytes = reinterpret_cast<decltype(result.api_sqlite3_column_bytes)>(dlsym(library, "sqlite3_column_bytes"));
        result.api_sqlite3_column_count = reinterpret_cast<decltype(result.api_sqlite3_column_count)>(dlsym(library, "sqlite3_column_count"));
        result.api_sqlite3_column_double = reinterpret_cast<decltype(result.api_sqlite3_column_double)>(dlsym(library, "sqlite3_column_double"));
        result.api_sqlite3_column_int = reinterpret_cast<decltype(result.api_sqlite3_column_int)>(dlsym(library, "sqlite3_column_int"));
        result.api_sqlite3_column_int64 = reinterpret_cast<decltype(result.api_sqlite3_column_int64)>(dlsym(library, "sqlite3_column_int64"));
        result.api_sqlite3_column_text = reinterpret_cast<decltype(result.api_sqlite3_column_text)>(dlsym(library, "sqlite3_column_text"));
        result.api_sqlite3_column_type = reinterpret_cast<decltype(result.api_sqlite3_column_type)>(dlsym(library, "sqlite3_column_type"));
        result.api_sqlite3_db_handle = reinterpret_cast<decltype(result.api_sqlite3_db_handle)>(dlsym(library, "sqlite3_db_handle"));
        result.api_sqlite3_errmsg = reinterpret_cast<decltype(result.api_sqlite3_errmsg)>(dlsym(library, "sqlite3_errmsg"));
        result.api_sqlite3_db_handle = reinterpret_cast<decltype(result.api_sqlite3_db_handle)>(dlsym(library, "sqlite3_db_handle"));
        result.api_sqlite3_errmsg = reinterpret_cast<decltype(result.api_sqlite3_errmsg)>(dlsym(library, "sqlite3_errmsg"));
        result.api_sqlite3_exec = reinterpret_cast<decltype(result.api_sqlite3_exec)>(dlsym(library, "sqlite3_exec"));
        result.api_sqlite3_finalize = reinterpret_cast<decltype(result.api_sqlite3_finalize)>(dlsym(library, "sqlite3_finalize"));
        result.api_sqlite3_free = reinterpret_cast<decltype(result.api_sqlite3_free)>(dlsym(library, "sqlite3_free"));
        result.api_sqlite3_mprintf = reinterpret_cast<decltype(result.api_sqlite3_mprintf)>(dlsym(library, "sqlite3_mprintf"));
        result.api_sqlite3_open = reinterpret_cast<decltype(result.api_sqlite3_open)>(dlsym(library, "sqlite3_open"));
        result.api_sqlite3_prepare_v2 = reinterpret_cast<decltype(result.api_sqlite3_prepare_v2)>(dlsym(library, "sqlite3_prepare_v2"));
        result.api_sqlite3_reset = reinterpret_cast<decltype(result.api_sqlite3_reset)>(dlsym(library, "sqlite3_reset"));
        result.api_sqlite3_step = reinterpret_cast<decltype(result.api_sqlite3_step)>(dlsym(library, "sqlite3_step"));
        result.key = reinterpret_cast<decltype(result.key)>(dlsym(library, "sqlite3_key"));
        result.tempDirectory = static_cast<char**>(dlsym(library, "sqlite3_temp_directory"));
        result.valid = result.key && result.tempDirectory
                && result.api_sqlite3_bind_blob
                && result.api_sqlite3_bind_double
                && result.api_sqlite3_bind_int
                && result.api_sqlite3_bind_int64
                && result.api_sqlite3_busy_handler
                && result.api_sqlite3_db_config
                && result.api_sqlite3_db_mutex
                && result.api_sqlite3_extended_errcode
                && result.api_sqlite3_interrupt
                && result.api_sqlite3_mutex_leave
                && result.api_sqlite3_mutex_try
                && result.api_sqlite3_sleep
                && result.api_sqlite3_txn_state
                && result.api_sqlite3_bind_null
                && result.api_sqlite3_bind_text
                && result.api_sqlite3_close
                && result.api_sqlite3_column_blob
                && result.api_sqlite3_column_bytes
                && result.api_sqlite3_column_count
                && result.api_sqlite3_column_double
                && result.api_sqlite3_column_int
                && result.api_sqlite3_column_int64
                && result.api_sqlite3_column_text
                && result.api_sqlite3_column_type
                && result.api_sqlite3_db_handle
                && result.api_sqlite3_errmsg
                && result.api_sqlite3_db_handle
                && result.api_sqlite3_errmsg
                && result.api_sqlite3_exec
                && result.api_sqlite3_finalize
                && result.api_sqlite3_free
                && result.api_sqlite3_mprintf
                && result.api_sqlite3_open
                && result.api_sqlite3_prepare_v2
                && result.api_sqlite3_reset
                && result.api_sqlite3_step
                ;
        // Keep the library loaded for the entire process: statements use its ABI.
        return result;
    }();
    return api;
}

bool EnsureSqlCipher(JNIEnv *env) {
    if (SqlCipher().valid) return true;
    Error(env);
    return false;
}

long OpenDatabase(JNIEnv *env, jstring fileName, jstring tempDir) {
    std::lock_guard<std::mutex> lock(openMutex);
    if (!EnsureSqlCipher(env)) return 0;
    const auto array = DatabaseKey(env);
    if (env->ExceptionCheck() || !array) return 0;
    const auto encrypt = EncryptionEnabled(env);
    const auto keySize = env->GetArrayLength(array);
    if (env->ExceptionCheck() || (keySize != 32 && (encrypt || keySize != 0))) {
        env->DeleteLocalRef(array);
        Error(env);
        return 0;
    }
    unsigned char bytes[32] = {};
    if (keySize) env->GetByteArrayRegion(array, 0, sizeof(bytes), reinterpret_cast<jbyte*>(bytes));
    unsigned char zeros[32] = {};
    if (keySize) env->SetByteArrayRegion(array, 0, sizeof(zeros), reinterpret_cast<jbyte*>(zeros));
    env->DeleteLocalRef(array);
    const auto pathChars = env->GetStringUTFChars(fileName, nullptr);
    if (!pathChars) { OPENSSL_cleanse(bytes, sizeof(bytes)); return 0; }
    const auto path = std::string(pathChars);
    env->ReleaseStringUTFChars(fileName, pathChars);
    // SQLCipher's documented raw 256-bit key syntax avoids deriving a key from
    // a password: these bytes already come from SecureRandom, wrapped by Keystore.
    static constexpr char hex[] = "0123456789abcdef";
    auto key = std::string("x'");
    for (auto b : bytes) { key += hex[b >> 4]; key += hex[b & 15]; }
    key += "'";
    OPENSSL_cleanse(bytes, sizeof(bytes));
    auto &api = SqlCipher();
    sqlite3 *handle = nullptr;
    struct stat info = {};
    const auto exists = ::stat(path.c_str(), &info) == 0 && info.st_size > 0;
    const auto plain = Plain(path);
    auto ok = encrypt ? (!plain || (CanMigrate(env) && Migrate(path, key)))
            : (!exists || plain || (keySize == 32 && CanMigrate(env) && Migrate(path, key, false)));
    if (ok) ok = api.api_sqlite3_open(path.c_str(), &handle) == SQLITE_OK;
    if (ok && encrypt) ok = api.key(handle, key.data(), key.size()) == SQLITE_OK;
    OPENSSL_cleanse(&key[0], key.size());
    auto encrypted = 0;
    if (ok) ok = Scalar(handle, "PRAGMA cipher_status", encrypted) && encrypted == (encrypt ? 1 : 0);
    if (ok) ok = Exec(handle, "PRAGMA temp_store = MEMORY")
            && Exec(handle, "SELECT count(*) FROM sqlite_master");
    if (!ok) {
        if (handle) api.api_sqlite3_close(handle);
        LockProfile(env);
        Error(env);
        return 0;
    }
    api.api_sqlite3_db_config(handle, SQLITE_DBCONFIG_FP_DIGITS, 15, nullptr);
    return reinterpret_cast<long>(handle);
}

} // namespace profile
} // namespace unigram
