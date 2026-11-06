#include "settings_file_crypto.h"
#include <jni.h>
#include <stdlib.h>

static void fail(JNIEnv *env, const char *message) {
    jclass type = (*env)->FindClass(env, "java/io/IOException");
    if (type != NULL) (*env)->ThrowNew(env, type, message);
}

JNIEXPORT jbyteArray JNICALL
Java_org_unigram_shared_contracts_UnigramSettingsFileCrypto_transform(
        JNIEnv *env, jclass type, jbyteArray input, jbyteArray password, jboolean seal) {
    jsize input_size, password_size;
    size_t output_size = 0;
    unsigned char *input_bytes = NULL, *password_bytes = NULL, *output_bytes = NULL;
    jbyteArray output = NULL;
    int status;
    if (type == NULL || input == NULL || password == NULL) {
        fail(env, "Invalid settings file");
        return NULL;
    }
    input_size = (*env)->GetArrayLength(env, input);
    password_size = (*env)->GetArrayLength(env, password);
    if (input_size <= 0 || (size_t)input_size > (seal
            ? UNIGRAM_SETTINGS_FILE_MAX_PAYLOAD_BYTES : UNIGRAM_SETTINGS_FILE_MAX_BYTES)
        || password_size <= 0 || password_size > UNIGRAM_SETTINGS_FILE_MAX_PASSWORD_BYTES) {
        fail(env, "Invalid settings file");
        return NULL;
    }
    input_bytes = malloc((size_t)input_size);
    password_bytes = malloc((size_t)password_size);
    if (input_bytes == NULL || password_bytes == NULL) goto unavailable;
    (*env)->GetByteArrayRegion(env, input, 0, input_size, (jbyte *)input_bytes);
    (*env)->GetByteArrayRegion(env, password, 0, password_size, (jbyte *)password_bytes);
    if ((*env)->ExceptionCheck(env)) goto done;
    if (seal) {
        output_size = (size_t)input_size + 160;
    } else if (unigram_settings_file_payload_size(input_bytes, (size_t)input_size,
                                             &output_size) != UNIGRAM_SETTINGS_FILE_OK) {
        fail(env, "Invalid settings file");
        goto done;
    }
    output_bytes = malloc(output_size);
    if (output_bytes == NULL) goto unavailable;
    status = seal ? unigram_settings_file_seal(input_bytes, input_size, password_bytes,
                    password_size, output_bytes, output_size)
                  : unigram_settings_file_open(input_bytes, input_size, password_bytes,
                    password_size, output_bytes, output_size);
    if (status != UNIGRAM_SETTINGS_FILE_OK) {
        fail(env, status == UNIGRAM_SETTINGS_FILE_AUTHENTICATION_FAILED
            ? "Wrong password or damaged settings file"
            : status == UNIGRAM_SETTINGS_FILE_INVALID ? "Invalid settings file"
            : "Settings file encryption is unavailable");
        goto done;
    }
    output = (*env)->NewByteArray(env, (jsize)output_size);
    if (output != NULL) (*env)->SetByteArrayRegion(env, output, 0, (jsize)output_size,
                                                 (const jbyte *)output_bytes);
    goto done;
unavailable:
    fail(env, "Settings file encryption is unavailable");
done:
    unigram_settings_file_wipe(input_bytes, (size_t)input_size);
    unigram_settings_file_wipe(password_bytes, (size_t)password_size);
    unigram_settings_file_wipe(output_bytes, output_size);
    free(input_bytes);
    free(password_bytes);
    free(output_bytes);
    return output;
}
