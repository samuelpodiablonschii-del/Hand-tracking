#include <jni.h>
#include "gesture_engine.h"

extern "C" JNIEXPORT jstring JNICALL
Java_com_trg_handtracking_MainActivity_classifyLandmarks(JNIEnv* env, jobject, jfloatArray coordinates) {
    if (!coordinates || env->GetArrayLength(coordinates) < 63) return env->NewStringUTF("UNKNOWN");
    jfloat values[63]{};
    env->GetFloatArrayRegion(coordinates, 0, 63, values);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return env->NewStringUTF("UNKNOWN"); }
    HandPose pose;
    for (int i = 0; i < 21; ++i)
        pose.points[static_cast<size_t>(i)] = {values[i*3], values[i*3+1], values[i*3+2]};
    const std::string label = classifyHand(pose);
    return env->NewStringUTF(label.c_str());
}
