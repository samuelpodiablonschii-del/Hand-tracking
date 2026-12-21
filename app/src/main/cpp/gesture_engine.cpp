#include <jni.h>
#include <cmath>

static bool fingerUp(const jfloat* p, int tip, int pip) {
    return p[tip * 3 + 1] + 0.015f < p[pip * 3 + 1];
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_trg_handtracking_NativeGestureEngine_classify(JNIEnv* env, jobject, jfloatArray input) {
    if (input == nullptr || env->GetArrayLength(input) != 63) return env->NewStringUTF("Tracking");
    jfloat p[63]; env->GetFloatArrayRegion(input, 0, 63, p);
    const bool index = fingerUp(p, 8, 6), middle = fingerUp(p, 12, 10);
    const bool ring = fingerUp(p, 16, 14), little = fingerUp(p, 20, 18);
    const int count = int(index) + int(middle) + int(ring) + int(little);
    const bool thumbOut = std::fabs(p[12] - p[0]) > std::fabs(p[9] - p[0]) + 0.025f;
    const char* label = "Open hand";
    if (count == 0 && !thumbOut) label = "Fist";
    else if (index && middle && !ring && !little) label = "Peace";
    else if (index && !middle && !ring && !little) label = "Point";
    else if (thumbOut && count <= 1) label = "Thumb gesture";
    return env->NewStringUTF(label);
}
