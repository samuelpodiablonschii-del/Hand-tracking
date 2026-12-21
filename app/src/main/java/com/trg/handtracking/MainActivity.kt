package com.trg.handtracking

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.MediaImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class MainActivity : ComponentActivity() {
 private lateinit var preview: PreviewView
 private lateinit var overlay: HandOverlay
 private lateinit var status: TextView
 private lateinit var result: TextView
 private val executor = Executors.newSingleThreadExecutor()
 private val timestamp = AtomicLong(0L)
 private var provider: ProcessCameraProvider? = null
 private var tracker: HandLandmarker? = null
 private var front = true
 private external fun classifyLandmarks(points: FloatArray): String

 private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
  if (granted) startCameraAndTracker() else status.text = "CAMERA PERMISSION REQUIRED"
 }

 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  window.statusBarColor = Color.rgb(10,8,20)
  window.navigationBarColor = Color.rgb(10,8,20)
  buildUi()
  if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
   startCameraAndTracker()
  else permission.launch(Manifest.permission.CAMERA)
 }

 private fun buildUi() {
  val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(10,8,20)) }
  preview = PreviewView(this).apply {
   scaleType = PreviewView.ScaleType.FILL_CENTER
   implementationMode = PreviewView.ImplementationMode.COMPATIBLE
  }
  root.addView(preview, FrameLayout.LayoutParams(-1,-1))
  overlay = HandOverlay(this)
  root.addView(overlay, FrameLayout.LayoutParams(-1,-1))

  val title = TextView(this).apply {
   text = "✦  MAGIC SIGNS  •  LIVE"; textSize = 17f
   typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
   gravity = Gravity.CENTER; setPadding(dp(18),dp(12),dp(18),dp(12))
   background = panel(0xD91B1230.toInt(),22)
  }
  val titleParams = FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL)
  titleParams.topMargin = dp(24); root.addView(title,titleParams)

  val flip = TextView(this).apply {
   text = "↻  FLIP"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
   setTextColor(Color.WHITE); gravity = Gravity.CENTER
   setPadding(dp(18),dp(13),dp(18),dp(13)); background = panel(0xFF713BC2.toInt(),28)
   setOnClickListener { front = !front; bindCamera() }
  }
  val flipParams = FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END)
  flipParams.setMargins(dp(12),dp(90),dp(16),0); root.addView(flip,flipParams)

  val card = LinearLayout(this).apply {
   orientation = LinearLayout.VERTICAL; setPadding(dp(18),dp(13),dp(18),dp(13))
   background = panel(0xE817102B.toInt(),20)
  }
  status = TextView(this).apply {
   text = "STARTING CAMERA…"; textSize = 11f; typeface = Typeface.DEFAULT_BOLD
   setTextColor(0xFFBFA6E8.toInt())
  }
  result = TextView(this).apply {
   text = "SHOW YOUR HAND"; textSize = 25f; typeface = Typeface.DEFAULT_BOLD
   setTextColor(Color.WHITE); setPadding(0,dp(5),0,0)
  }
  card.addView(status); card.addView(result)
  val cardParams = FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM)
  cardParams.setMargins(dp(16),0,dp(16),dp(104)); root.addView(card,cardParams)

  val dock = LinearLayout(this).apply {
   orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
   setPadding(dp(5),dp(8),dp(5),dp(8)); background = panel(0xEE171126.toInt(),20)
  }
  val modes = arrayOf("SIGNS","GAME","SWIPE","STUDIO","MAGIC","CUSTOM")
  modes.forEachIndexed { index, name ->
   val item = TextView(this).apply {
    text = name; textSize = 10f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
    setTextColor(if(index==0) Color.WHITE else 0xFFB5A7C9.toInt())
    setPadding(dp(4),dp(13),dp(4),dp(13))
    background = if(index==0) panel(0xFF713BC2.toInt(),14) else null
    setOnClickListener {
     for (i in 0 until dock.childCount) {
      val child = dock.getChildAt(i) as TextView
      val active = i == index
      child.setTextColor(if(active) Color.WHITE else 0xFFB5A7C9.toInt())
      child.background = if(active) panel(0xFF713BC2.toInt(),14) else null
     }
     status.text = "$name MODE"
    }
   }
   dock.addView(item,LinearLayout.LayoutParams(0,-2,1f))
  }
  val dockParams = FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM)
  dockParams.setMargins(dp(12),0,dp(12),dp(12)); root.addView(dock,dockParams)
  setContentView(root)
 }

 private fun startCameraAndTracker() {
  try {
   val options = HandLandmarker.HandLandmarkerOptions.builder()
    .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
    .setRunningMode(RunningMode.VIDEO).setNumHands(2).build()
   tracker = HandLandmarker.createFromOptions(this,options)
   val future = ProcessCameraProvider.getInstance(this)
   future.addListener({
    try { provider = future.get(); bindCamera() }
    catch (e: Exception) { status.text = "CAMERA START FAILED"; result.text = e.message ?: "CAMERA ERROR" }
   },ContextCompat.getMainExecutor(this))
  } catch (e: Exception) {
   status.text = "TRACKER INITIALISATION FAILED"; result.text = e.message ?: "MODEL ERROR"
  }
 }

 private fun bindCamera() {
  val cameraProvider = provider ?: return
  if (isFinishing || isDestroyed) return
  val selector = if(front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
  try {
   if(!cameraProvider.hasCamera(selector)) { status.text = "CAMERA NOT AVAILABLE"; return }
   val cameraPreview = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
   val analysis = ImageAnalysis.Builder()
    // MediaPipe Hand Landmarker requires RGBA_8888 input on Android.
    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
    .setImageQueueDepth(1).build()
   analysis.setAnalyzer(executor) { image -> analyse(image) }
   cameraProvider.unbindAll()
   cameraProvider.bindToLifecycle(this,selector,cameraPreview,analysis)
   overlay.mirrored = front
   status.text = "CAMERA LIVE  •  SHOW YOUR HAND"
  } catch (e: Exception) {
   status.text = "CAMERA BIND FAILED"; result.text = e.message ?: "CAMERA ERROR"
  }
 }

 private fun analyse(proxy: ImageProxy) {
  val media = proxy.image
  if(media == null || tracker == null || isFinishing || isDestroyed) { proxy.close(); return }
  var mpImage: com.google.mediapipe.framework.image.MPImage? = null
  try {
   mpImage = MediaImageBuilder(media).build()
   val rotation = ImageProcessingOptions.builder().setRotationDegrees(proxy.imageInfo.rotationDegrees).build()
   val now = SystemClock.uptimeMillis()
   val frameTime = timestamp.updateAndGet { previous -> maxOf(now,previous+1L) }
   val detected = tracker!!.detectForVideo(mpImage,rotation,frameTime)
   publish(detected)
  } catch(e: Exception) {
   runOnUiThread { status.text = "TRACKING ERROR"; result.text = e.message ?: "FRAME ERROR" }
  } finally { mpImage?.close(); proxy.close() }
 }

 private fun publish(detected: HandLandmarkerResult) {
  val points = ArrayList<FloatArray>()
  val labels = ArrayList<String>()
  for(hand in detected.landmarks()) {
   if(hand.size < 21) continue
   val data = FloatArray(63)
   for(i in 0 until 21) {
    data[i*3] = hand[i].x(); data[i*3+1] = hand[i].y(); data[i*3+2] = hand[i].z()
   }
   points.add(data); labels.add(classifyLandmarks(data))
  }
  runOnUiThread {
   if(isFinishing || isDestroyed) return@runOnUiThread
   overlay.hands = points; overlay.invalidate()
   if(labels.isEmpty()) { result.text = "SHOW YOUR HAND"; status.text = "CAMERA LIVE  •  NO HAND DETECTED" }
   else { result.text = labels.joinToString("  +  "); status.text = "HAND DETECTED  •  " + labels.size + " TRACKED" }
  }
 }

 private fun panel(color: Int, radius: Int) = GradientDrawable().apply {
  setColor(color); cornerRadius = dp(radius).toFloat(); setStroke(dp(1),0x447F55B5)
 }
 private fun dp(value: Int) = (value*resources.displayMetrics.density).toInt()

 override fun onDestroy() {
  provider?.unbindAll()
  val activeTracker = tracker
  tracker = null
  // Close MediaPipe after any in-flight analyzer callback has left the single camera thread.
  executor.execute { activeTracker?.close() }
  executor.shutdown()
  super.onDestroy()
 }
 companion object { init { System.loadLibrary("handtracking") } }
}

private class HandOverlay(context: android.content.Context) : View(context) {
 var hands: List<FloatArray> = emptyList()
 var mirrored = true
 private val line = Paint(3).apply { color=0xFFBD8CFF.toInt(); strokeWidth=5f; style=Paint.Style.STROKE; strokeCap=Paint.Cap.ROUND }
 private val glow = Paint(3).apply { color=0xFF9B55F5.toInt() }
 private val joint = Paint(3).apply { color=Color.WHITE }
 private val edges = arrayOf(
  intArrayOf(0,1),intArrayOf(1,2),intArrayOf(2,3),intArrayOf(3,4),
  intArrayOf(0,5),intArrayOf(5,6),intArrayOf(6,7),intArrayOf(7,8),
  intArrayOf(5,9),intArrayOf(9,10),intArrayOf(10,11),intArrayOf(11,12),
  intArrayOf(9,13),intArrayOf(13,14),intArrayOf(14,15),intArrayOf(15,16),
  intArrayOf(13,17),intArrayOf(17,18),intArrayOf(18,19),intArrayOf(19,20),intArrayOf(0,17)
 )
 override fun onDraw(canvas: Canvas) {
  super.onDraw(canvas)
  for(hand in hands) {
   fun x(i:Int) = (if(mirrored) 1f-hand[i*3] else hand[i*3])*width
   fun y(i:Int) = hand[i*3+1]*height
   for(edge in edges) canvas.drawLine(x(edge[0]),y(edge[0]),x(edge[1]),y(edge[1]),line)
   for(i in 0 until 21) { canvas.drawCircle(x(i),y(i),8f,glow); canvas.drawCircle(x(i),y(i),4f,joint) }
  }
 }
}
