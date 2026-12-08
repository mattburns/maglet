package io.github.mattburns.maglet

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import io.github.mattburns.maglet.core.Drawing
import io.github.mattburns.maglet.core.InkPoint
import io.github.mattburns.maglet.core.Slate
import kotlin.math.max
import kotlin.math.min

/** Turns stored strokes back into black ink, at any size. */
object Ink {
    const val COLOR = 0xFF15100C.toInt()

    fun paint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /**
     * Draws [drawing] with one slate unit equal to [scale] pixels, offset by
     * ([dx], [dy]). Only the points numbered [from] until [to] (counted across
     * all strokes) are drawn, which is how a replay adds a little each frame.
     */
    fun draw(
        canvas: Canvas, drawing: Drawing, scale: Float, dx: Float, dy: Float, paint: Paint,
        from: Int = 0, to: Int = Int.MAX_VALUE, minWidth: Float = 0f,
    ) {
        var index = 0
        for (stroke in drawing.strokes) {
            val pts = stroke.points
            if (index + pts.size <= from) { index += pts.size; continue }
            if (index >= to) return
            segment(canvas, pts, scale, dx, dy, paint, max(0, from - index), min(pts.size, to - index), minWidth)
            index += pts.size
        }
    }

    /** Draws the points of one stroke numbered [from] until [to]. */
    fun segment(
        canvas: Canvas, pts: List<InkPoint>, scale: Float, dx: Float, dy: Float, paint: Paint,
        from: Int = 0, to: Int = pts.size, minWidth: Float = 0f,
    ) {
        for (i in from until to) {
            val p = pts[i]
            if (i == 0) {
                paint.strokeWidth = max(minWidth, Slate.inkWidth(p.pressure) * scale)
                canvas.drawPoint(p.x * scale + dx, p.y * scale + dy, paint)
            } else {
                val q = pts[i - 1]
                paint.strokeWidth = max(minWidth, Slate.inkWidth((p.pressure + q.pressure) / 2) * scale)
                canvas.drawLine(q.x * scale + dx, q.y * scale + dy, p.x * scale + dx, p.y * scale + dy, paint)
            }
        }
    }

    /** Draws a drawing (usually a handwritten name) as large as fits inside [box]. */
    fun drawFitted(
        canvas: Canvas, drawing: Drawing, box: RectF, paint: Paint,
        minWidth: Float = 0f, maxScale: Float = Float.MAX_VALUE, alignLeft: Boolean = false,
    ) {
        val b = drawing.bounds() ?: return
        val pad = Slate.MAX_WIDTH
        val bw = max(b.width, 0.02f) + pad * 2
        val bh = max(b.height, 0.02f) + pad * 2
        val scale = min(min(box.width() / bw, box.height() / bh), maxScale)
        val dx = if (alignLeft) box.left - (b.left - pad) * scale else box.centerX() - (b.left + b.right) / 2 * scale
        val dy = box.centerY() - (b.top + b.bottom) / 2 * scale
        draw(canvas, drawing, scale, dx, dy, paint, minWidth = minWidth)
    }
}
