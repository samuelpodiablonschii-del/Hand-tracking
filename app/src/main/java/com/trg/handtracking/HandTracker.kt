package com.trg.handtracking
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class HandTracker(private val context: Context, private val onHands: (List<List<PointF>>, List<String>) -> Unit, private val onStatus: (String) -> Unit) {
    private var landmarker: HandLandmarker? = null
    private var provider: ProcessCameraProvider? = null
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    fun start(owner: LifecycleOwner, preview: PreviewView) {
        try {
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                .setRunningMode(RunningMode.LIVE_STREAM).setNumHands(2)
                .setMinHandDetectionConfidence(0.55f).setMinHandPresenceConfidence(0.55f).setMinTrackingConfidence(0.5f)
                .setResultListener { result: HandLandmarkerResult, _: MPImage -> consume(result) }
                .setErrorListener { error -> onStatus("Tracker error: " + error.message) }.build()
            landmarker = HandLandmarker.createFromOptions(context, options)
        } catch (error: Exception) { onStatus("Hand model failed: " + error.message); return }

        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val camera = future.get(); provider = camera
            val cameraPreview = androidx.camera.core.Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(executor) { image -> analyse(image) }
            try {
                camera.unbindAll()
                camera.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, cameraPreview, analysis)
                onStatus("Camera ready · show your hands")
            } catch (error: Exception) { onStatus("Camera binding failed: " + error.message) }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun analyse(proxy: ImageProxy) {
        try {
            val bitmap = proxy.toBitmap()
            val matrix = Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()) }
            val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            landmarker?.detectAsync(BitmapImageBuilder(upright).build(), SystemClock.uptimeMillis())
        } catch (error: Exception) { onStatus("Frame error: " + error.message) }
        finally { proxy.close() }
    }

    private fun consume(result: HandLandmarkerResult) {
        val hands = result.landmarks().map { list -> list.map { PointF(it.x(), it.y()) } }
        val labels = result.landmarks().map { list ->
            val values = FloatArray(63)
            list.forEachIndexed { i, point -> values[i*3] = point.x(); values[i*3+1] = point.y(); values[i*3+2] = point.z() }
            NativeGestureEngine.recognise(values)
        }
        onHands(hands, labels)
    }

    fun stop() { provider?.unbindAll(); landmarker?.close(); landmarker = null; executor.shutdown() }
}
