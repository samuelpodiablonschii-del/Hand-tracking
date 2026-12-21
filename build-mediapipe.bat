@echo off
setlocal
cd /d "%~dp0"
set "MP_DIR=third_party\mediapipe"
set "MP_LIB=app\src\main\jniLibs\arm64-v8a\libhand_landmarker.so"
set "MODEL=app\src\main\assets\hand_landmarker.task"
set "HEADER=app\src\main\cpp\third_party\mediapipe\tasks\c\vision\hand_landmarker\hand_landmarker.h"
if exist "%MP_LIB%" if exist "%MODEL%" if exist "%HEADER%" exit /b 0
where git >nul 2>nul || (echo Git is required for the one-time MediaPipe checkout.& exit /b 1)
where bazel >nul 2>nul
if errorlevel 1 (
  where bazelisk >nul 2>nul || (echo Bazel or Bazelisk is required.& exit /b 1)
  set "BAZEL=bazelisk"
) else set "BAZEL=bazel"
if not defined ANDROID_HOME set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
if not defined ANDROID_NDK_HOME if exist "%ANDROID_HOME%\ndk\27.2.12479018" set "ANDROID_NDK_HOME=%ANDROID_HOME%\ndk\27.2.12479018"
if not defined ANDROID_NDK_HOME (echo Set ANDROID_NDK_HOME to your installed NDK.& exit /b 1)
if not exist "%MP_DIR%\.bazelversion" (
  if exist "%MP_DIR%" rmdir /s /q "%MP_DIR%"
  git clone --depth 1 --branch v0.10.35 https://github.com/google-ai-edge/mediapipe.git "%MP_DIR%" || exit /b 1
)
pushd "%MP_DIR%"
%BAZEL% build -c opt --config=android_arm64 --define=MEDIAPIPE_DISABLE_GPU=1 //mediapipe/tasks/c/vision/hand_landmarker:libhand_landmarker.so
if errorlevel 1 (popd & exit /b 1)
mkdir "..\..\app\src\main\jniLibs\arm64-v8a" 2>nul
copy /y "bazel-bin\mediapipe\tasks\c\vision\hand_landmarker\libhand_landmarker.so" "..\..\%MP_LIB%" >nul || (popd & exit /b 1)
xcopy /e /i /y "mediapipe\tasks\c" "..\..\app\src\main\cpp\third_party\mediapipe\tasks\c" >nul
popd
mkdir "app\src\main\assets" 2>nul
curl -L --fail --retry 3 "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task" -o "%MODEL%" || exit /b 1
for %%F in ("%MODEL%") do if %%~zF LSS 1000000 (echo Model download incomplete.& exit /b 1)
echo Native MediaPipe is ready.
