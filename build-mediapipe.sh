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

# TensorFlow's Bazel workspace needs a discoverable system Python during
# repository setup. This is a build-tool dependency; the Android app remains C++.
if [[ "${PREFIX:-}" == *com.termux* ]] && ! command -v python3 >/dev/null 2>&1; then
  command -v pkg >/dev/null || { echo "Termux pkg is required to install Python."; exit 1; }
  echo "Installing Python for MediaPipe's Bazel dependency setup..."
  pkg install -y python
fi
PYTHON_BIN="$(command -v python3 || command -v python || true)"
[[ -n "$PYTHON_BIN" ]] || {
  echo "Python 3 is required by MediaPipe/TensorFlow's Bazel setup."
  echo "Install it with: pkg install python"
  exit 1
}
export PYTHON_BIN_PATH="$PYTHON_BIN"

# TensorFlow's repository rule reads these values while Bazel resolves
# external repositories, so pass them as build options after the build command.
PYTHON_VERSION="$("$PYTHON_BIN" -c 'import sys; print("{}.{}".format(sys.version_info.major, sys.version_info.minor))')"
[[ "$PYTHON_VERSION" =~ ^[0-9]+\.[0-9]+$ ]] || {
  echo "Could not determine Python's major.minor version."
  exit 1
}
export HERMETIC_PYTHON_VERSION="$PYTHON_VERSION"
BAZEL_REPO_ENV=(
  "--repo_env=PYTHON_BIN_PATH=$PYTHON_BIN"
  "--repo_env=HERMETIC_PYTHON_VERSION=$HERMETIC_PYTHON_VERSION"
)
echo "Using Python $PYTHON_VERSION: $PYTHON_BIN"

BAZEL_CMD=()
BAZEL_STARTUP=()
if [[ "${PREFIX:-}" == *com.termux* ]]; then
  BAZEL_BIN="$PREFIX/bin/bazel-7.4.1-linux-arm64"
  command -v grun >/dev/null || {
    echo "Termux needs glibc-runner to configure MediaPipe's Linux Bazel binary."
    exit 1
  }
  [[ -x "$BAZEL_BIN" ]] || {
    echo "Missing $BAZEL_BIN"
    exit 1
  }
  JAVA_BIN="$(command -v java || true)"
  [[ -n "$JAVA_BIN" ]] || { echo "OpenJDK is required to run Bazel."; exit 1; }
  JAVA_HOME="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$JAVA_BIN")")")}" 
  [[ -x "$JAVA_HOME/bin/java" ]] || { echo "Java not found under $JAVA_HOME"; exit 1; }

  grun -c "$BAZEL_BIN"
  unset LD_PRELOAD
  BAZEL_CMD=("$BAZEL_BIN")
  BAZEL_STARTUP=("--server_javabase=$JAVA_HOME")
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
"${BAZEL_CMD[@]}" "${BAZEL_STARTUP[@]}" --batch build "${BAZEL_REPO_ENV[@]}" -c opt --config=android_arm64 --define=MEDIAPIPE_DISABLE_GPU=1 //mediapipe/tasks/c/vision/hand_landmarker:libhand_landmarker.so
cp bazel-bin/mediapipe/tasks/c/vision/hand_landmarker/libhand_landmarker.so "../../$MP_LIB"
mkdir -p ../../app/src/main/cpp/third_party/mediapipe/tasks
cp -R mediapipe/tasks/c ../../app/src/main/cpp/third_party/mediapipe/tasks/
popd >/dev/null

curl -L --fail --retry 3 https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task -o "$MODEL"
test "$(wc -c < "$MODEL")" -gt 1000000
echo "Native MediaPipe is ready."
