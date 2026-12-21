package com.trg.handtracking
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private lateinit var preview: PreviewView
    private lateinit var overlay: HandOverlayView
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var tracker: HandTracker
    private var mode = GestureMode.STUDIO

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startTracking() else status.text = "Camera permission is needed for hand tracking."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startTracking()
        else permission.launch(Manifest.permission.CAMERA)
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 16, 16, 12); setBackgroundColor(0xFF10131C.toInt()) }
        root.addView(TextView(this).apply { text = "HAND TRACKING"; textSize = 23f; letterSpacing = .12f; setTextColor(Color.WHITE) })
        root.addView(TextView(this).apply { text = "Live vision · two-hand tracking"; textSize = 13f; setTextColor(0xFFB6B8C5.toInt()); setPadding(0, 4, 0, 12) })
        val frame = FrameLayout(this)
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        overlay = HandOverlayView(this)
        frame.addView(preview, FrameLayout.LayoutParams(-1, -1))
        frame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        status = TextView(this).apply { text = "Waiting for camera…"; textSize = 13f; setTextColor(0xFFC9C6D8.toInt()); setPadding(2, 12, 2, 4) }
        root.addView(status)
        details = TextView(this).apply { text = "No hands detected"; textSize = 16f; setTextColor(Color.WHITE); setPadding(2, 4, 2, 12) }
        root.addView(details)
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        GestureMode.values().forEach { item ->
            val button = Button(this).apply {
                text = item.title; isAllCaps = false; setTextColor(Color.WHITE); tag = item.name
                setOnClickListener { mode = item; details.text = item.description; refreshButtons(row) }
            }
            row.addView(button, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 6 })
        }
        scroll.addView(row); root.addView(scroll); setContentView(root); refreshButtons(row)
    }

    private fun refreshButtons(row: LinearLayout) {
        for (i in 0 until row.childCount) {
            val button = row.getChildAt(i) as Button
            button.setBackgroundColor(if (button.tag == mode.name) 0xFF7654C8.toInt() else 0xFF292D3B.toInt())
        }
    }

    private fun startTracking() {
        tracker = HandTracker(this, { hands, labels ->
            runOnUiThread {
                overlay.update(hands)
                details.text = if (labels.isEmpty()) "No hands detected" else labels.mapIndexed { i, value -> "Hand " + (i + 1) + ": " + value }.joinToString("     ")
                if (mode == GestureMode.STUDIO) status.text = "Tracking " + hands.size + " hand(s) · 21 landmarks each"
            }
        }, { message -> runOnUiThread { status.text = message } })
        tracker.start(this, preview)
    }

    override fun onDestroy() { if (::tracker.isInitialized) tracker.stop(); super.onDestroy() }
}
