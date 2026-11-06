#include "profile_jni.h"

#include "../../tgnet/BuffersStorage.h"
#include "../../tgnet/NativeByteBuffer.h"
#include <openssl/crypto.h>

extern JavaVM *java;

namespace unigram {
namespace profile {
namespace {

jclass profileClass = nullptr;
jmethodID readConfig = nullptr;
jmethodID writeConfig = nullptr;
jmethodID databaseKey = nullptr;
jmethodID fail = nullptr;
jmethodID canMigrate = nullptr;
jmethodID isReady = nullptr;
jmethodID encryptionEnabled = nullptr;

JNIEnv *Environment() {
    JNIEnv *env = nullptr;
    return java && java->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK
            ? env : nullptr;
}

void WipeArray(JNIEnv *env, jbyteArray array) {
    if (!array) return;
    const auto size = env->GetArrayLength(array);
    auto bytes = env->GetByteArrayElements(array, nullptr);
    if (bytes) {
        OPENSSL_cleanse(bytes, size);
        env->ReleaseByteArrayElements(array, bytes, 0);
    }
}

} // namespace

bool RegisterProfile(JNIEnv *env) {
    const auto local = env->FindClass("org/unigram/android/security/UnigramDeviceProfile");
    if (!local) return false;
    profileClass = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    readConfig = env->GetStaticMethodID(profileClass, "readConfig", "(Ljava/lang/String;)[B");
    writeConfig = env->GetStaticMethodID(profileClass, "writeConfig", "(Ljava/lang/String;[B)V");
    databaseKey = env->GetStaticMethodID(profileClass, "databaseKey", "()[B");
    fail = env->GetStaticMethodID(profileClass, "fail", "()V");
    canMigrate = env->GetStaticMethodID(profileClass, "canMigrate", "()Z");
    isReady = env->GetStaticMethodID(profileClass, "isReady", "()Z");
    encryptionEnabled = env->GetStaticMethodID(profileClass, "isEncryptionEnabled", "()Z");
    return readConfig && writeConfig && databaseKey && fail && canMigrate && isReady
            && encryptionEnabled && !env->ExceptionCheck();
}

jbyteArray DatabaseKey(JNIEnv *env) {
    return static_cast<jbyteArray>(env->CallStaticObjectMethod(profileClass, databaseKey));
}

bool CanMigrate(JNIEnv *env) {
    return env->CallStaticBooleanMethod(profileClass, canMigrate) && !env->ExceptionCheck();
}

bool EncryptionEnabled(JNIEnv *env) {
    return env->CallStaticBooleanMethod(profileClass, encryptionEnabled) && !env->ExceptionCheck();
}

void LockProfile(JNIEnv *env) {
    if (!env) return;
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (profileClass && fail) env->CallStaticVoidMethod(profileClass, fail);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

bool IsReady() {
    const auto env = Environment();
    if (!env || !profileClass || !isReady) return false;
    if (env->ExceptionCheck()) { LockProfile(env); return false; }
    const auto ready = env->CallStaticBooleanMethod(profileClass, isReady);
    if (env->ExceptionCheck()) { LockProfile(env); return false; }
    return ready;
}

NativeByteBuffer *ReadConfig(const std::string &path, bool &unavailable) {
    if (unavailable) return nullptr;
    const auto env = Environment();
    if (!env || !profileClass) { unavailable = true; return nullptr; }
    if (env->ExceptionCheck()) { unavailable = true; LockProfile(env); return nullptr; }
    const auto name = env->NewStringUTF(path.c_str());
    if (!name) { unavailable = true; LockProfile(env); return nullptr; }
    const auto array = static_cast<jbyteArray>(env->CallStaticObjectMethod(profileClass, readConfig, name));
    env->DeleteLocalRef(name);
    if (env->ExceptionCheck()) {
        // Config is also read inside Datacenter's native constructor. Returning
        // with a pending Java exception would abort ART at the next JNI call.
        unavailable = true;
        LockProfile(env);
        if (array) env->DeleteLocalRef(array);
        return nullptr;
    }
    if (!array) return nullptr; // A fresh account, with no session file yet.
    const auto size = env->GetArrayLength(array);
    if (size <= 0 || size > 16 * 1024 * 1024) {
        unavailable = true;
        WipeArray(env, array);
        env->DeleteLocalRef(array);
        LockProfile(env);
        return nullptr;
    }
    const auto buffer = BuffersStorage::getInstance().getFreeBuffer(size);
    if (buffer) {
        env->GetByteArrayRegion(array, 0, size, reinterpret_cast<jbyte*>(buffer->bytes()));
    }
    const auto failed = !buffer || env->ExceptionCheck();
    if (failed) LockProfile(env);
    WipeArray(env, array);
    const auto wipeFailed = env->ExceptionCheck();
    env->DeleteLocalRef(array);
    if (failed || wipeFailed) {
        if (buffer) buffer->reuse();
        unavailable = true;
        LockProfile(env);
        return nullptr;
    }
    return buffer;
}

void WriteConfig(const std::string &path, NativeByteBuffer *buffer, bool &unavailable) {
    if (unavailable) return;
    const auto env = Environment();
    if (!env || !profileClass || buffer->position() > 16 * 1024 * 1024) {
        unavailable = true;
        LockProfile(env);
        return;
    }
    if (env->ExceptionCheck()) { unavailable = true; LockProfile(env); return; }
    const auto name = env->NewStringUTF(path.c_str());
    if (!name) { unavailable = true; LockProfile(env); return; }
    const auto array = env->NewByteArray(buffer->position());
    if (!array) {
        env->DeleteLocalRef(name);
        unavailable = true;
        LockProfile(env);
        return;
    }
    env->SetByteArrayRegion(array, 0, buffer->position(), reinterpret_cast<jbyte*>(buffer->bytes()));
    if (!env->ExceptionCheck()) env->CallStaticVoidMethod(profileClass, writeConfig, name, array);
    const auto failed = env->ExceptionCheck();
    // Writes also happen on a native network thread: Java has already locked
    // the profile, and the exception must not escape into unrelated callbacks.
    if (failed) LockProfile(env);
    WipeArray(env, array);
    const auto wipeFailed = env->ExceptionCheck();
    env->DeleteLocalRef(array);
    env->DeleteLocalRef(name);
    unavailable = failed || wipeFailed;
    if (wipeFailed) LockProfile(env);
}

} // namespace profile
} // namespace unigram
