package com.trg.handtracking;

import android.Manifest;
import android.app.NativeActivity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.util.Log;


import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;

public final class TrackingActivity extends NativeActivity {
    private static final int CAMERA_PERMISSION = 4102;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader imageReader;
    private HandLandmarker landmarker;
    private volatile boolean closing;
    private long lastFrameAt;
    private TextureView previewView;
    private Surface previewSurface;
    private int cameraFacing = CameraCharacteristics.LENS_FACING_FRONT;
    private boolean trackingInitialised;

    private static native void nativeOnLandmarks(float[] coordinates, int handCount);
    private static native void nativeOnFrame(int[] argbPixels, int width, int height);

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        buildCameraUi();
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startTracking();
        else requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_PERMISSION && results.length > 0
                && results[0] == PackageManager.PERMISSION_GRANTED) startTracking();
    }

    private void startTracking() {
        if (closing || cameraThread != null) return;
        try {
            BaseOptions base = BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build();
            HandLandmarker.HandLandmarkerOptions options = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(base).setRunningMode(RunningMode.VIDEO).setNumHands(1)
                    .build();
            landmarker = HandLandmarker.createFromOptions(this, options);
            cameraThread = new HandlerThread("TRG-Camera");
            cameraThread.start();
            cameraHandler = new Handler(cameraThread.getLooper());
            trackingInitialised = true;
            if (previewView.isAvailable()) openCamera();
        } catch (Exception error) {
            Log.e("TRGTracking", "Unable to initialise hand tracking", error);
            closeTracking();
        }
    }


    private void buildCameraUi() {
        FrameLayout root = new FrameLayout(this);
        previewView = new TextureView(this);
        root.addView(previewView, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout controls = new FrameLayout(this);
        root.addView(controls, new FrameLayout.LayoutParams(-1, -1));

        TextView title = new TextView(this);
        title.setText("MAGIC SIGNS  •  LIVE");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        title.setGravity(Gravity.CENTER);
        title.setPadding(22, 12, 22, 12);
        title.setBackgroundColor(0xAA17102B);
        FrameLayout.LayoutParams titleParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        titleParams.topMargin = 36;
        controls.addView(title, titleParams);

        Button flip = new Button(this);
        flip.setText("FLIP CAMERA");
        flip.setTextColor(Color.WHITE);
        flip.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF713BC2));
        FrameLayout.LayoutParams flipParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        flipParams.setMargins(16, 16, 20, 28);
        controls.addView(flip, flipParams);
        flip.setOnClickListener(v -> switchCamera());

        previewView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
                if (trackingInitialised && !closing) openCamera();
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {}
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
                if (previewSurface != null) { previewSurface.release(); previewSurface = null; }
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}
        });
        addContentView(root, new FrameLayout.LayoutParams(-1, -1));
    }

    private void switchCamera() {
        if (closing || cameraHandler == null) return;
        cameraFacing = cameraFacing == CameraCharacteristics.LENS_FACING_FRONT
                ? CameraCharacteristics.LENS_FACING_BACK : CameraCharacteristics.LENS_FACING_FRONT;
        cameraHandler.post(() -> {
            try {
                if (session != null) { session.close(); session = null; }
                if (camera != null) { camera.close(); camera = null; }
                if (previewSurface != null) { previewSurface.release(); previewSurface = null; }
                openCamera();
            } catch (Exception error) {
                Log.e("TRGTracking", "Unable to switch camera", error);
            }
        });
    }

    private void openCamera() {
        if (closing || cameraHandler == null || !previewView.isAvailable()) return;
        try {
            CameraManager manager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            String selected = null;
            for (String id : manager.getCameraIdList()) {
                Integer facing = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == cameraFacing) { selected = id; break; }
            }
            if (selected == null) {
                Log.e("TRGTracking", "Requested camera is unavailable: " + cameraFacing);
                return;
            }
            if (imageReader == null) {
                imageReader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2);
                imageReader.setOnImageAvailableListener(this::onImage, cameraHandler);
            }
            SurfaceTexture texture = previewView.getSurfaceTexture();
            if (texture == null) return;
            texture.setDefaultBufferSize(1280, 960);
            previewSurface = new Surface(texture);
            final Surface displaySurface = previewSurface;
            manager.openCamera(selected, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice value) {
                    if (closing || displaySurface != previewSurface) { value.close(); return; }
                    camera = value;
                    try {
                        value.createCaptureSession(Arrays.asList(displaySurface, imageReader.getSurface()),
                                new CameraCaptureSession.StateCallback() {
                                    @Override public void onConfigured(CameraCaptureSession configured) {
                                        if (closing || displaySurface != previewSurface) { configured.close(); return; }
                                        session = configured;
                                        try {
                                            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                            request.addTarget(displaySurface);
                                            request.addTarget(imageReader.getSurface());
                                            request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                                            configured.setRepeatingRequest(request.build(), null, cameraHandler);
                                        } catch (Exception error) {
                                            Log.e("TRGTracking", "Unable to start camera preview", error);
                                            configured.close();
                                        }
                                    }
                                    @Override public void onConfigureFailed(CameraCaptureSession failed) {
                                        Log.e("TRGTracking", "Camera preview configuration failed");
                                        failed.close();
                                    }
                                }, cameraHandler);
                    } catch (Exception error) {
                        Log.e("TRGTracking", "Unable to create camera session", error);
                        value.close();
                    }
                }
                @Override public void onDisconnected(CameraDevice value) {
                    value.close();
                    if (camera == value) camera = null;
                    Log.e("TRGTracking", "Camera disconnected");
                }
                @Override public void onError(CameraDevice value, int error) {
                    value.close();
                    if (camera == value) camera = null;
                    Log.e("TRGTracking", "Camera error: " + error);
                }
            }, cameraHandler);
        } catch (Exception error) {
            Log.e("TRGTracking", "Unable to open camera", error);
        }
    }

    private void onImage(ImageReader reader) {
        Image image = reader.acquireLatestImage();
        if (image == null) return;
        long frameTime = SystemClock.elapsedRealtime();
        if (frameTime - lastFrameAt < 100L) { image.close(); return; }
        lastFrameAt = frameTime;
        Bitmap bitmap = null;
        MPImage mpImage = null;
        try {
            Bitmap source = yuvToBitmap(image);
            if (source == null || landmarker == null || closing) {
                if (source != null) source.recycle();
                return;
            }
            android.graphics.Matrix transform = new android.graphics.Matrix();
            transform.postRotate(90.0f);
            transform.postScale(-1.0f, 1.0f);
            bitmap = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(), transform, true);
            source.recycle();
            int[] argb = new int[bitmap.getWidth() * bitmap.getHeight()];
            bitmap.getPixels(argb, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
            nativeOnFrame(argb, bitmap.getWidth(), bitmap.getHeight());
            mpImage = new BitmapImageBuilder(bitmap).build();
            HandLandmarkerResult result = landmarker.detectForVideo(mpImage, SystemClock.uptimeMillis());
            onResult(result);
        } catch (Exception error) {
            Log.e("TRGTracking", "Frame processing failed", error);
        } finally {
            if (mpImage != null) mpImage.close();
            if (bitmap != null) bitmap.recycle();
            image.close();
        }
    }

    private Bitmap yuvToBitmap(Image image) {
        int width = image.getWidth(), height = image.getHeight();
        Image.Plane[] planes = image.getPlanes();
        ByteBuffer y = planes[0].getBuffer(), u = planes[1].getBuffer(), v = planes[2].getBuffer();
        int yRow = planes[0].getRowStride(), uvRow = planes[1].getRowStride();
        int uvPixel = planes[1].getPixelStride();
        int[] pixels = new int[width * height];
        for (int row = 0; row < height; row++) {
            for (int col = 0; col < width; col++) {
                int yy = y.get(row * yRow + col) & 255;
                int uv = (row / 2) * uvRow + (col / 2) * uvPixel;
                int uu = (u.get(uv) & 255) - 128, vv = (v.get(uv) & 255) - 128;
                int c = Math.max(0, yy - 16);
                int r = clamp((298 * c + 409 * vv + 128) >> 8);
                int g = clamp((298 * c - 100 * uu - 208 * vv + 128) >> 8);
                int b = clamp((298 * c + 516 * uu + 128) >> 8);
                pixels[row * width + col] = 0xff000000 | (r << 16) | (g << 8) | b;
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        return bitmap;
    }

    private static int clamp(int value) { return Math.max(0, Math.min(255, value)); }

    private void onResult(HandLandmarkerResult result) {
            List<List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>> hands = result.landmarks();
            int count = Math.min(2, hands.size());
            float[] coordinates = new float[count * 63];
            for (int h = 0; h < count; h++) {
                List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> points = hands.get(h);
                for (int p = 0; p < 21 && p < points.size(); p++) {
                    int offset = h * 63 + p * 3;
                    coordinates[offset] = 1.0f - points.get(p).x();
                    coordinates[offset + 1] = points.get(p).y();
                    coordinates[offset + 2] = points.get(p).z();
                }
            }
            nativeOnLandmarks(coordinates, count);
    }

    private void closeTracking() {
        closing = true;
        final Handler handler = cameraHandler;
        final HandlerThread thread = cameraThread;
        Runnable cleanup = () -> {
            try {
                if (session != null) { session.close(); session = null; }
                if (camera != null) { camera.close(); camera = null; }
                if (imageReader != null) { imageReader.close(); imageReader = null; }
                if (previewSurface != null) { previewSurface.release(); previewSurface = null; }
                if (landmarker != null) { landmarker.close(); landmarker = null; }
            } catch (Exception error) {
                Log.e("TRGTracking", "Camera shutdown failed", error);
            } finally {
                cameraHandler = null;
                cameraThread = null;
                if (thread != null) thread.quitSafely();
            }
        };
        if (handler != null && thread != null && Looper.myLooper() != thread.getLooper()) {
            handler.post(cleanup);
        } else {
            cleanup.run();
        }
    }

    @Override protected void onDestroy() {
        closeTracking();
        super.onDestroy();
    }
}
