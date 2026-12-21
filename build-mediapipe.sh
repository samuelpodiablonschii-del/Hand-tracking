#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

MP_DIR=third_party/mediapipe
MP_LIB=app/src/main/jniLibs/arm64-v8a/libhand_landmarker.so
MODEL=app/src/main/assets/hand_landmarker.task
HEADER=app/src/main/cpp/third_party/mediapipe/tasks/c/vision/hand_landmarker/hand_landmarker.h

if [[ -s "$MP_LIB" && -s "$MODEL" && -s "$HEADER" ]]; then
  echo "MediaPipe native files already exist; skipping Bazel."
  exit 0
fi

command -v git >/dev/null || { echo "Git is required."; exit 1; }
command -v curl >/dev/null || { echo "curl is required."; exit 1; }

# MediaPipe pins Bazel 7.4.1. On Termux, run its official Linux ARM64
# binary through glibc-runner; Android/Bionic cannot execute that binary.
BAZEL_CMD=()
if [[ "${PREFIX:-}" == *com.termux* ]]; then
  BAZEL_BIN="$PREFIX/bin/bazel-7.4.1-linux-arm64"
  command -v grun >/dev/null || {
    echo "Termux needs glibc-runner to execute MediaPipe's Linux Bazel binary."
    echo "Install once with: pkg install glibc-repo -y && pkg install glibc-runner -y"
    exit 1
  }
  [[ -x "$BAZEL_BIN" ]] || {
    echo "Missing $BAZEL_BIN"
    echo "Download the Bazel 7.4.1 ARM64 binary into $PREFIX/bin first."
    exit 1
  }
  BAZEL_CMD=(grun "$BAZEL_BIN")
else
  BAZEL_BIN="$(command -v bazelisk || command -v bazel || true)"
  [[ -n "$BAZEL_BIN" ]] || { echo "Bazel 7.4.1 or Bazelisk is required."; exit 1; }
  BAZEL_CMD=("$BAZEL_BIN")
fi

BAZEL_VERSION="$("${BAZEL_CMD[@]}" --version 2>&1 | tail -n 1)"
[[ "$BAZEL_VERSION" == *"7.4.1"* ]] || {
  echo "MediaPipe requires Bazel 7.4.1; found: $BAZEL_VERSION"
  exit 1
}

if [[ -z "${ANDROID_HOME:-}" ]]; then
  if [[ -d "$HOME/android-sdk" ]]; then
    export ANDROID_HOME="$HOME/android-sdk"
  elif [[ -d "$HOME/Android/Sdk" ]]; then
    export ANDROID_HOME="$HOME/Android/Sdk"
  fi
fi
: "${ANDROID_HOME:?Set ANDROID_HOME}"
if [[ -z "${ANDROID_NDK_HOME:-}" && -d "$ANDROID_HOME/ndk" ]]; then
  ANDROID_NDK_HOME="$(find "$ANDROID_HOME/ndk" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
  export ANDROID_NDK_HOME
fi
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}"

if [[ ! -f "$MP_DIR/.bazelversion" ]]; then
  rm -rf "$MP_DIR"
  git clone --depth 1 --branch v0.10.35 https://github.com/google-ai-edge/mediapipe.git "$MP_DIR"
fi

mkdir -p "$(dirname "$MP_LIB")" "$(dirname "$MODEL")"
pushd "$MP_DIR" >/dev/null
"${BAZEL_CMD[@]}" build -c opt --config=android_arm64 --define=MEDIAPIPE_DISABLE_GPU=1 //mediapipe/tasks/c/vision/hand_landmarker:libhand_landmarker.so
cp bazel-bin/mediapipe/tasks/c/vision/hand_landmarker/libhand_landmarker.so "../../$MP_LIB"
mkdir -p ../../app/src/main/cpp/third_party/mediapipe/tasks
cp -R mediapipe/tasks/c ../../app/src/main/cpp/third_party/mediapipe/tasks/
popd >/dev/null

curl -L --fail --retry 3 https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task -o "$MODEL"
test "$(wc -c < "$MODEL")" -gt 1000000
echo "Native MediaPipe is ready."
