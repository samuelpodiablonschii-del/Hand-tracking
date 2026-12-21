# Hand Tracking — native C++ and TRG

Android-only hand-tracking app. Application logic, gesture recognition, rendering, and the TRG virtual machine run in C++17; TRG defines the app title and mode catalogue. A small Java NativeActivity integration owns Android camera access and calls Google's prebuilt MediaPipe Tasks Vision SDK. No Python, Bazel, or native MediaPipe source compilation is required.

Modes: Anime Gestures, Hand Gaming, Gesture Control, Tracking Studio, Magic Effects, and Custom Gestures.

The camera pipeline uses Android Camera2 and MediaPipe Hand Landmarker in live-stream mode, returning up to two hands with 21 normalized landmarks each to the C++ engine. The native renderer and TRG mode system remain in C++/TRG.

Build requirements: Android Studio or the supplied `studio` helper, Android SDK, JDK 17+, Android NDK, and CMake 3.22.1. Gradle downloads the official `hand_landmarker.task` model into app assets on the first build and resolves the prebuilt MediaPipe Tasks Vision Android artifact from Google Maven. Subsequent builds reuse the model. The app targets arm64-v8a Android devices.

The APK must still be built and tested on the target Android device; no successful build or camera-device test is claimed until confirmed.
