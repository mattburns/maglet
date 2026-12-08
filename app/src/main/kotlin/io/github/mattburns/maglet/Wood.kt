package io.github.mattburns.maglet

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import io.github.mattburns.maglet.core.Slate
import java.util.Random
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Carves the slate: a dark, rough wooden frame with a hand-cut outline (and a
 * notch on its right edge) around a sheet of cream parchment. Everything is
 * drawn in code at the screen's own resolution, so it is as sharp on a Tab S9
 * as on a phone. The same seed is used every time, so it is always the same
 * piece of wood.
 */
object Wood {
    const val PARCHMENT = 0xFFEFE3C2.toInt()

    class Layout(
        val width: Int,
        val height: Int,
        /** Where the ink goes. Always [Slate.ASPECT] wide for its height. */
        val parchment: RectF,
        val outline: Path,
        val parchmentEdge: Path,
        /** The carved eye that opens the history. */
        val eye: PointF,
        val eyeRadius: Float,
    ) {
        /** Pixels per slate unit. */
        val scale: Float get() = parchment.height()
    }

    fun layout(width: Int, height: Int, density: Float): Layout {
        val w = width.toFloat()
        val h = height.toFloat()
        val band = min(max(h * 0.085f, 40f * density), h * 0.2f)
        val ph = min(h - band * 2, (w - band * 2) / Slate.ASPECT)
        val pw = ph * Slate.ASPECT
        val parchment = RectF((w - pw) / 2, (h - ph) / 2, (w + pw) / 2, (h + ph) / 2)
        val side = w - parchment.right
        val eyeRadius = min(side, band * 1.6f) * 0.24f
        val eye = PointF(parchment.right + side * 0.5f - h * 0.006f, parchment.top + ph * 0.15f)
        return Layout(width, height, parchment, outline(w, h), parchmentEdge(parchment), eye, eyeRadius)
    }

    /** The hand-cut outer edge: straight-ish knife cuts, uneven corners, and the notch. */
    private fun outline(w: Float, h: Float): Path {
        val rnd = Random(11)
        val margin = h * 0.004f
        val wobble = h * 0.016f
        fun inset() = margin + rnd.nextFloat() * wobble
        fun step() = h * (0.07f + rnd.nextFloat() * 0.10f)
        val cut = FloatArray(4) { h * (0.03f + rnd.nextFloat() * 0.035f) } // TL, TR, BR, BL
        val pts = ArrayList<PointF>()

        var x = cut[0]
        while (x < w - cut[1]) { pts += PointF(x, inset()); x += step() }
        pts += PointF(w - cut[1], inset())

        // Right edge, with the notch: a bite taken out a little below the middle.
        val notchTop = h * 0.55f
        val notchDeep = h * 0.034f
        var y = cut[1]
        while (y < notchTop - h * 0.03f) { pts += PointF(w - inset(), y); y += step() }
        pts += PointF(w - inset(), notchTop)
        pts += PointF(w - margin - notchDeep, notchTop + h * 0.014f)
        pts += PointF(w - margin - notchDeep * 1.12f, notchTop + h * 0.05f)
        pts += PointF(w - margin - notchDeep * 0.55f, notchTop + h * 0.074f)
        pts += PointF(w - inset(), notchTop + h * 0.082f)
        y = notchTop + h * 0.14f
        while (y < h - cut[2]) { pts += PointF(w - inset(), y); y += step() }
        pts += PointF(w - inset(), h - cut[2])

        x = w - cut[2]
        while (x > cut[3]) { pts += PointF(x, h - inset()); x -= step() }
        pts += PointF(cut[3], h - inset())

        y = h - cut[3]
        while (y > cut[0]) { pts += PointF(inset(), y); y -= step() }
        pts += PointF(inset(), cut[0])

        return Path().apply {
            moveTo(pts[0].x, pts[0].y)
            for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
            close()
        }
    }

    /** The parchment is hand-cut too: its edges wander by a hair. */
    private fun parchmentEdge(r: RectF): Path {
        val rnd = Random(5)
        val wobble = r.height() * 0.005f
        fun j() = (rnd.nextFloat() - 0.5f) * 2 * wobble
        val pts = ArrayList<PointF>()
        val n = 9
        for (i in 0 until n) pts += PointF(r.left + r.width() * i / n, r.top + j())
        for (i in 0 until n) pts += PointF(r.right + j(), r.top + r.height() * i / n)
        for (i in 0 until n) pts += PointF(r.right - r.width() * i / n, r.bottom + j())
        for (i in 0 until n) pts += PointF(r.left + j(), r.bottom - r.height() * i / n)
        return Path().apply {
            moveTo(pts[0].x, pts[0].y)
            for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
            close()
        }
    }

    /** An eye, for "everyone can see": the carved symbol that opens the history. */
    fun eyePath(c: PointF, r: Float): Path = Path().apply {
        moveTo(c.x - r, c.y)
        quadTo(c.x, c.y - r * 1.05f, c.x + r, c.y)
        quadTo(c.x, c.y + r * 1.05f, c.x - r, c.y)
        close()
        addCircle(c.x, c.y, r * 0.27f, Path.Direction.CW)
        moveTo(c.x, c.y - r * 0.72f); lineTo(c.x, c.y - r * 1.12f)
        moveTo(c.x - r * 0.52f, c.y - r * 0.56f); lineTo(c.x - r * 0.74f, c.y - r * 0.92f)
        moveTo(c.x + r * 0.52f, c.y - r * 0.56f); lineTo(c.x + r * 0.74f, c.y - r * 0.92f)
    }

    fun paint(l: Layout, density: Float): Bitmap {
        val w = l.width.toFloat()
        val h = l.height.toFloat()
        val bitmap = Bitmap.createBitmap(l.width, l.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        c.drawColor(0xFF000000.toInt())
        val rnd = Random(3)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val soften = CornerPathEffect(h * 0.007f)

        // ---- the wood --------------------------------------------------------
        c.save()
        c.clipPath(l.outline)
        p.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(0xFF4A2E1B.toInt(), 0xFF3A2315.toInt(), 0xFF2C1A0F.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null

        // Broad darker and lighter bands, like the figure in a plank.
        p.style = Paint.Style.STROKE
        p.maskFilter = BlurMaskFilter(h * 0.02f, BlurMaskFilter.Blur.NORMAL)
        repeat(26) {
            val y = rnd.nextFloat() * h
            p.color = if (rnd.nextBoolean()) 0x30140A05 else 0x265C3A20
            p.strokeWidth = h * (0.01f + rnd.nextFloat() * 0.04f)
            c.drawPath(grainLine(rnd, -w * 0.1f, y, w * 1.2f, h * 0.02f), p)
        }
        p.maskFilter = null

        // Fine grain running along the plank.
        repeat(420) {
            val y = rnd.nextFloat() * h
            val x = rnd.nextFloat() * w * 1.1f - w * 0.2f
            p.color = if (rnd.nextInt(3) == 0) 0x337A5030 else 0x4A160B05
            p.strokeWidth = density * (0.5f + rnd.nextFloat() * 1.6f)
            c.drawPath(grainLine(rnd, x, y, w * (0.15f + rnd.nextFloat() * 0.6f), h * 0.008f), p)
        }

        // Chisel marks: short gouges, each with a dark cut and a lit lip.
        p.strokeCap = Paint.Cap.ROUND
        repeat((w * h / (density * density) / 1500).toInt().coerceIn(200, 1400)) {
            val x = rnd.nextFloat() * w
            val y = rnd.nextFloat() * h
            val len = h * (0.012f + rnd.nextFloat() * 0.04f)
            val angle = (rnd.nextFloat() - 0.5f) * 0.9f
            val ex = x + cos(angle) * len
            val ey = y + sin(angle) * len
            val wide = density * (1.2f + rnd.nextFloat() * 2.4f)
            p.strokeWidth = wide
            p.color = 0x70120904
            c.drawLine(x, y, ex, ey, p)
            p.strokeWidth = wide * 0.45f
            p.color = 0x48A0744A
            c.drawLine(x, y + wide * 0.7f, ex, ey + wide * 0.7f, p)
        }
        p.strokeCap = Paint.Cap.BUTT

        // The cut edge falls away into shadow, with a lit rim on the top-left.
        p.pathEffect = soften
        p.color = 0xC0000000.toInt()
        p.strokeWidth = h * 0.05f
        p.maskFilter = BlurMaskFilter(h * 0.022f, BlurMaskFilter.Blur.NORMAL)
        c.drawPath(l.outline, p)
        p.maskFilter = BlurMaskFilter(density * 1.2f, BlurMaskFilter.Blur.NORMAL)
        p.color = 0x70B58B5E
        p.strokeWidth = density * 2.2f
        c.save(); c.translate(density * 1.6f, density * 1.6f); c.drawPath(l.outline, p); c.restore()
        p.maskFilter = null

        c.restore()

        // ---- the recess the parchment sits in ---------------------------------
        p.style = Paint.Style.STROKE
        p.pathEffect = null
        p.color = 0xE0000000.toInt()
        p.strokeWidth = h * 0.02f
        p.maskFilter = BlurMaskFilter(h * 0.009f, BlurMaskFilter.Blur.NORMAL)
        c.drawPath(l.parchmentEdge, p)
        p.maskFilter = null

        // ---- the parchment ----------------------------------------------------
        val r = l.parchment
        c.save()
        c.clipPath(l.parchmentEdge)
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(
            r.centerX(), r.centerY(), r.width() * 0.62f,
            intArrayOf(0xFFF4EACB.toInt(), PARCHMENT, 0xFFDCCB9D.toInt()), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(r.left - h * 0.02f, r.top - h * 0.02f, r.right + h * 0.02f, r.bottom + h * 0.02f, p)
        p.shader = null

        // Age: soft stains and a scatter of fibres.
        p.maskFilter = BlurMaskFilter(h * 0.03f, BlurMaskFilter.Blur.NORMAL)
        repeat(46) {
            p.color = if (rnd.nextInt(4) == 0) 0x12FFF8E0 else 0x109C7A3C
            c.drawCircle(r.left + rnd.nextFloat() * r.width(), r.top + rnd.nextFloat() * r.height(), h * (0.02f + rnd.nextFloat() * 0.11f), p)
        }
        p.maskFilter = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = density * 0.7f
        repeat(500) {
            val x = r.left + rnd.nextFloat() * r.width()
            val y = r.top + rnd.nextFloat() * r.height()
            val a = rnd.nextFloat() * 6.283f
            val len = h * (0.003f + rnd.nextFloat() * 0.012f)
            p.color = if (rnd.nextBoolean()) 0x207A5C2E else 0x26FFFDF0
            c.drawLine(x, y, x + cos(a) * len, y + sin(a) * len, p)
        }

        // Browned edges, and the frame's shadow falling across the top-left.
        p.color = 0x558A6630
        p.strokeWidth = h * 0.05f
        p.maskFilter = BlurMaskFilter(h * 0.028f, BlurMaskFilter.Blur.NORMAL)
        c.drawPath(l.parchmentEdge, p)
        p.color = 0x70000000
        p.strokeWidth = h * 0.012f
        p.maskFilter = BlurMaskFilter(h * 0.007f, BlurMaskFilter.Blur.NORMAL)
        c.save(); c.translate(h * 0.004f, h * 0.005f); c.drawPath(l.parchmentEdge, p); c.restore()
        p.maskFilter = null

        c.restore()

        // ---- the carved eye ---------------------------------------------------
        val eye = eyePath(l.eye, l.eyeRadius)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.pathEffect = null
        p.strokeWidth = l.eyeRadius * 0.15f
        p.color = 0x66B58B5E
        c.save(); c.translate(density * 1.3f, density * 1.5f); c.drawPath(eye, p); c.restore()
        p.color = 0xF00D0603.toInt()
        c.drawPath(eye, p)

        return bitmap
    }

    private fun grainLine(rnd: Random, x: Float, y: Float, length: Float, sway: Float): Path = Path().apply {
        moveTo(x, y)
        val pieces = 4
        var cx = x
        var cy = y
        repeat(pieces) {
            val nx = cx + length / pieces
            val ny = y + (rnd.nextFloat() - 0.5f) * 2 * sway
            quadTo((cx + nx) / 2, cy + (rnd.nextFloat() - 0.5f) * 2 * sway, nx, ny)
            cx = nx; cy = ny
        }
    }
}
