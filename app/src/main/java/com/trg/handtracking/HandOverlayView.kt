package com.trg.handtracking
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.util.AttributeSet
import android.view.View

class HandOverlayView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val line = Paint(3).apply { color = 0xFFB69CFF.toInt(); strokeWidth = 5f; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(3).apply { color = -1; style = Paint.Style.FILL }
    @Volatile private var hands: List<List<PointF>> = emptyList()
    private val chains = arrayOf(intArrayOf(0,1,2,3,4), intArrayOf(0,5,6,7,8), intArrayOf(5,9,10,11,12), intArrayOf(9,13,14,15,16), intArrayOf(13,17,18,19,20), intArrayOf(0,17))
    fun update(value: List<List<PointF>>) { hands = value; postInvalidate() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        hands.forEach { hand ->
            chains.forEach { chain -> for (i in 0 until chain.size - 1) {
                val a = hand[chain[i]]; val b = hand[chain[i + 1]]
                canvas.drawLine(a.x * width, a.y * height, b.x * width, b.y * height, line)
            } }
            hand.forEach { canvas.drawCircle(it.x * width, it.y * height, 7f, dot) }
        }
    }
}
