#include <dlfcn.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include "onnxruntime/onnxruntime_c_api.h"
#include "onnxruntime/coreml_provider_factory.h"

static const OrtApiBase *(*get_api_base)(void);
static OrtStatus *(*append_coreml)(OrtSessionOptions *, uint32_t);
static pthread_once_t load_once = PTHREAD_ONCE_INIT;

static void load_runtime(void) {
    void *library = dlopen("@loader_path/../Frameworks/libImpoONNXRuntime.dylib", RTLD_NOW | RTLD_LOCAL);
    if (library) {
        get_api_base = dlsym(library, "OrtGetApiBase");
        append_coreml = dlsym(library, "OrtSessionOptionsAppendExecutionProvider_CoreML");
    }
    if (!get_api_base || !append_coreml) {
        const char *error = dlerror();
        fprintf(stderr, "Could not load bundled ONNX Runtime: %s\n", error ? error : "missing entry points");
        abort();
    }
}

const OrtApiBase *OrtGetApiBase(void) {
    pthread_once(&load_once, load_runtime);
    return get_api_base();
}

OrtStatus *OrtSessionOptionsAppendExecutionProvider_CoreML(OrtSessionOptions *options, uint32_t flags) {
    pthread_once(&load_once, load_runtime);
    return append_coreml(options, flags);
}
