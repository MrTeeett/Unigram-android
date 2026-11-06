#include <jni.h>

#include <algorithm>
#include <array>
#include <cctype>
#include <cstdint>
#include <exception>
#include <limits>
#include <memory>
#include <new>
#include <string>
#include <vector>

#include "whisper.h"
#include "ggml-backend.h"
#include "unigram_gguf.h"

namespace {

struct NativeContext {
    std::unique_ptr<whisper_context, decltype(&whisper_free)> whisper{nullptr, &whisper_free};
    std::unique_ptr<UnigramGgufContext, decltype(&unigram_gguf_free)> gguf{nullptr, &unigram_gguf_free};
};

void throwJavaException(JNIEnv *env, const char *className, const char *message) {
    jclass exceptionClass = env->FindClass(className);
    if (exceptionClass != nullptr) {
        env->ThrowNew(exceptionClass, message);
    }
}

void throwJavaExceptionUnlessPending(JNIEnv *env, const char *className, const char *message) {
    if (!env->ExceptionCheck()) {
        throwJavaException(env, className, message);
    }
}

class ScopedUtfChars final {
public:
    ScopedUtfChars(JNIEnv *env, jstring value)
            : env_(env), value_(value), chars_(value == nullptr ? nullptr : env->GetStringUTFChars(value, nullptr)) {
    }

    ~ScopedUtfChars() {
        if (chars_ != nullptr) {
            env_->ReleaseStringUTFChars(value_, chars_);
        }
    }

    ScopedUtfChars(const ScopedUtfChars &) = delete;
    ScopedUtfChars &operator=(const ScopedUtfChars &) = delete;

    const char *get() const {
        return chars_;
    }

private:
    JNIEnv *env_;
    jstring value_;
    const char *chars_;
};

class Cancellation final {
public:
    Cancellation(JNIEnv *env, jobject flag) : owner_(env) {
        if (env->GetJavaVM(&vm_) != JNI_OK) return;
        flag_ = env->NewGlobalRef(flag);
        jclass type = env->GetObjectClass(flag);
        if (type != nullptr) {
            get_ = env->GetMethodID(type, "get", "()Z");
            env->DeleteLocalRef(type);
        }
    }

    ~Cancellation() {
        if (flag_ != nullptr) owner_->DeleteGlobalRef(flag_);
    }

    bool valid() const { return vm_ != nullptr && flag_ != nullptr && get_ != nullptr; }

    bool cancelled() const {
        JNIEnv *env = nullptr;
        bool attached = false;
        if (vm_->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
            if (vm_->AttachCurrentThread(&env, nullptr) != JNI_OK) return true;
            attached = true;
        }
        const bool result = env->CallBooleanMethod(flag_, get_) == JNI_TRUE || env->ExceptionCheck();
        if (attached) vm_->DetachCurrentThread();
        return result;
    }

private:
    JNIEnv *owner_;
    JavaVM *vm_ = nullptr;
    jobject flag_ = nullptr;
    jmethodID get_ = nullptr;
};

std::string trim(const std::string &value) {
    auto first = std::find_if_not(value.begin(), value.end(), [](unsigned char c) {
        return std::isspace(c) != 0;
    });
    auto last = std::find_if_not(value.rbegin(), value.rend(), [](unsigned char c) {
        return std::isspace(c) != 0;
    }).base();
    if (first >= last) {
        return {};
    }
    return std::string(first, last);
}

jstring utf8ToJString(JNIEnv *env, const std::string &value) {
    if (value.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        throwJavaException(env, "java/lang/IllegalArgumentException", "Transcription result is too large");
        return nullptr;
    }

    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(value.size()));
    if (bytes == nullptr) {
        return nullptr;
    }
    if (!value.empty()) {
        env->SetByteArrayRegion(
                bytes,
                0,
                static_cast<jsize>(value.size()),
                reinterpret_cast<const jbyte *>(value.data()));
        if (env->ExceptionCheck()) {
            env->DeleteLocalRef(bytes);
            return nullptr;
        }
    }

    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr) {
        env->DeleteLocalRef(bytes);
        return nullptr;
    }
    jmethodID constructor = env->GetMethodID(stringClass, "<init>", "([BLjava/lang/String;)V");
    if (constructor == nullptr) {
        env->DeleteLocalRef(stringClass);
        env->DeleteLocalRef(bytes);
        return nullptr;
    }
    jstring charsetName = env->NewStringUTF("UTF-8");
    if (charsetName == nullptr) {
        env->DeleteLocalRef(stringClass);
        env->DeleteLocalRef(bytes);
        return nullptr;
    }
    auto result = static_cast<jstring>(env->NewObject(stringClass, constructor, bytes, charsetName));
    env->DeleteLocalRef(charsetName);
    env->DeleteLocalRef(stringClass);
    env->DeleteLocalRef(bytes);
    return result;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_org_unigram_android_transcription_LocalWhisperNative_nativeCreate(
        JNIEnv *env,
        jclass,
        jstring modelPath,
        jboolean flashAttention,
        jboolean gguf) {
    if (modelPath == nullptr) {
        throwJavaException(env, "java/lang/IllegalArgumentException", "Whisper model path is missing");
        return 0;
    }

    try {
        ScopedUtfChars path(env, modelPath);
        if (path.get() == nullptr) {
            return 0;
        }

        auto native = std::make_unique<NativeContext>();
        if (gguf == JNI_TRUE) {
            UnigramGgufContext *context = nullptr;
            const auto status = unigram_gguf_create(path.get(), &context);
            native->gguf.reset(context);
            if (status != UnigramGgufOk) {
                throwJavaException(env, status == UnigramGgufNoMemory ? "java/lang/OutOfMemoryError" : "java/io/IOException",
                        "Unable to load the selected local model");
                return 0;
            }
            return reinterpret_cast<jlong>(native.release());
        }

        whisper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        whisper_context_params params = whisper_context_default_params();
        params.use_gpu = false;
        params.flash_attn = flashAttention == JNI_TRUE;
        auto context = std::unique_ptr<whisper_context, decltype(&whisper_free)>(
                whisper_init_from_file_with_params(path.get(), params), &whisper_free);
        if (!context) {
            throwJavaException(env, "java/io/IOException", "Unable to load the selected Whisper model");
            return 0;
        }
        native->whisper = std::move(context);
        return reinterpret_cast<jlong>(native.release());
    } catch (const std::bad_alloc &) {
        throwJavaExceptionUnlessPending(env, "java/lang/OutOfMemoryError", "Not enough memory to load the Whisper model");
    } catch (const std::exception &) {
        throwJavaExceptionUnlessPending(env, "java/io/IOException", "Unable to load the selected Whisper model");
    } catch (...) {
        throwJavaExceptionUnlessPending(env, "java/lang/RuntimeException", "Unexpected native Whisper model error");
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_org_unigram_android_transcription_LocalWhisperNative_nativeFree(
        JNIEnv *,
        jclass,
        jlong contextPointer) {
    delete reinterpret_cast<NativeContext *>(contextPointer);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_unigram_android_transcription_LocalWhisperNative_nativeTranscribe(
        JNIEnv *env,
        jclass,
        jlong contextPointer,
        jshortArray pcm16,
        jint requestedSampleCount,
        jstring language,
        jint threadCount,
        jint quality,
        jobject cancelled) {
    auto *native = reinterpret_cast<NativeContext *>(contextPointer);
    if (native == nullptr) {
        throwJavaException(env, "java/lang/IllegalStateException", "Whisper context is not initialized");
        return nullptr;
    }
    if (pcm16 == nullptr) {
        throwJavaException(env, "java/lang/IllegalArgumentException", "Decoded audio is empty");
        return nullptr;
    }
    const jsize arrayLength = env->GetArrayLength(pcm16);
    if (requestedSampleCount <= 0 || requestedSampleCount > arrayLength) {
        throwJavaException(env, "java/lang/IllegalArgumentException", "Decoded audio length is invalid");
        return nullptr;
    }

    try {
        const jsize sampleCount = static_cast<jsize>(requestedSampleCount);
        std::vector<float> samples(static_cast<size_t>(sampleCount));
        constexpr float scale = 1.0f / 32768.0f;
        std::array<jshort, 16 * 1024> inputBuffer{};
        for (jsize offset = 0; offset < sampleCount;) {
            const jsize count = std::min<jsize>(
                    static_cast<jsize>(inputBuffer.size()),
                    sampleCount - offset);
            env->GetShortArrayRegion(pcm16, offset, count, inputBuffer.data());
            if (env->ExceptionCheck()) {
                return nullptr;
            }
            for (jsize i = 0; i < count; ++i) {
                samples[static_cast<size_t>(offset + i)] = static_cast<float>(inputBuffer[static_cast<size_t>(i)]) * scale;
            }
            offset += count;
        }

        std::string languageValue = "auto";
        ScopedUtfChars languageChars(env, language);
        if (language != nullptr && languageChars.get() == nullptr) {
            return nullptr;
        }
        if (languageChars.get() != nullptr && languageChars.get()[0] != '\0') {
            languageValue = languageChars.get();
        }

        if (native->gguf) {
            Cancellation cancellation(env, cancelled);
            if (!cancellation.valid()) return nullptr;
            const char *text = nullptr;
            const auto status = unigram_gguf_run(native->gguf.get(), samples.data(), static_cast<int>(samples.size()),
                    languageValue.c_str(), threadCount, quality,
                    [](void *opaque) { return static_cast<Cancellation *>(opaque)->cancelled(); },
                    &cancellation, &text);
            if (status != UnigramGgufOk) {
                throwJavaException(env, status == UnigramGgufNoMemory ? "java/lang/OutOfMemoryError"
                        : status == UnigramGgufLanguageInvalid ? "java/lang/IllegalArgumentException"
                        : status == UnigramGgufCancelled ? "java/util/concurrent/CancellationException"
                        : "java/lang/RuntimeException", "Local model transcription failed");
                return nullptr;
            }
            return utf8ToJString(env, text == nullptr ? std::string() : std::string(text));
        }
        auto *context = native->whisper.get();
        if (context == nullptr) {
            throwJavaException(env, "java/lang/IllegalStateException", "Local model is not initialized");
            return nullptr;
        }

        whisper_full_params params = whisper_full_default_params(quality == 2
                ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
        params.n_threads = std::clamp(static_cast<int>(threadCount), 1, 16);
        if (quality == 0) params.temperature_inc = 0.0f;
        if (quality == 2) {
            params.beam_search.beam_size = 5;
            params.greedy.best_of = 5;
        }
        if (languageValue != "auto" && whisper_lang_id(languageValue.c_str()) < 0) {
            throwJavaException(env, "java/lang/IllegalArgumentException", "Unknown Whisper language");
            return nullptr;
        }
        Cancellation cancellation(env, cancelled);
        if (!cancellation.valid()) return nullptr;
        params.abort_callback = [](void *opaque) {
            return static_cast<Cancellation *>(opaque)->cancelled();
        };
        params.abort_callback_user_data = &cancellation;
        params.encoder_begin_callback = [](whisper_context *, whisper_state *, void *opaque) {
            return !static_cast<Cancellation *>(opaque)->cancelled();
        };
        params.encoder_begin_callback_user_data = &cancellation;
        params.translate = false;
        params.no_context = true;
        params.no_timestamps = true;
        params.single_segment = false;
        params.print_special = false;
        params.print_progress = false;
        params.print_realtime = false;
        params.print_timestamps = false;
        params.token_timestamps = false;
        params.language = languageValue.c_str();
        // "auto" already enables language detection while continuing transcription.
        // detect_language=true would stop after detection without producing text.
        params.detect_language = false;

        const int result = whisper_full(context, params, samples.data(), static_cast<int>(samples.size()));
        if (result != 0) {
            throwJavaException(env, "java/lang/RuntimeException", "Local Whisper transcription failed");
            return nullptr;
        }

        std::string text;
        const int segmentCount = whisper_full_n_segments(context);
        for (int i = 0; i < segmentCount; ++i) {
            const char *segment = whisper_full_get_segment_text(context, i);
            if (segment != nullptr) {
                text.append(segment);
            }
        }
        text = trim(text);
        return utf8ToJString(env, text);
    } catch (const std::bad_alloc &) {
        throwJavaExceptionUnlessPending(env, "java/lang/OutOfMemoryError", "Not enough memory for local Whisper transcription");
    } catch (const std::exception &) {
        throwJavaExceptionUnlessPending(env, "java/lang/RuntimeException", "Local Whisper transcription failed");
    } catch (...) {
        throwJavaExceptionUnlessPending(env, "java/lang/RuntimeException", "Unexpected native Whisper transcription error");
    }
    return nullptr;
}
