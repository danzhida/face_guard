package com.faceguard.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.faceguard.ipc.FaceBox
import kotlin.math.min

/** 一个检测框的标签：姓名 + 分数 + 是否命中库。 */
data class FaceLabel(val name: String, val score: Float, val matched: Boolean)

/**
 * 在预览上层画检测框：四角括号 + 圆角细边，上方是圆角标签胶囊。
 * 命中库 = 薄荷绿，陌生人 = 琥珀橙，假体 = 红。
 */
class FaceOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : View(context, attrs, defStyle) {

    private var faces: List<FaceBox> = emptyList()
    private var frameW = 640
    private var frameH = 480

    /** 前置摄像头预览是镜像的，框也要镜像。 */
    var mirror = true

    var labels: List<FaceLabel> = emptyList()

    private val thinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        alpha = 150
    }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 38f
        color = Color.parseColor("#06201C")
        isFakeBoldText = true
    }
    private val scorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 34f
        color = Color.parseColor("#06201C")
    }
    private val path = Path()
    private val rect = RectF()

    fun setFaces(newFaces: List<FaceBox>, width: Int, height: Int) {
        faces = newFaces
        if (width > 0 && height > 0) {
            frameW = width
            frameH = height
        }
        invalidate()
    }

    fun clear() {
        faces = emptyList()
        labels = emptyList()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (faces.isEmpty() || frameW <= 0 || frameH <= 0) return

        // 与 PreviewView 的 FIT_CENTER 保持一致
        val scale = min(width.toFloat() / frameW, height.toFloat() / frameH)
        val dx = (width - frameW * scale) / 2f
        val dy = (height - frameH * scale) / 2f

        for ((idx, f) in faces.withIndex()) {
            var left = f.left * scale + dx
            var right = f.right * scale + dx
            val top = f.top * scale + dy
            val bottom = f.bottom * scale + dy
            if (mirror) {
                val w = width.toFloat()
                val l2 = w - right
                right = w - left
                left = l2
            }
            val label = labels.getOrNull(idx)
            val color = when {
                label == null -> if (f.realScore >= 0.5f) GREEN else RED
                !label.matched && label.name.startsWith("FAKE") -> RED
                label.matched -> GREEN
                else -> ORANGE
            }
            drawFrame(canvas, left, top, right, bottom, color)
            if (label != null) drawPill(canvas, left, top, color, label)
        }
    }

    private fun drawFrame(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        val w = (r - l).coerceAtLeast(1f)
        val h = (b - t).coerceAtLeast(1f)
        val inset = min(w, h) * 0.02f + 3f
        val radius = min(w, h) * 0.10f

        thinPaint.color = color
        rect.set(l + inset, t + inset, r - inset, b - inset)
        canvas.drawRoundRect(rect, radius, radius, thinPaint)

        val len = min(min(w, h) * 0.22f, 84f)
        val pivot = radius.coerceAtLeast(1f)
        bracketPaint.color = color
        path.reset()
        // 左上
        path.moveTo(l, t + len); path.lineTo(l, t + pivot)
        path.quadTo(l, t, l + pivot, t); path.lineTo(l + len, t)
        // 右上
        path.moveTo(r - len, t); path.lineTo(r - pivot, t)
        path.quadTo(r, t, r, t + pivot); path.lineTo(r, t + len)
        // 右下
        path.moveTo(r, b - len); path.lineTo(r, b - pivot)
        path.quadTo(r, b, r - pivot, b); path.lineTo(r - len, b)
        // 左下
        path.moveTo(l + len, b); path.lineTo(l + pivot, b)
        path.quadTo(l, b, l, b - pivot); path.lineTo(l, b - len)
        canvas.drawPath(path, bracketPaint)
    }

    private fun drawPill(canvas: Canvas, l: Float, t: Float, color: Int, label: FaceLabel) {
        val nameW = namePaint.measureText(label.name)
        val scoreText = "%.2f".format(label.score)
        val scoreW = scorePaint.measureText(scoreText)
        val pad = 18f
        val gap = 16f
        val pillH = 58f
        val pillW = pad * 2 + nameW + gap + scoreW
        val pillTop = (t - pillH - 8f).coerceAtLeast(2f)
        val dark = color != RED
        namePaint.color = if (dark) Color.parseColor("#06201C") else Color.WHITE
        scorePaint.color = if (dark) Color.parseColor("#0B2A24") else Color.WHITE

        pillPaint.color = color
        rect.set(l, pillTop, l + pillW, pillTop + pillH)
        canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, pillPaint)
        val baseline = pillTop + pillH * 0.70f
        canvas.drawText(label.name, l + pad, baseline, namePaint)
        canvas.drawText(scoreText, l + pad + nameW + gap, baseline, scorePaint)
    }

    companion object {
        private val GREEN = Color.parseColor("#3DDC84")
        private val ORANGE = Color.parseColor("#FFB74D")
        private val RED = Color.parseColor("#FF5252")
    }
}
