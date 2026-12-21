#pragma once
#include <stddef.h>
#ifdef __cplusplus
extern "C" {
#endif

typedef int (*trgvm_input_callback)(const char* prompt, char* answer, size_t answer_capacity, void* context);
typedef void (*trgvm_output_callback)(const char* text, size_t text_length, void* context);

void trgvm_set_input_callback(trgvm_input_callback callback, void* context);
void trgvm_set_output_callback(trgvm_output_callback callback, void* context);
int trgvm_compile_file(const char* source_path, const char* bytecode_path, char* error, size_t error_capacity);
int trgvm_run_file(const char* bytecode_path, char* output, size_t output_capacity, char* error, size_t error_capacity);

#ifdef __cplusplus
}
#endif
