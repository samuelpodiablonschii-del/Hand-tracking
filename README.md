# Hand Tracking

An Android hand-tracking platform with a shared live tracking engine and modular experiences.

## Planned modules

- **Anime Gestures** — recognize hand signs and multi-step gesture sequences.
- **Hand Gaming** — map live hand movement to game controls.
- **Gesture Control** — use gestures to control app actions.
- **Tracking Studio** — inspect both hands and their 21 landmarks.
- **Magic Effects** — render visual effects anchored to tracked hands.
- **Custom Gestures** — record, label, and replay custom gesture patterns.

## Architecture

- Kotlin + CameraX for Android lifecycle, camera frames, and app UI.
- MediaPipe Tasks Vision Hand Landmarker for real-time two-hand landmark detection.
- C++ via JNI for gesture classification and sequence processing.
- One tracking pipeline shared by all modes.

## Build requirements

- Android Studio with JDK 17+
- Android SDK (compile SDK configured by the project)
- Android NDK and CMake (for the native C++ engine)

The initial implementation targets Android only. Camera permission is requested at runtime; camera frames are processed on-device.
