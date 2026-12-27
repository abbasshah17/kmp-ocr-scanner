#ifndef ORT_SESSION_H
#define ORT_SESSION_H

#include <stddef.h>
#include <stdint.h>

// A small C layer over ONNX Runtime's C API: load a model, run one float input to one float output.

typedef struct OcrSession OcrSession;

typedef struct {
    const float *data;  // Owned by the output. Valid until ocr_output_free.
    size_t count;
    int64_t shape[4];
    size_t rank;
    void *owner;
} OcrOutput;

// Returns NULL on failure and writes the reason to `error`.
OcrSession *ocr_session_open(const char *path, int threads, char *error, size_t error_size);

// `input` is read in place during the call and never kept. Returns 0 on success.
int ocr_session_run(OcrSession *session, const float *input, size_t count, const int64_t *shape, size_t rank,
                    OcrOutput *output, char *error, size_t error_size);

void ocr_output_free(OcrOutput *output);
void ocr_session_close(OcrSession *session);

#endif
