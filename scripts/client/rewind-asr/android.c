#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"

// One Kotlin mutex owns the model and all of its file decoders.
JNIEXPORT jlong JNICALL Java_ai_impo_nativebridge_TinyLibrary_load(
    JNIEnv *env, jobject obj, jstring file, jstring vad) {
    const char *path = (*env)->GetStringUTFChars(env, file, NULL);
    if (!path) return 0;
    const char *voice = (*env)->GetStringUTFChars(env, vad, NULL);
    tinyasr_models *engine = NULL;
    if (voice) {
        char err[256];
        engine = tinyasr_load_file(path, voice, err, sizeof(err));
        (*env)->ReleaseStringUTFChars(env, vad, voice);
    }
    (*env)->ReleaseStringUTFChars(env, file, path);
    return (jlong)(intptr_t)engine;
}

JNIEXPORT void JNICALL Java_ai_impo_nativebridge_TinyLibrary_release(JNIEnv *env, jobject obj, jlong handle) {
    tinyasr_free((tinyasr_models *)(intptr_t)handle);
}

// Each line is the C library's UTF-8 JSON array. Avoid modified JNI UTF-8.
static int drain(tinyasr_file *decoder, char **lines, size_t *n) {
    const char *json;
    while ((json = tinyasr_file_next(decoder)) != NULL) {
        size_t len = strlen(json);
        if (len > 1024 * 1024 || *n + len + 1 > 1024 * 1024) return 0;
        char *next = realloc(*lines, *n + len + 1);
        if (!next) return 0;
        *lines = next;
        memcpy(next + *n, json, len);
        *n += len;
        next[(*n)++] = '\n';
    }
    return 1;
}

JNIEXPORT jbyteArray JNICALL Java_ai_impo_nativebridge_TinyLibrary_recognize(
    JNIEnv *env, jobject obj, jlong handle, jstring language, jshortArray samples) {
    const char *code = (*env)->GetStringUTFChars(env, language, NULL);
    if (!code) return NULL;
    char err[256];
    tinyasr_file *decoder = tinyasr_file_new((tinyasr_models *)(intptr_t)handle,
                                            code, 0, err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, language, code);
    if (!decoder) return NULL;
    jsize count = (*env)->GetArrayLength(env, samples);
    char *lines = NULL;
    size_t length = 0;
    jbyteArray result = NULL;
    for (jsize i = 0; i < count;) {
        jshort input[2048];
        float pcm[2048];
        jsize size = count - i > 2048 ? 2048 : count - i;
        (*env)->GetShortArrayRegion(env, samples, i, size, input);
        if ((*env)->ExceptionCheck(env)) goto done;
        for (jsize j = 0; j < size; j++) pcm[j] = input[j] / 32768.f;
        tinyasr_file_push(decoder, pcm, size);
        if (!drain(decoder, &lines, &length)) goto done;
        i += size;
    }
    tinyasr_file_finish(decoder);
    if (!drain(decoder, &lines, &length)) goto done;
    result = (*env)->NewByteArray(env, (jsize)length);
    if (result && length) (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (jbyte *)lines);
done:
    free(lines);
    tinyasr_file_free(decoder);
    return result;
}
