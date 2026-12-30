#pragma once

#include "../../prebuild/include/sqlite/sqlite3.h"
#include <jni.h>

namespace unigram {
namespace profile {

struct SqlCipherApi {
    decltype(&::sqlite3_bind_blob) api_sqlite3_bind_blob = nullptr;
    decltype(&::sqlite3_bind_double) api_sqlite3_bind_double = nullptr;
    decltype(&::sqlite3_bind_int) api_sqlite3_bind_int = nullptr;
    decltype(&::sqlite3_bind_int64) api_sqlite3_bind_int64 = nullptr;
    decltype(&::sqlite3_busy_handler) api_sqlite3_busy_handler = nullptr;
    decltype(&::sqlite3_db_config) api_sqlite3_db_config = nullptr;
    decltype(&::sqlite3_db_mutex) api_sqlite3_db_mutex = nullptr;
    decltype(&::sqlite3_extended_errcode) api_sqlite3_extended_errcode = nullptr;
    decltype(&::sqlite3_interrupt) api_sqlite3_interrupt = nullptr;
    decltype(&::sqlite3_mutex_leave) api_sqlite3_mutex_leave = nullptr;
    decltype(&::sqlite3_mutex_try) api_sqlite3_mutex_try = nullptr;
    decltype(&::sqlite3_sleep) api_sqlite3_sleep = nullptr;
    decltype(&::sqlite3_txn_state) api_sqlite3_txn_state = nullptr;
    decltype(&::sqlite3_bind_null) api_sqlite3_bind_null = nullptr;
    decltype(&::sqlite3_bind_text) api_sqlite3_bind_text = nullptr;
    decltype(&::sqlite3_close) api_sqlite3_close = nullptr;
    decltype(&::sqlite3_column_blob) api_sqlite3_column_blob = nullptr;
    decltype(&::sqlite3_column_bytes) api_sqlite3_column_bytes = nullptr;
    decltype(&::sqlite3_column_count) api_sqlite3_column_count = nullptr;
    decltype(&::sqlite3_column_double) api_sqlite3_column_double = nullptr;
    decltype(&::sqlite3_column_int) api_sqlite3_column_int = nullptr;
    decltype(&::sqlite3_column_int64) api_sqlite3_column_int64 = nullptr;
    decltype(&::sqlite3_column_text) api_sqlite3_column_text = nullptr;
    decltype(&::sqlite3_column_type) api_sqlite3_column_type = nullptr;
    decltype(&::sqlite3_db_handle) api_sqlite3_db_handle = nullptr;
    decltype(&::sqlite3_errmsg) api_sqlite3_errmsg = nullptr;
    decltype(&::sqlite3_exec) api_sqlite3_exec = nullptr;
    decltype(&::sqlite3_finalize) api_sqlite3_finalize = nullptr;
    decltype(&::sqlite3_free) api_sqlite3_free = nullptr;
    decltype(&::sqlite3_mprintf) api_sqlite3_mprintf = nullptr;
    decltype(&::sqlite3_open) api_sqlite3_open = nullptr;
    decltype(&::sqlite3_prepare_v2) api_sqlite3_prepare_v2 = nullptr;
    decltype(&::sqlite3_reset) api_sqlite3_reset = nullptr;
    decltype(&::sqlite3_step) api_sqlite3_step = nullptr;
    int (*key)(sqlite3*, const void*, int) = nullptr;
    char **tempDirectory = nullptr;
    bool valid = false;
};

SqlCipherApi &SqlCipher();
bool EnsureSqlCipher(JNIEnv *env);
long OpenDatabase(JNIEnv *env, jstring path, jstring tempDir);
bool RegisterProfile(JNIEnv *env);

} // namespace profile
} // namespace unigram

#ifdef UNIGRAM_SQLCIPHER_CALLS
#define sqlite3_bind_blob unigram::profile::SqlCipher().api_sqlite3_bind_blob
#define sqlite3_bind_double unigram::profile::SqlCipher().api_sqlite3_bind_double
#define sqlite3_bind_int unigram::profile::SqlCipher().api_sqlite3_bind_int
#define sqlite3_bind_int64 unigram::profile::SqlCipher().api_sqlite3_bind_int64
#define sqlite3_busy_handler unigram::profile::SqlCipher().api_sqlite3_busy_handler
#define sqlite3_db_config unigram::profile::SqlCipher().api_sqlite3_db_config
#define sqlite3_db_mutex unigram::profile::SqlCipher().api_sqlite3_db_mutex
#define sqlite3_extended_errcode unigram::profile::SqlCipher().api_sqlite3_extended_errcode
#define sqlite3_interrupt unigram::profile::SqlCipher().api_sqlite3_interrupt
#define sqlite3_mutex_leave unigram::profile::SqlCipher().api_sqlite3_mutex_leave
#define sqlite3_mutex_try unigram::profile::SqlCipher().api_sqlite3_mutex_try
#define sqlite3_sleep unigram::profile::SqlCipher().api_sqlite3_sleep
#define sqlite3_txn_state unigram::profile::SqlCipher().api_sqlite3_txn_state
#define sqlite3_bind_null unigram::profile::SqlCipher().api_sqlite3_bind_null
#define sqlite3_bind_text unigram::profile::SqlCipher().api_sqlite3_bind_text
#define sqlite3_close unigram::profile::SqlCipher().api_sqlite3_close
#define sqlite3_column_blob unigram::profile::SqlCipher().api_sqlite3_column_blob
#define sqlite3_column_bytes unigram::profile::SqlCipher().api_sqlite3_column_bytes
#define sqlite3_column_count unigram::profile::SqlCipher().api_sqlite3_column_count
#define sqlite3_column_double unigram::profile::SqlCipher().api_sqlite3_column_double
#define sqlite3_column_int unigram::profile::SqlCipher().api_sqlite3_column_int
#define sqlite3_column_int64 unigram::profile::SqlCipher().api_sqlite3_column_int64
#define sqlite3_column_text unigram::profile::SqlCipher().api_sqlite3_column_text
#define sqlite3_column_type unigram::profile::SqlCipher().api_sqlite3_column_type
#define sqlite3_db_handle unigram::profile::SqlCipher().api_sqlite3_db_handle
#define sqlite3_errmsg unigram::profile::SqlCipher().api_sqlite3_errmsg
#define sqlite3_exec unigram::profile::SqlCipher().api_sqlite3_exec
#define sqlite3_finalize unigram::profile::SqlCipher().api_sqlite3_finalize
#define sqlite3_free unigram::profile::SqlCipher().api_sqlite3_free
#define sqlite3_mprintf unigram::profile::SqlCipher().api_sqlite3_mprintf
#define sqlite3_open unigram::profile::SqlCipher().api_sqlite3_open
#define sqlite3_prepare_v2 unigram::profile::SqlCipher().api_sqlite3_prepare_v2
#define sqlite3_reset unigram::profile::SqlCipher().api_sqlite3_reset
#define sqlite3_step unigram::profile::SqlCipher().api_sqlite3_step
#define sqlite3_temp_directory (*unigram::profile::SqlCipher().tempDirectory)
#endif
