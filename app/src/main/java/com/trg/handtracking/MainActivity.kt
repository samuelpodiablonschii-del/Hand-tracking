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
 @Volatile private var currentMode = "SIGNS"
 private var candidateLabel = ""
 private var candidateFrames = 0
 private var stableLabel = ""
 private var gameScore = 0
 private var gameTargetIndex = 0
 private var gameStartedAt = 0L
 private var gameActive = false
 private val studioPoses = linkedMapOf<String, FloatArray>()
 private var lastAcceptedGameLabel = ""
 private var previousWristX = Float.NaN
 private var previousWristTime = 0L
 private val gameTargets = arrayOf("OPEN PALM","FIST","VICTORY","POINT","THREE","OK")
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
   scaleType = PreviewView.ScaleType.FIT_CENTER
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

  val skeletonToggle = TextView(this).apply {
   text = "SKELETON: ON"; textSize = 12f; typeface = Typeface.DEFAULT_BOLD
   setTextColor(Color.WHITE); gravity = Gravity.CENTER
   setPadding(dp(13),dp(11),dp(13),dp(11)); background = panel(0xE817102B.toInt(),24)
   setOnClickListener {
    val visible = !this@MainActivity.overlay.isSkeletonVisible()
    this@MainActivity.overlay.setSkeletonVisible(visible)
    text = if(visible) "SKELETON: ON" else "SKELETON: OFF"
    background = panel(if(visible) 0xE817102B.toInt() else 0xFF713BC2.toInt(),24)
   }
  }
  val skeletonParams = FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END)
  skeletonParams.setMargins(dp(12),dp(148),dp(16),0); root.addView(skeletonToggle,skeletonParams)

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
     currentMode = name
     if (name == "GAME") {
      gameScore = 0
      gameTargetIndex = 0
      gameStartedAt = SystemClock.uptimeMillis()
      gameActive = true
      lastAcceptedGameLabel = ""
      result.text = "SHOW: " + gameTargets[gameTargetIndex]
      status.text = "GAME • SCORE 0"
     } else {
      result.text = when(name) {
       "SIGNS" -> "SHOW YOUR HAND"
       "SWIPE" -> "MOVE YOUR HAND"
       "STUDIO" -> "LIVE LANDMARK STUDIO"
       "MAGIC" -> "CAST A GESTURE"
       else -> "CUSTOM GESTURES"
      }
      status.text = "$name MODE • READY"
     }
     previousWristX = Float.NaN
     previousWristTime = 0L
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
    .setRunningMode(RunningMode.VIDEO)
    .setNumHands(2)
    .setMinHandDetectionConfidence(0.65f)
    .setMinHandPresenceConfidence(0.65f)
    .setMinTrackingConfidence(0.70f)
    .build()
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
   val rotated = proxy.imageInfo.rotationDegrees % 180 != 0
   publish(detected, if(rotated) proxy.height else proxy.width, if(rotated) proxy.width else proxy.height, proxy.imageInfo.rotationDegrees)
  } catch(e: Exception) {
   runOnUiThread { status.text = "TRACKING ERROR"; result.text = e.message ?: "FRAME ERROR" }
  } finally { mpImage?.close(); proxy.close() }
 }

 private fun publish(detected: HandLandmarkerResult, sourceWidth: Int, sourceHeight: Int, rotationDegrees: Int) {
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

  val rawLabel = labels.firstOrNull() ?: ""
  if (rawLabel.isNotEmpty()) {
   if (rawLabel == candidateLabel) candidateFrames++ else {
    candidateLabel = rawLabel
    candidateFrames = 1
   }
   if (candidateFrames >= 3) stableLabel = rawLabel
  } else {
   candidateLabel = ""
   candidateFrames = 0
   stableLabel = ""
   previousWristX = Float.NaN
  }

  var swipe = ""
  if (currentMode == "SWIPE" && points.isNotEmpty()) {
   val x = points[0][0]
   val now = SystemClock.uptimeMillis()
   if (previousWristX.isNaN()) {
    previousWristX = x
    previousWristTime = now
   } else {
    val elapsed = now-previousWristTime
    val dx = x-previousWristX
    val screenDx = if(front) -dx else dx
    if (elapsed >= 220L && elapsed <= 800L && kotlin.math.abs(screenDx) > 0.18f) {
     swipe = if(screenDx > 0f) "SWIPE RIGHT" else "SWIPE LEFT"
     previousWristX = x
     previousWristTime = now
    } else if (elapsed > 800) {
     previousWristX = x
     previousWristTime = now
    }
   }
  }

  runOnUiThread {
   if(isFinishing || isDestroyed) return@runOnUiThread
   overlay.updateHands(points, sourceWidth, sourceHeight, rotationDegrees)
   overlay.magicEnabled = currentMode == "MAGIC"
   overlay.magicGesture = stableLabel
   overlay.invalidate()
   if (labels.isEmpty()) {
    if(currentMode == "GAME") {
     val secondsLeft = (45L - (SystemClock.uptimeMillis() - gameStartedAt) / 1000L).coerceAtLeast(0L)
     if(secondsLeft == 0L) gameActive = false
     result.text = if(gameActive) "SHOW: " + gameTargets[gameTargetIndex] else "TIME UP • SCORE $gameScore"
     status.text = if(gameActive) "GAME • SCORE $gameScore • " + secondsLeft + "s LEFT" else "ROUND COMPLETE • SCORE $gameScore"
    } else {
     result.text = "SHOW YOUR HAND"
     status.text = if(currentMode == "MAGIC") "MAGIC • SHOW A GESTURE" else "CAMERA LIVE • NO HAND DETECTED"
    }
   } else {
    val label = if(stableLabel.isNotEmpty()) stableLabel else "…"
    when(currentMode) {
     "SIGNS" -> {
      result.text = labels.joinToString("  +  ")
      status.text = "SIGN RECOGNITION • " + labels.size + " HAND(S)"
     }
     "GAME" -> {
      val secondsLeft = (45L - (SystemClock.uptimeMillis() - gameStartedAt) / 1000L).coerceAtLeast(0L)
      if(secondsLeft == 0L) gameActive = false
      if(gameActive && stableLabel.isNotEmpty() && stableLabel == gameTargets[gameTargetIndex] && stableLabel != lastAcceptedGameLabel) {
       gameScore++
       lastAcceptedGameLabel = stableLabel
       gameTargetIndex = (gameTargetIndex + 1) % gameTargets.size
      }
      if(stableLabel != gameTargets[gameTargetIndex]) lastAcceptedGameLabel = ""
      result.text = if(gameActive) "SHOW: " + gameTargets[gameTargetIndex] else "TIME UP • SCORE $gameScore"
      status.text = if(gameActive) "SCORE $gameScore • ${secondsLeft}s LEFT • DETECTED: $label" else "ROUND COMPLETE • SCORE $gameScore"
     }
     "SWIPE" -> {
      result.text = if(swipe.isNotEmpty()) swipe else label
      status.text = if(swipe.isNotEmpty()) "SWIPE DETECTED" else "MOVE YOUR HAND LEFT OR RIGHT"
     }
     "STUDIO" -> {
      if(stableLabel.isNotEmpty() && points.isNotEmpty()) studioPoses[stableLabel] = points[0].copyOf()
      result.text = if(stableLabel.isNotEmpty()) "SAVED: " + stableLabel else "HOLD A CLEAR POSE"
      status.text = "POSE LIBRARY • " + studioPoses.size + " SAVED IN THIS SESSION"
     }
     "MAGIC" -> {
      result.text = when(stableLabel) {
       "OPEN PALM" -> "✦ SHIELD ✦"
       "FIST" -> "✧ ENERGY ✧"
       "VICTORY" -> "✦ SPARKS ✦"
       "POINT" -> "✧ ARC BOLT ✧"
       "THREE" -> "✦ TRIPLE ORBIT ✦"
       "OK" -> "✧ PORTAL ✧"
       else -> label
      }
      status.text = "MAGIC ACTIVE • HOLD A GESTURE"
     }
     else -> {
      result.text = if(labels.size >= 2) labels.joinToString("  +  ") else "CUSTOM • " + label
      status.text = if(labels.size >= 2) "TWO-HAND COMBINATION • " + labels.size + " TRACKED"
                    else "CUSTOM MODE • SHOW ONE OR TWO HANDS"
     }
    }
   }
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

class HandOverlay(context: android.content.Context) : View(context) {
 var hands: List<FloatArray> = emptyList()
 private var sourceWidth = 0
 private var sourceHeight = 0
 var rotationDegrees = 0
 var mirrored = true
 @Volatile private var skeletonVisible: Boolean = true
 fun isSkeletonVisible(): Boolean = skeletonVisible
 fun setSkeletonVisible(visible: Boolean) {
  skeletonVisible = visible
  postInvalidateOnAnimation()
 }
 var magicEnabled = false
 var magicGesture = ""
 private val density = resources.displayMetrics.density
 private val shadow = Paint(3).apply { color=0x883A176B.toInt(); style=Paint.Style.STROKE; strokeWidth=8f*density; strokeCap=Paint.Cap.ROUND }
 private val bone = Paint(3).apply { style=Paint.Style.STROKE; strokeWidth=3.5f*density; strokeCap=Paint.Cap.ROUND }
 private val glow = Paint(3).apply { color=0xAA9B55F5.toInt() }
 private val joint = Paint(3).apply { color=Color.WHITE }
 private val ring = Paint(3).apply { color=0xCCDBB7FF.toInt(); style=Paint.Style.STROKE; strokeWidth=2f*density }
 private val trailPaint = Paint(3).apply { style=Paint.Style.STROKE; strokeCap=Paint.Cap.ROUND }
 private val fingertipTrails = Array(10) { mutableListOf<Pair<Float,Float>>() }
 private data class MagicOrb(var x: Float, var y: Float, var vx: Float = 0f, var vy: Float = 0f)
 private var leftOrb: MagicOrb? = null
 private var rightOrb: MagicOrb? = null
 private var mergedOrb: MagicOrb? = null
 private var mergeStartedAt = 0L
 private var lastOrbFrame = 0L
 private val orbOuter = Paint(3).apply { color=0xAA7B4DFF.toInt() }
 private val orbInner = Paint(3).apply { color=0xFFFFE6A6.toInt() }
 private val orbCore = Paint(3).apply { color=Color.WHITE }
 private val fingerColors = intArrayOf(
  0xFFFFC56E.toInt(), 0xFF61D8FF.toInt(), 0xFFB88CFF.toInt(),
  0xFFFF83B7.toInt(), 0xFF7BE7B0.toInt()
 )
 private val edges = arrayOf(
  intArrayOf(0,1,0),intArrayOf(1,2,0),intArrayOf(2,3,0),intArrayOf(3,4,0),
  intArrayOf(0,5,1),intArrayOf(5,6,1),intArrayOf(6,7,1),intArrayOf(7,8,1),
  intArrayOf(0,9,2),intArrayOf(9,10,2),intArrayOf(10,11,2),intArrayOf(11,12,2),
  intArrayOf(0,13,3),intArrayOf(13,14,3),intArrayOf(14,15,3),intArrayOf(15,16,3),
  intArrayOf(0,17,4),intArrayOf(17,18,4),intArrayOf(18,19,4),intArrayOf(19,20,4),
  intArrayOf(5,9,5),intArrayOf(9,13,5),intArrayOf(13,17,5),intArrayOf(5,17,5)
 )
 private fun drawOrb(canvas: Canvas, cx: Float, cy: Float, radius: Float, pulse: Float) {
  orbOuter.alpha = 100
  canvas.drawCircle(cx,cy,radius*(1.9f+pulse*0.25f),orbOuter)
  orbOuter.alpha = 210
  canvas.drawCircle(cx,cy,radius,orbOuter)
  canvas.drawCircle(cx,cy,radius*0.57f,orbInner)
  canvas.drawCircle(cx-radius*0.18f,cy-radius*0.2f,radius*0.18f,orbCore)
 }

 private fun drawTwoFingerOrbs(canvas: Canvas, handIndex: Int, ax: Float, ay: Float,
                               bx: Float, by: Float, palmWidth: Float) {
  if(handIndex != 0) return
  val now = SystemClock.uptimeMillis()
  val dt = if(lastOrbFrame == 0L) 0.016f else ((now-lastOrbFrame)/1000f).coerceIn(0.001f,0.05f)
  lastOrbFrame = now
  val radius = 10f*density
  val closeDistance = (palmWidth*0.38f).coerceIn(18f*density,48f*density)
  val distance = kotlin.math.hypot((ax-bx).toDouble(),(ay-by).toDouble()).toFloat()
  if(mergedOrb == null) {
   if(leftOrb == null) leftOrb = MagicOrb(ax,ay)
   if(rightOrb == null) rightOrb = MagicOrb(bx,by)
   leftOrb!!.x = leftOrb!!.x*0.28f + ax*0.72f
   leftOrb!!.y = leftOrb!!.y*0.28f + ay*0.72f
   rightOrb!!.x = rightOrb!!.x*0.28f + bx*0.72f
   rightOrb!!.y = rightOrb!!.y*0.28f + by*0.72f
   drawOrb(canvas,leftOrb!!.x,leftOrb!!.y,radius,kotlin.math.sin(now/130.0).toFloat())
   drawOrb(canvas,rightOrb!!.x,rightOrb!!.y,radius,kotlin.math.sin(now/150.0).toFloat())
   if(distance < closeDistance) {
    mergedOrb = MagicOrb((ax+bx)*0.5f,(ay+by)*0.5f)
    mergeStartedAt = now
    leftOrb = null
    rightOrb = null
   }
  } else {
   val orb = mergedOrb!!
   if(now-mergeStartedAt < 360L) {
    val t=((now-mergeStartedAt)/360f).coerceIn(0f,1f)
    orb.x=(ax+bx)*0.5f
    orb.y=(ay+by)*0.5f
    drawOrb(canvas,orb.x,orb.y,radius*(1f+t*1.25f),t)
    ring.alpha=230
    ring.strokeWidth=(2f+t*3f)*density
    canvas.drawCircle(orb.x,orb.y,radius*(2f+t*2.5f),ring)
   } else {
    if(orb.vy == 0f) { orb.vx=(width*0.5f-orb.x)*0.55f; orb.vy=-height*0.95f }
    orb.x += orb.vx*dt
    orb.y += orb.vy*dt
    drawOrb(canvas,orb.x,orb.y,radius*1.45f,0.5f)
    for(i in 1..5) {
     val fade=1f-i/6f
     orbOuter.alpha=(fade*110).toInt()
     canvas.drawCircle(orb.x-orb.vx*dt*i*2f,orb.y-orb.vy*dt*i*2f,radius*fade,orbOuter)
    }
    if(orb.y < -radius*4f) {
     mergedOrb=null
     leftOrb=MagicOrb(ax,ay)
     rightOrb=MagicOrb(bx,by)
    }
   }
  }
 }

 fun updateHands(next: List<FloatArray>, frameWidth: Int, frameHeight: Int, frameRotation: Int) {
  sourceWidth = frameWidth
  sourceHeight = frameHeight
  rotationDegrees = ((frameRotation % 360) + 360) % 360
  // Adaptive landmark smoothing: suppress tiny detector jitter but keep fast
  // hand movements responsive. Reset naturally when a hand disappears.
  hands = next.mapIndexed { index, incoming ->
   val old = hands.getOrNull(index)
   if(old != null && old.size == incoming.size) FloatArray(incoming.size) { i ->
    val delta = kotlin.math.abs(incoming[i] - old[i])
    val alpha = when {
     delta < 0.008f -> 0.24f
     delta < 0.035f -> 0.48f
     else -> 0.82f
    }
    old[i] + (incoming[i] - old[i]) * alpha
   } else incoming.copyOf()
  }
 }

 override fun onDraw(canvas: Canvas) {
  super.onDraw(canvas)
  val phase = (SystemClock.uptimeMillis()%1400L)/1400f
  // Match PreviewView FIT_CENTER letterboxing instead of applying an unrelated center crop.
  val viewAspect = if(height > 0) width.toFloat()/height else 1f
  val imageAspect = if(sourceHeight > 0) sourceWidth.toFloat()/sourceHeight else viewAspect
  val contentWidth: Float
  val contentHeight: Float
  val offsetX: Float
  val offsetY: Float
  if(imageAspect > viewAspect) {
   contentWidth = width.toFloat()
   contentHeight = contentWidth / imageAspect
   offsetX = 0f
   offsetY = (height-contentHeight)*0.5f
  } else {
   contentHeight = height.toFloat()
   contentWidth = contentHeight * imageAspect
   offsetX = (width-contentWidth)*0.5f
   offsetY = 0f
  }
  for((handIndex,hand) in hands.withIndex()) {
   // MediaPipe returns landmarks in the original, unrotated ImageProxy
   // coordinate system even when ImageProcessingOptions rotates inference.
   // Rotate normalized points into the same upright orientation as PreviewView.
   fun uprightPoint(i: Int): Pair<Float,Float> {
    val rawX = hand[i*3].coerceIn(0f,1f)
    val rawY = hand[i*3+1].coerceIn(0f,1f)
    return when(rotationDegrees) {
     90 -> (1f-rawY) to rawX
     180 -> (1f-rawX) to (1f-rawY)
     270 -> rawY to (1f-rawX)
     else -> rawX to rawY
    }
   }
   fun x(i:Int): Float {
    val point = uprightPoint(i)
    return offsetX + (if(mirrored) 1f-point.first else point.first)*contentWidth
   }
   fun y(i:Int): Float = offsetY + uprightPoint(i).second*contentHeight
   if(skeletonVisible) {
    for(edge in edges) {
     val a=edge[0]; val b=edge[1]; val group=edge[2]
     canvas.drawLine(x(a),y(a),x(b),y(b),shadow)
     bone.color = if(group==5) 0xFFE7D8FF.toInt() else fingerColors[group]
     canvas.drawLine(x(a),y(a),x(b),y(b),bone)
    }
    for(i in 0 until 21) {
     val radius = if(i==0 || i==5 || i==9 || i==13 || i==17) 6.5f*density else 4.8f*density
     canvas.drawCircle(x(i),y(i),radius*1.8f,glow)
     canvas.drawCircle(x(i),y(i),radius,joint)
    }
   }
   if(magicEnabled) {
    drawTwoFingerOrbs(canvas, handIndex, x(8), y(8), x(12), y(12),
      kotlin.math.hypot((x(5)-x(17)).toDouble(), (y(5)-y(17)).toDouble()).toFloat())
    // Persistent light trails make every fingertip feel connected to the live camera motion.
    val tipIds=intArrayOf(4,8,12,16,20)
    for((tipIndex,tip) in tipIds.withIndex()) {
     val history=fingertipTrails[(handIndex*5+tipIndex).coerceIn(0,9)]
     history.add(x(tip) to y(tip))
     while(history.size>11) history.removeAt(0)
     for(segment in 1 until history.size) {
      val fade=segment.toFloat()/history.size
      trailPaint.color=if(tipIndex%2==0) 0xFFFFC56E.toInt() else 0xFF75DFFF.toInt()
      trailPaint.alpha=(fade*210f).toInt()
      trailPaint.strokeWidth=(1.5f+fade*5f)*density
      val previous=history[segment-1]; val current=history[segment]
      canvas.drawLine(previous.first,previous.second,current.first,current.second,trailPaint)
     }
     glow.alpha=210
     canvas.drawCircle(x(tip),y(tip),(5f+2f*kotlin.math.sin(phase*Math.PI*2.0).toFloat())*density,glow)
    }
    val maxRadius=(48f+phase*76f)*density
    val centerX=(x(5)+x(9)+x(13)+x(17))*0.25f
    val centerY=(y(5)+y(9)+y(13)+y(17))*0.25f
    val spellRadius=maxRadius*1.35f
    ring.alpha=(225*(1f-phase*0.45f)).toInt().coerceIn(0,225)
    // Layered rotating spell-circle, segmented runes and a bright radial particle field.
    val spellBounds=android.graphics.RectF(centerX-spellRadius,centerY-spellRadius,centerX+spellRadius,centerY+spellRadius)
    for(layer in 0 until 3) {
     ring.strokeWidth=(if(layer==0) 3.2f else 1.4f)*density
     canvas.drawCircle(centerX,centerY,spellRadius*(1f-layer*0.19f),ring)
    }
    for(mark in 0 until 12) {
     val start=phase*360f+mark*30f
     canvas.drawArc(spellBounds,start,13f,false,ring)
     val angle=start*Math.PI/180.0
     val r=spellRadius*(0.82f+0.12f*(mark%2))
     val sx=centerX+kotlin.math.cos(angle).toFloat()*r
     val sy=centerY+kotlin.math.sin(angle).toFloat()*r
     canvas.drawCircle(sx,sy,(2.5f+1.5f*(mark%3))*density,glow)
    }
    for(particle in 0 until 24) {
     val angle=particle*Math.PI*2.0/24.0-phase*Math.PI*3.0
     val orbit=spellRadius*(0.58f+0.42f*((particle%5)/4f))
     val sx=centerX+kotlin.math.cos(angle).toFloat()*orbit
     val sy=centerY+kotlin.math.sin(angle).toFloat()*orbit
     canvas.drawCircle(sx,sy,(1.8f+2.2f*((particle%4)/3f))*density,glow)
    }
    when(magicGesture) {
     "OPEN PALM" -> {
      val cx=x(9); val cy=y(9)
      canvas.drawCircle(cx,cy,maxRadius*1.35f,ring)
      canvas.drawCircle(cx,cy,maxRadius,ring)
     }
     "FIST" -> {
      val cx=x(0); val cy=y(0)
      canvas.drawCircle(cx,cy,maxRadius,ring)
      canvas.drawCircle(cx,cy,maxRadius*0.55f,glow)
     }
     "VICTORY" -> for(tip in intArrayOf(8,12)) {
      canvas.drawCircle(x(tip),y(tip),maxRadius*0.42f,ring)
      canvas.drawCircle(x(tip),y(tip),maxRadius*0.18f,glow)
     }
     "POINT" -> {
      val sx=x(8); val sy=y(8)
      val ex=sx+(sx-x(5))*1.8f; val ey=sy+(sy-y(5))*1.8f
      canvas.drawLine(sx,sy,ex,ey,ring)
      canvas.drawCircle(ex,ey,8f*density,glow)
     }
     "THREE" -> for(tip in intArrayOf(8,12,16)) {
      canvas.drawCircle(x(tip),y(tip),maxRadius*0.34f,ring)
     }
     "OK" -> {
      val cx=(x(4)+x(8))*0.5f; val cy=(y(4)+y(8))*0.5f
      canvas.drawCircle(cx,cy,maxRadius,ring)
      canvas.drawCircle(cx,cy,maxRadius*0.72f,ring)
     }
     else -> {
      val cx=x(0); val cy=y(0)
      canvas.drawCircle(cx,cy,maxRadius,ring)
     }
    }
    for(k in 0 until 8) {
     val angle=(k*Math.PI/4.0)+(phase*Math.PI*2.0)
     val radius=maxRadius*(0.78f+0.18f*kotlin.math.sin(phase*Math.PI*2.0+k).toFloat())
     val px=x(0)+kotlin.math.cos(angle).toFloat()*radius
     val py=y(0)+kotlin.math.sin(angle).toFloat()*radius
     canvas.drawCircle(px,py,(2.5f+2f*(1f-phase))*density,glow)
    }
   }
  }
  if(magicEnabled && hands.isNotEmpty()) postInvalidateOnAnimation()
 }
}
