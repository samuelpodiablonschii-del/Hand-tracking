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
 private var gameType = 0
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
     val previousMode = currentMode
     currentMode = name
     if (name == "GAME") {
      gameType = if(previousMode == "GAME") (gameType + 1) % 3 else 0
      gameScore = 0
      gameTargetIndex = 0
      gameStartedAt = SystemClock.uptimeMillis()
      gameActive = true
      lastAcceptedGameLabel = ""
      result.text = if(gameType==1) "BOTH HANDS: " + gameTargets[gameTargetIndex] else "SHOW: " + gameTargets[gameTargetIndex]
      status.text = arrayOf("SPELL SPRINT","MIRROR MATCH","QUICK DRAW")[gameType] + " • SCORE 0"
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
     val secondsLeft = ((if(gameType==2) 30L else 45L) - (SystemClock.uptimeMillis() - gameStartedAt) / 1000L).coerceAtLeast(0L)
     if(secondsLeft == 0L) gameActive = false
     result.text = if(gameActive) (if(gameType==1) "BOTH HANDS: " else "SHOW: ") + gameTargets[gameTargetIndex] else "TIME UP • SCORE $gameScore"
     status.text = if(gameActive) arrayOf("SPELL SPRINT","MIRROR MATCH","QUICK DRAW")[gameType] + " • SCORE $gameScore • " + secondsLeft + "s LEFT" else "ROUND COMPLETE • SCORE $gameScore"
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
      val targetMatched = if(gameType==1) labels.size>=2 && labels[0]==gameTargets[gameTargetIndex] && labels[1]==gameTargets[gameTargetIndex]
                          else stableLabel==gameTargets[gameTargetIndex]
      if(gameActive && targetMatched && stableLabel.isNotEmpty() && stableLabel != lastAcceptedGameLabel) {
       gameScore++
       lastAcceptedGameLabel = stableLabel
       gameTargetIndex = (gameTargetIndex + 1) % gameTargets.size
      }
      if(!targetMatched) lastAcceptedGameLabel = ""
      result.text = if(gameActive) (if(gameType==1) "BOTH HANDS: " else "SHOW: ") + gameTargets[gameTargetIndex] else "TIME UP • SCORE $gameScore"
      status.text = if(gameActive) arrayOf("SPELL SPRINT","MIRROR MATCH","QUICK DRAW")[gameType] + " • SCORE $gameScore • ${secondsLeft}s LEFT • DETECTED: $label" else "ROUND COMPLETE • SCORE $gameScore"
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
       "OPEN PALM" -> "AEGIS SHIELD"
       "FIST" -> "PULSE CHARGE"
       "VICTORY" -> "TWIN ARC BLADES"
       "POINT" -> "FINGER BEAM - AIM"
       "THREE" -> "TRIDENT BURST"
       "OK" -> "BLACK HOLE - FLICK TO LAUNCH"
       else -> "SPELL READY"
      }
      status.text = "MAGIC - " + if(stableLabel=="OK") "PINCH + FLICK" else "GESTURE CASTING"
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


 private val blackHoleGlow = Paint(3).apply { color=0xAA8B55FF.toInt(); style=Paint.Style.STROKE; strokeWidth=5f*density }
 private val blackHoleDisk = Paint(3).apply { color=0xFFFF8AE8.toInt(); style=Paint.Style.STROKE; strokeWidth=3f*density }
 private val blackHoleCore = Paint(3).apply { color=Color.BLACK }
 private val beamPaint = Paint(3).apply { color=0xFF70E8FF.toInt(); style=Paint.Style.STROKE; strokeCap=Paint.Cap.ROUND }
 private val spellPaint = Paint(3).apply { color=0xFFB88CFF.toInt(); style=Paint.Style.STROKE; strokeWidth=3f*density }
 private var holeX=0f
 private var holeY=0f
 private var holeVX=0f
 private var holeVY=0f
 private var holeRadius=0f
 private var holeState=0
 private var holeLastX=0f
 private var holeLastY=0f
 private var holeLastTime=0L
 private var holeStateTime=0L

 private fun drawPointBeam(canvas: Canvas, px: (Int)->Float, py: (Int)->Float) {
  val sx=px(5); val sy=py(5); val tx=px(8); val ty=py(8)
  val dx=tx-sx; val dy=ty-sy
  val length=kotlin.math.hypot(dx.toDouble(),dy.toDouble()).toFloat().coerceAtLeast(1f)
  val ex=tx+dx/length*length*7f
  val ey=ty+dy/length*length*7f
  beamPaint.alpha=65; beamPaint.strokeWidth=20f*density
  canvas.drawLine(sx,sy,ex,ey,beamPaint)
  beamPaint.alpha=245; beamPaint.strokeWidth=5f*density
  canvas.drawLine(sx,sy,ex,ey,beamPaint)
  beamPaint.alpha=220; beamPaint.strokeWidth=1.5f*density
  canvas.drawLine(sx,sy,ex,ey,Paint(beamPaint).apply { color=Color.WHITE })
  canvas.drawCircle(ex,ey,8f*density,beamPaint)
 }

 private fun drawBlackHole(canvas: Canvas, ax: Float, ay: Float, bx: Float, by: Float) {
  val now=SystemClock.uptimeMillis()
  val dt=if(holeLastTime==0L) 0.016f else ((now-holeLastTime)/1000f).coerceIn(0.001f,0.05f)
  val cx=(ax+bx)*0.5f
  val cy=(ay+by)*0.5f
  val ok=magicGesture=="OK"
  if(ok && holeState!=2 && holeState!=3) {
   if(holeState==0) { holeState=1; holeStateTime=now; holeRadius=8f*density; holeLastX=cx; holeLastY=cy }
   val speed=kotlin.math.hypot((cx-holeLastX).toDouble(),(cy-holeLastY).toDouble()).toFloat()/dt
   holeX=cx; holeY=cy
   holeRadius=(holeRadius+dt*22f*density).coerceAtMost(34f*density)
   if(speed>850f*density && now-holeStateTime>180L) {
    val dx=cx-holeLastX
    val dy=cy-holeLastY
    val magnitude=kotlin.math.hypot(dx.toDouble(),dy.toDouble()).toFloat().coerceAtLeast(1f)
    holeVX=dx/magnitude*1050f*density
    holeVY=dy/magnitude*1050f*density
    holeState=2
    holeStateTime=now
   }
   holeLastX=cx; holeLastY=cy
  } else if(holeState==1 && !ok && now-holeStateTime>650L) { holeState=0 }
  when(holeState) {
   1 -> {
    val pulse=1f+0.08f*kotlin.math.sin(now/75.0).toFloat()
    blackHoleGlow.alpha=220
    canvas.drawCircle(holeX,holeY,holeRadius*2.15f*pulse,blackHoleGlow)
    blackHoleDisk.alpha=235
    canvas.drawOval(holeX-holeRadius*1.9f,holeY-holeRadius*0.55f,holeX+holeRadius*1.9f,holeY+holeRadius*0.55f,blackHoleDisk)
    canvas.drawCircle(holeX,holeY,holeRadius,blackHoleCore)
    canvas.drawCircle(holeX,holeY,holeRadius*0.48f,blackHoleCore)
   }
   2 -> {
    holeX+=holeVX*dt; holeY+=holeVY*dt
    holeVX*=0.995f; holeVY*=0.995f
    blackHoleGlow.alpha=210
    canvas.drawCircle(holeX,holeY,holeRadius*2.2f,blackHoleGlow)
    blackHoleDisk.alpha=245
    canvas.drawOval(holeX-holeRadius*2f,holeY-holeRadius*0.55f,holeX+holeRadius*2f,holeY+holeRadius*0.55f,blackHoleDisk)
    canvas.drawCircle(holeX,holeY,holeRadius,blackHoleCore)
    if(holeX < -holeRadius*3 || holeX > width+holeRadius*3 || holeY < -holeRadius*3 || holeY > height+holeRadius*3 || now-holeStateTime>1800L) {
     holeState=3; holeStateTime=now
    }
   }
   3 -> {
    val t=((now-holeStateTime)/520f).coerceIn(0f,1f)
    spellPaint.alpha=((1f-t)*240).toInt()
    spellPaint.strokeWidth=(7f*(1f-t)+1f)*density
    canvas.drawCircle(holeX,holeY,holeRadius*(1f+t*8f),spellPaint)
    canvas.drawCircle(holeX,holeY,holeRadius*(0.6f+t*5.2f),blackHoleDisk)
    if(t>=1f) holeState=0
   }
  }
  holeLastTime=now
 }

 private fun drawMagicSpell(canvas: Canvas, px: (Int)->Float, py: (Int)->Float) {
  val now=SystemClock.uptimeMillis()
  if(holeState==2 || holeState==3) return
  when(magicGesture) {
   "POINT" -> drawPointBeam(canvas,px,py)
   "OK" -> drawBlackHole(canvas,px(4),py(4),px(8),py(8))
   "OPEN PALM" -> {
    val cx=px(9); val cy=py(9)
    spellPaint.alpha=220; spellPaint.strokeWidth=5f*density
    canvas.drawCircle(cx,cy,76f*density,spellPaint)
    canvas.drawCircle(cx,cy,61f*density,spellPaint)
    canvas.drawArc(cx-91f*density,cy-91f*density,cx+91f*density,cy+91f*density,(now%360L).toFloat(),110f,false,spellPaint)
   }
   "FIST" -> {
    val cx=px(0); val cy=py(0); val pulse=(now%900L)/900f
    spellPaint.alpha=220; spellPaint.strokeWidth=5f*density
    canvas.drawCircle(cx,cy,(24f+pulse*75f)*density,spellPaint)
    canvas.drawCircle(cx,cy,(12f+pulse*42f)*density,blackHoleDisk)
   }
   "VICTORY" -> for(tip in intArrayOf(8,12)) {
    val ex=px(tip); val ey=py(tip)
    spellPaint.alpha=230; spellPaint.strokeWidth=5f*density
    canvas.drawLine(ex,ey,ex+(ex-px(0))*2.2f,ey+(ey-py(0))*2.2f,spellPaint)
    canvas.drawCircle(ex,ey,10f*density,blackHoleDisk)
   }
   "THREE" -> {
    spellPaint.alpha=235; spellPaint.strokeWidth=4f*density
    for(tip in intArrayOf(8,12,16)) {
     canvas.drawCircle(px(tip),py(tip),19f*density,spellPaint)
     canvas.drawLine(px(tip),py(tip),px(tip)+(px(tip)-px(0))*1.6f,py(tip)+(py(tip)-py(0))*1.6f,spellPaint)
    }
   }
   else -> if(holeState==1 && now-holeStateTime>900L) holeState=0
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
    drawMagicSpell(canvas,{ i -> x(i) },{ i -> y(i) })
   }
  }
  if(magicEnabled && (holeState==2 || holeState==3)) drawBlackHole(canvas,holeX,holeY,holeX,holeY)
  if(magicEnabled && (hands.isNotEmpty() || holeState==2 || holeState==3)) postInvalidateOnAnimation()
 }
}
