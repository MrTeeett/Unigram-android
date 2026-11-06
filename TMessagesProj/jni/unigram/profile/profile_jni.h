#pragma once

#include <jni.h>
#include <string>

class NativeByteBuffer;

namespace unigram {
namespace profile {

bool RegisterProfile(JNIEnv *env);
bool IsReady();
NativeByteBuffer *ReadConfig(const std::string &path, bool &unavailable);
void WriteConfig(const std::string &path, NativeByteBuffer *buffer, bool &unavailable);
jbyteArray DatabaseKey(JNIEnv *env);
bool CanMigrate(JNIEnv *env);
bool EncryptionEnabled(JNIEnv *env);
void LockProfile(JNIEnv *env);

} // namespace profile
} // namespace unigram
