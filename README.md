# Hand Tracking — native C++ and TRG

Android-only app. Application logic and tracking are C++17; TRG defines the app title and mode catalogue. No Kotlin or Java source files are used. Android's built-in NativeActivity is the entry point, and camera permission is requested from C++ through JNI.

Modes: Anime Gestures (pose recognition and sequences), Hand Gaming (index-finger target game), Gesture Control (swipe navigation), Tracking Studio (two-hand 21-point skeleton), Magic Effects (fingertip trails), and Custom Gestures (record and compare a saved pose).

The native pipeline uses Android NDK Camera2, MediaPipe Tasks C API Hand Landmarker, a CPU-rendered Android native window, and the project's real C++ TRGVM bytecode runtime. It is configured for two hands and CPU inference.

Build requirements: Android Studio, Android SDK, JDK 17+, Android NDK 27.x, CMake 3.22.1, Git, and Bazel/Bazelisk. Set ANDROID_HOME and ANDROID_NDK_HOME. The first Gradle build runs build-mediapipe.bat (Windows) or build-mediapipe.sh (Linux/macOS), checks out MediaPipe v0.10.35, builds the arm64 C API library, copies its C headers, and downloads the official hand_landmarker.task model. Later builds reuse those files.

The app targets arm64-v8a Android devices. MediaPipe C API is configured for CPU mode. No APK build or physical-device test is claimed from this session; the Android NDK and a camera device were not available here. The first local build must be checked in Android Studio.
