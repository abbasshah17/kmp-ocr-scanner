#include "ort_session.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <onnxruntime/onnxruntime_c_api.h>

struct OcrSession {
    OrtEnv *env;
    OrtSession *session;
    OrtMemoryInfo *memory;
    char *input_name;
    char *output_name;
};

static const OrtApi *api(void) { return OrtGetApiBase()->GetApi(ORT_API_VERSION); }

// Returns 1 if `status` is a failure, after copying its message and freeing it.
static int failed(OrtStatus *status, char *error, size_t error_size) {
    if (status == NULL) return 0;
    if (error != NULL && error_size > 0) snprintf(error, error_size, "%s", api()->GetErrorMessage(status));
    api()->ReleaseStatus(status);
    return 1;
}

static char *copy_name(OrtAllocator *allocator, char *name) {
    char *copy = strdup(name);
    OrtStatus *status = api()->AllocatorFree(allocator, name);
    if (status != NULL) api()->ReleaseStatus(status);
    return copy;
}

OcrSession *ocr_session_open(const char *path, int threads, char *error, size_t error_size) {
    const OrtApi *ort = api();
    if (ort == NULL) {
        snprintf(error, error_size, "ONNX Runtime is older than its headers");
        return NULL;
    }
    OcrSession *s = calloc(1, sizeof(OcrSession));
    if (s == NULL) return NULL;
    OrtSessionOptions *options = NULL;
    OrtAllocator *allocator = NULL;
    char *name = NULL;
    int ok = !failed(ort->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "ocr", &s->env), error, error_size) &&
             !failed(ort->DisableTelemetryEvents(s->env), error, error_size) && // On by default.
             !failed(ort->CreateSessionOptions(&options), error, error_size) &&
             !failed(ort->SetIntraOpNumThreads(options, threads), error, error_size) &&
             !failed(ort->CreateSession(s->env, path, options, &s->session), error, error_size) &&
             !failed(ort->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &s->memory), error, error_size) &&
             !failed(ort->GetAllocatorWithDefaultOptions(&allocator), error, error_size);
    if (ok && (ok = !failed(ort->SessionGetInputName(s->session, 0, allocator, &name), error, error_size)))
        s->input_name = copy_name(allocator, name);
    if (ok && (ok = !failed(ort->SessionGetOutputName(s->session, 0, allocator, &name), error, error_size)))
        s->output_name = copy_name(allocator, name);
    if (options != NULL) ort->ReleaseSessionOptions(options);
    if (!ok || s->input_name == NULL || s->output_name == NULL) {
        ocr_session_close(s);
        return NULL;
    }
    return s;
}

int ocr_session_run(OcrSession *s, const float *input, size_t count, const int64_t *shape, size_t rank,
                    OcrOutput *output, char *error, size_t error_size) {
    const OrtApi *ort = api();
    memset(output, 0, sizeof(*output));
    OrtValue *in = NULL;
    OrtValue *out = NULL;
    OrtTensorTypeAndShapeInfo *info = NULL;
    void *data = NULL;
    const char *input_names[] = {s->input_name};
    const char *output_names[] = {s->output_name};

    int ok = !failed(ort->CreateTensorWithDataAsOrtValue(s->memory, (void *)input, count * sizeof(float), shape, rank,
                                                         ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in), error, error_size) &&
             !failed(ort->Run(s->session, NULL, input_names, (const OrtValue *const *)&in, 1, output_names, 1, &out),
                     error, error_size) &&
             !failed(ort->GetTensorTypeAndShape(out, &info), error, error_size) &&
             !failed(ort->GetDimensionsCount(info, &output->rank), error, error_size);
    if (ok && output->rank > 4) {
        snprintf(error, error_size, "Unexpected output shape");
        ok = 0;
    }
    ok = ok && !failed(ort->GetDimensions(info, output->shape, output->rank), error, error_size) &&
         !failed(ort->GetTensorShapeElementCount(info, &output->count), error, error_size) &&
         !failed(ort->GetTensorMutableData(out, &data), error, error_size);

    if (info != NULL) ort->ReleaseTensorTypeAndShapeInfo(info);
    if (in != NULL) ort->ReleaseValue(in);
    if (!ok) {
        if (out != NULL) ort->ReleaseValue(out);
        return 1;
    }
    output->data = data;
    output->owner = out;
    return 0;
}

void ocr_output_free(OcrOutput *output) {
    if (output->owner != NULL) api()->ReleaseValue(output->owner);
    memset(output, 0, sizeof(*output));
}

void ocr_session_close(OcrSession *s) {
    if (s == NULL) return;
    const OrtApi *ort = api();
    if (s->memory != NULL) ort->ReleaseMemoryInfo(s->memory);
    if (s->session != NULL) ort->ReleaseSession(s->session);
    if (s->env != NULL) ort->ReleaseEnv(s->env);
    free(s->input_name);
    free(s->output_name);
    free(s);
}
