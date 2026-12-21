#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
MP_DIR=third_party/mediapipe
MP_LIB=app/src/main/jniLibs/arm64-v8a/libhand_landmarker.so
MODEL=app/src/main/assets/hand_landmarker.task
HEADER=app/src/main/cpp/third_party/mediapipe/tasks/c/vision/hand_landmarker/hand_landmarker.h
if [[ -s "$MP_LIB" && -s "$MODEL" && -s "$HEADER" ]]; then exit 0; fi
command -v git >/dev/null || { echo "Git is required."; exit 1; }
BAZEL="$(command -v bazel || command -v bazelisk || true)"
[[ -n "$BAZEL" ]] || { echo "Bazel or Bazelisk is required."; exit 1; }
: "${ANDROID_HOME:?Set ANDROID_HOME}"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}"
if [[ ! -f "$MP_DIR/.bazelversion" ]]; then rm -rf "$MP_DIR"; git clone --depth 1 --branch v0.10.35 https://github.com/google-ai-edge/mediapipe.git "$MP_DIR"; fi
mkdir -p "$(dirname "$MP_LIB")" "$(dirname "$MODEL")"
pushd "$MP_DIR" >/dev/null
"$BAZEL" build -c opt --config=android_arm64 --define=MEDIAPIPE_DISABLE_GPU=1 //mediapipe/tasks/c/vision/hand_landmarker:libhand_landmarker.so
cp bazel-bin/mediapipe/tasks/c/vision/hand_landmarker/libhand_landmarker.so "../../$MP_LIB"
mkdir -p ../app/src/main/cpp/third_party/mediapipe/tasks
cp -R mediapipe/tasks/c ../app/src/main/cpp/third_party/mediapipe/tasks/
popd >/dev/null
curl -L --fail --retry 3 https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task -o "$MODEL"
test "$(wc -c < "$MODEL")" -gt 1000000
echo "Native MediaPipe is ready."
