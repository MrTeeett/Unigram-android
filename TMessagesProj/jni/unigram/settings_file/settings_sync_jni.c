#include "settings_sync_crypto.h"
#include "settings_file_crypto.h"
#include <jni.h>
#include <stdlib.h>
#include <string.h>

static void fail(JNIEnv *env) {
    jclass type = (*env)->FindClass(env, "java/io/IOException");
    if (type) (*env)->ThrowNew(env, type, "Sync authentication or encryption failed");
}

static unsigned char *copy(JNIEnv *env, jbyteArray input, jsize *size) {
    unsigned char *bytes;
    *size = input ? (*env)->GetArrayLength(env, input) : 0;
    if (*size > UNIGRAM_SYNC_LOCAL_MAX_BYTES) return NULL;
    bytes = malloc(*size ? (size_t)*size : 1);
    if (bytes && *size) (*env)->GetByteArrayRegion(env, input, 0, *size, (jbyte *)bytes);
    return bytes;
}

JNIEXPORT jbyteArray JNICALL
Java_org_unigram_shared_contracts_UnigramSyncCrypto_call(JNIEnv *env, jclass type, jint operation,
        jbyteArray key, jbyteArray input, jbyteArray aad, jint argument) {
    jsize key_size = 0, input_size = 0, aad_size = 0;
    unsigned char *k = NULL, *i = NULL, *a = NULL, *o = NULL;
    size_t size = 0;
    int result = -1;
    jbyteArray output = NULL;
    (void)type;
    k = copy(env, key, &key_size);
    i = copy(env, input, &input_size);
    a = copy(env, aad, &aad_size);
    if (!k || !i || !a || (*env)->ExceptionCheck(env)) goto done;
    if (operation == 0 && argument > 0 && argument <= 1024) size = argument;
    else if (operation == 1 && key_size == 32) size = 32;
    else if (operation == 2 && key_size == 32 && input_size <= UNIGRAM_SYNC_MAX_BYTES) size = 64;
    else if (operation == 3 && key_size == 32 && input_size >= 64 && input_size <= UNIGRAM_SYNC_MAX_BYTES) size = 1;
    else if (operation == 4 && key_size == 32 && input_size > 0 && input_size <= (argument == 3 ? UNIGRAM_SYNC_LOCAL_MAX_BYTES : UNIGRAM_SYNC_MAX_BYTES) - UNIGRAM_SYNC_BOX_OVERHEAD && aad_size <= 65536) size = input_size + UNIGRAM_SYNC_BOX_OVERHEAD;
    else if (operation == 5 && key_size == 32 && input_size > UNIGRAM_SYNC_BOX_OVERHEAD && input_size <= (argument == 3 ? UNIGRAM_SYNC_LOCAL_MAX_BYTES : UNIGRAM_SYNC_MAX_BYTES) && aad_size <= 65536) size = input_size - UNIGRAM_SYNC_BOX_OVERHEAD;
    else if (operation == 6 && input_size <= UNIGRAM_SYNC_MAX_BYTES) size = 32;
    if (!size) goto done;
    o = malloc(size);
    if (!o) goto done;
    switch (operation) {
    case 0: result = unigram_sync_random(o, size); break;
    case 1: result = unigram_sync_public(k, o); break;
    case 2: result = unigram_sync_sign(k, i, input_size, o); break;
    case 3: o[0] = unigram_sync_verify(k, i + 64, input_size - 64, i) == 0; result = 0; break;
    case 4: result = unigram_sync_seal(k, argument, a, aad_size, i, input_size, o); break;
    case 5: result = unigram_sync_open(k, argument, a, aad_size, i, input_size, o); break;
    case 6: result = unigram_sync_hash(i, input_size, o); break;
    }
    if (result == 0) {
        output = (*env)->NewByteArray(env, (jsize)size);
        if (output) (*env)->SetByteArrayRegion(env, output, 0, (jsize)size, (jbyte *)o);
    }
done:
    unigram_settings_file_wipe(k, key_size);
    unigram_settings_file_wipe(i, input_size);
    unigram_settings_file_wipe(a, aad_size);
    unigram_settings_file_wipe(o, size);
    free(k); free(i); free(a); free(o);
    if (!output && !(*env)->ExceptionCheck(env)) fail(env);
    return output;
}
