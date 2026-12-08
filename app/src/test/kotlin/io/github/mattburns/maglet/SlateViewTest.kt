package io.github.mattburns.maglet

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import io.github.mattburns.maglet.core.Drawing
import io.github.mattburns.maglet.core.Identity
import io.github.mattburns.maglet.core.Message
import io.github.mattburns.maglet.core.Slate
import io.github.mattburns.maglet.core.Stroke
import io.github.mattburns.maglet.core.StrokeBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin

/**
 * Drives the real [SlateView] with real touch events and real drawing code, on
 * the build machine. It cannot stand in for a tablet (no S Pen, no network, no
 * sound), but it proves the flow: name, choose, draw, three taps to send, five
 * to wipe, an arrival that waits for work in progress, and the public history.
 *
 * Each step is also saved as a picture under app/build/previews.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SlateViewTest {

    private class FakeHost : SlateHost {
        override var identity: Identity? = null
        var peerList: List<Identity> = emptyList()
        val sent = ArrayList<Message>()
        val waiting = ArrayList<Message>()
        var steps = ArrayList<SetupStep>()
        var begun = ArrayList<SetupStep>()
        override fun keepName(name: Drawing) { identity = Identity(UUID.randomUUID().toString(), name) }
        override fun peers() = peerList
        override fun history(): List<Message> = sent.sortedByDescending { it.sentAt }
        override fun send(to: Identity, drawing: Drawing) {
            sent += Message(UUID.randomUUID().toString(), identity!!, to, System.currentTimeMillis() + sent.size, drawing)
        }
        override fun unseen(): List<Message> = waiting.toList()
        override fun markSeen(id: String) { waiting.removeAll { it.id == id } }
        override fun nextSetupStep(): SetupStep? = steps.firstOrNull()
        override fun beginSetupStep(step: SetupStep) { begun += step; steps.remove(step) }
    }

    private val host = FakeHost()
    private lateinit var view: SlateView
    private var width = 2560
    private var height = 1600

    @Before fun quiet() { File(previewDir).mkdirs() }

    private val previewDir: String get() = System.getProperty("maglet.previewDir") ?: "build/previews"

    private fun open(w: Int = 2560, h: Int = 1600) {
        width = w; height = h
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        view = SlateView(activity, host)
        activity.setContentView(view) // attached, so its timers run
        pass(0)
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun snap(name: String): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        pass(0)
        File(previewDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bitmap
    }

    private fun touch(action: Int, x: Float, y: Float, tool: Int = MotionEvent.TOOL_TYPE_FINGER, pressure: Float = 1f, downTime: Long = SystemClock.uptimeMillis()) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; this.pressure = pressure })
        val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        view.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun tap(x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, x, y, downTime = t)
        pass(40)
        touch(MotionEvent.ACTION_UP, x, y, downTime = t)
    }

    /** Taps the wood at the top of the frame, quickly, then waits for the pause. */
    private fun tapFrame(times: Int) {
        repeat(times) { tap(width * 0.3f + it * 20, 12f); pass(150) }
        pass(700)
    }

    private val p get() = view.debugLayout!!.parchment
    private val unit get() = view.debugLayout!!.scale

    /** Draws a line with the pen across real touch events, pressing harder as it goes. */
    private fun penLine(points: List<Pair<Float, Float>>, tool: Int = MotionEvent.TOOL_TYPE_STYLUS) {
        val t = SystemClock.uptimeMillis()
        points.forEachIndexed { i, (sx, sy) ->
            val x = p.left + sx * unit
            val y = p.top + sy * unit
            val action = if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE
            touch(action, x, y, tool, pressure = 0.15f + 0.8f * i / points.size, downTime = t)
            pass(8)
        }
        val (lx, ly) = points.last()
        touch(MotionEvent.ACTION_UP, p.left + lx * unit, p.top + ly * unit, tool, downTime = t)
    }

    private fun spiral(cx: Float, cy: Float, r: Float, turns: Float = 3f) =
        (0..160).map { val a = it / 160f * turns * 6.283f; Pair(cx + cos(a) * r * it / 160f, cy + sin(a) * r * it / 160f) }

    private fun wave(x0: Float, y: Float, length: Float, bumps: Int, tall: Float) =
        (0..120).map { val t = it / 120f; Pair(x0 + t * length, y + sin(t * bumps * 3.1416f) * tall * (0.6f + 0.4f * cos(t * 7))) }

    /** Something that looks vaguely like a signature. */
    private fun scrawl(seed: Int): Drawing {
        val strokes = ArrayList<Stroke>()
        fun line(pts: List<Pair<Float, Float>>) {
            val b = StrokeBuilder()
            pts.forEachIndexed { i, (x, y) -> b.add(x, y, 0.3f + 0.5f * sin(i * 0.2f + seed).let { it * it }, i * 8) }
            strokes += b.build()
        }
        line(wave(0.3f, 0.45f, 0.5f + seed * 0.08f, 5 + seed, 0.09f))
        line(spiral(0.25f, 0.4f, 0.07f, 1.5f))
        if (seed % 2 == 0) line(listOf(Pair(0.3f, 0.6f), Pair(0.9f, 0.57f)))
        return Drawing(strokes)
    }

    private fun witch(seed: Int) = Identity(UUID.randomUUID().toString(), scrawl(seed))

    @Test fun `the whole life of a slate`() {
        // ---- first open: write a name, keep it with three taps ----------------
        open()
        assertEquals(SlateView.Mode.NAMING, view.mode)
        snap("01-first-open")
        tapFrame(3)
        assertEquals("three taps on an empty slate keep nothing", null, host.identity)

        penLine(wave(0.35f, 0.5f, 0.9f, 7, 0.12f))
        penLine(spiral(0.3f, 0.45f, 0.1f, 1.5f))
        snap("02-name-written")
        host.steps = arrayListOf(SetupStep.CHIME, SetupStep.AWAKE)
        tapFrame(3)
        assertEquals(2, host.identity!!.name.strokes.size)
        snap("03-name-dissolving")
        pass(1600); snap("x"); pass(50)

        // ---- the two one-time requests, each explained on the parchment ----------
        assertEquals(SlateView.Mode.SETUP, view.mode)
        snap("04-setup-chime")
        tap(p.centerX(), p.centerY())
        assertEquals(listOf(SetupStep.CHIME), host.begun)
        view.continueSetup()
        snap("05-setup-awake")
        tap(p.centerX(), p.centerY())
        view.continueSetup()

        // ---- choose who to send to --------------------------------------------------
        assertEquals(SlateView.Mode.CHOOSE, view.mode)
        snap("06-nobody-nearby")
        val maud = witch(1); val enid = witch(2); val ethel = witch(3)
        host.peerList = listOf(maud, enid, ethel)
        view.onPeersChanged()
        snap("07-choose")
        tap(p.centerX(), p.centerY())
        assertEquals(SlateView.Mode.DRAW, view.mode)

        // ---- draw; three taps send; the slate is blank and ready again ----------------
        tapFrame(3)
        assertTrue("sending an empty slate does nothing", host.sent.isEmpty())
        penLine(spiral(0.8f, 0.5f, 0.3f))
        pass(1000) // the pen is put down; now a finger draws
        penLine(wave(0.2f, 0.8f, 1.2f, 9, 0.06f), tool = MotionEvent.TOOL_TYPE_FINGER)
        val drawn = snap("08-drawing")
        tapFrame(3)
        assertEquals(1, host.sent.size)
        assertEquals(enid.id, host.sent[0].to.id)
        assertEquals(2, host.sent[0].drawing.strokes.size)
        pass(400); snap("09-dissolving")
        pass(1600); snap("x"); pass(50)
        assertEquals(SlateView.Mode.DRAW, view.mode)
        assertEquals(0, view.debugInkPoints)
        assertNotEquals(drawn.getPixel(p.centerX().toInt(), p.centerY().toInt()), 0)

        // ---- five taps wipe without sending; four do nothing ----------------------------
        penLine(spiral(0.8f, 0.5f, 0.2f))
        tapFrame(4)
        assertTrue(view.debugInkPoints > 0)
        tapFrame(5)
        pass(600); snap("x"); pass(50)
        assertEquals(0, view.debugInkPoints)
        assertEquals("wiping sends nothing", 1, host.sent.size)

        // ---- an arrival while mid-drawing waits, behind a small star ----------------------
        penLine(wave(0.3f, 0.3f, 0.8f, 4, 0.1f))
        val incoming = Message(UUID.randomUUID().toString(), maud, host.identity!!, System.currentTimeMillis(), scrawlBig())
        host.waiting += incoming
        view.onArrived()
        assertEquals("work in progress is not overwritten", SlateView.Mode.DRAW, view.mode)
        snap("10-star-waiting")
        tapFrame(3) // sending our drawing then reveals theirs
        pass(1600); snap("x"); pass(50)
        assertEquals(SlateView.Mode.REVEAL, view.mode)
        pass(500); snap("11-reveal-being-drawn")
        pass(6000); snap("12-reveal-complete")
        tap(p.centerX(), p.centerY())
        assertEquals(SlateView.Mode.DRAW, view.mode)
        assertTrue(host.waiting.isEmpty())

        // ---- an arrival on a blank slate is shown at once -----------------------------------
        host.waiting += incoming.copy(id = UUID.randomUUID().toString())
        view.onArrived()
        assertEquals(SlateView.Mode.REVEAL, view.mode)
        // Tapping the sender's name answers them.
        pass(7000); snap("x")
        tap(p.left + unit * 0.2f, p.top + unit * 0.08f)
        assertEquals(SlateView.Mode.DRAW, view.mode)

        // ---- the public history, through the eye carved in the frame ---------------------------
        repeat(7) { host.send(listOf(maud, enid, ethel)[it % 3], scrawl(it)) }
        val eye = view.debugLayout!!.eye
        tap(eye.x, eye.y)
        assertEquals(SlateView.Mode.HISTORY, view.mode)
        snap("13-history")
        tap(p.left + unit * 0.3f, p.top + unit * 0.4f)
        assertEquals(SlateView.Mode.VIEWING, view.mode)
        snap("14-history-one")
        tap(p.centerX(), p.centerY())
        assertEquals(SlateView.Mode.HISTORY, view.mode)
        tap(eye.x, eye.y)
        assertEquals(SlateView.Mode.DRAW, view.mode)
    }

    @Test fun `fingers and palms leave no ink while the pen is in use`() {
        host.identity = witch(0)
        host.peerList = listOf(witch(1))
        open()
        tap(p.centerX(), p.centerY())
        assertEquals(SlateView.Mode.DRAW, view.mode)

        penLine(wave(0.3f, 0.3f, 0.5f, 3, 0.1f))
        val afterPen = view.debugInkPoints
        assertTrue(afterPen > 0)

        // A palm lands just after the pen lifts: ignored.
        penLine(wave(0.3f, 0.7f, 0.5f, 3, 0.1f), tool = MotionEvent.TOOL_TYPE_FINGER)
        assertEquals(afterPen, view.debugInkPoints)

        // Once the pen has been away for a moment, fingers draw again.
        pass(1000)
        penLine(wave(0.3f, 0.7f, 0.5f, 3, 0.1f), tool = MotionEvent.TOOL_TYPE_FINGER)
        assertTrue(view.debugInkPoints > afterPen)
    }

    @Test fun `it scales down to a phone`() {
        host.identity = witch(0)
        host.peerList = listOf(witch(1), witch(2), witch(3), witch(4), witch(5))
        open(2340, 1080)
        val l = view.debugLayout!!
        assertEquals(Slate.ASPECT, l.parchment.width() / l.parchment.height(), 0.001f)
        assertTrue(l.parchment.left > 0 && l.parchment.right < 2340)
        snap("20-phone-choose")
        tap(l.parchment.centerX(), l.parchment.top + l.scale * 0.35f)
        assertEquals(SlateView.Mode.DRAW, view.mode)
        penLine(spiral(0.8f, 0.5f, 0.3f))
        snap("21-phone-drawing")
    }

    private fun scrawlBig(): Drawing {
        val b = ArrayList<Stroke>()
        fun line(pts: List<Pair<Float, Float>>) {
            val sb = StrokeBuilder()
            pts.forEachIndexed { i, (x, y) -> sb.add(x, y, 0.2f + 0.7f * (i % 40) / 40f, i * 8) }
            b += sb.build()
        }
        line(spiral(0.5f, 0.5f, 0.3f, 4f)); line(spiral(1.15f, 0.5f, 0.3f, 4f)); line(wave(0.2f, 0.9f, 1.2f, 6, 0.05f))
        return Drawing(b)
    }
}
