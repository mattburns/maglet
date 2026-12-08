package io.github.mattburns.maglet

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import io.github.mattburns.maglet.core.Drawing
import io.github.mattburns.maglet.core.FrameGesture
import io.github.mattburns.maglet.core.Identity
import io.github.mattburns.maglet.core.Message
import io.github.mattburns.maglet.core.Slate
import io.github.mattburns.maglet.core.Stroke
import io.github.mattburns.maglet.core.StrokeBuilder
import io.github.mattburns.maglet.core.TapCounter
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The whole slate, drawn by hand on one canvas: no widgets, no toolbars, no
 * dialogs. Wood around the outside (tap it to send, wipe, or keep a name),
 * parchment in the middle (draw on it, or tap what is written there).
 */
@SuppressLint("ViewConstructor")
class SlateView(context: Context, private val host: SlateHost) : View(context) {

    enum class Mode { NAMING, SETUP, CHOOSE, DRAW, REVEAL, HISTORY, VIEWING }

    var mode: Mode = Mode.CHOOSE
        private set

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    // ---- wood and parchment ---------------------------------------------------
    private var layout: Wood.Layout? = null
    private var frame: Bitmap? = null
    private val parchment get() = layout!!.parchment
    private val unit get() = layout!!.scale

    // ---- ink ----------------------------------------------------------------
    private val inkPaint = Ink.paint()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var ink: Bitmap? = null
    private var inkCanvas: Canvas? = null
    private val strokes = ArrayList<Stroke>()
    private var points = 0
    private var live: StrokeBuilder? = null
    private var drawingBegan = 0L

    // ---- writing ----------------------------------------------------------------
    // "Loved by the King": a tall, thin, scratchy hand. To try another, replace assets/script.ttf
    // and adjust SCRIPT_SCALE (how much bigger it must be drawn to read as well as an ordinary font).
    private val script: Typeface = Typeface.createFromAsset(context.assets, "script.ttf")
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = script; color = Ink.COLOR; style = Paint.Style.FILL_AND_STROKE; strokeJoin = Paint.Join.ROUND
    }

    // ---- who, and what is showing ---------------------------------------------
    private var recipient: Identity? = null
    private var setupStep: SetupStep? = null
    private var shown: Message? = null
    private var afterReveal = Mode.CHOOSE
    private var afterHistory = Mode.CHOOSE

    /** A second sheet of ink, for showing somebody else's drawing without disturbing ours. */
    private var sheet: Bitmap? = null
    private var sheetCanvas: Canvas? = null
    private var replayed = 0
    private var replayBegan = 0L

    // ---- the frame's taps ---------------------------------------------------------
    private val taps = TapCounter(pauseMs = 600)
    private val settleTaps = Runnable { onTapsSettled() }
    private class Knock(val x: Float, val y: Float, val at: Long)
    private val knocks = ArrayList<Knock>()

    // ---- dissolving ink ---------------------------------------------------------
    private class Mote(val x: Float, val y: Float, val delay: Float, val drift: Float, val size: Float)
    private var dissolveBegan = 0L
    private var dissolveFor = 0L
    private var motes: List<Mote> = emptyList()
    private val dissolving get() = dissolveFor > 0
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // ---- history ----------------------------------------------------------------
    private var messages: List<Message> = emptyList()
    private var scrollY = 0f
    private val scroller = OverScroller(context)
    private var velocity: VelocityTracker? = null
    private val thumbs = LruCache<String, Bitmap>(18)
    private class Cell<T>(val box: RectF, val item: T)

    // ---- touch --------------------------------------------------------------------
    private enum class Role { NONE, INK, FRAME, EYE, CORNER, STAR, PARCHMENT }
    private var activeId = -1
    private var activeRole = Role.NONE
    private var activeIsStylus = false
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var moved = false
    private var lastY = 0f
    private var stylusDown = false
    private var stylusLast = -10_000L

    init {
        isHapticFeedbackEnabled = true
        mode = when {
            host.identity == null -> Mode.NAMING
            else -> Mode.CHOOSE
        }
        if (mode == Mode.CHOOSE) continueSetup()
    }

    // =============================================================================
    // What the outside world can tell the slate
    // =============================================================================

    /** Moves on to the next one-time setup page, or to the list of witches once there are none. */
    fun continueSetup() {
        if (host.identity == null) return
        if (mode != Mode.SETUP && mode != Mode.CHOOSE && mode != Mode.NAMING) return
        val next = host.nextSetupStep()
        setupStep = next
        mode = if (next != null) Mode.SETUP else Mode.CHOOSE
        if (mode == Mode.CHOOSE) checkArrivals()
        invalidate()
    }

    fun onPeersChanged() = invalidate()

    fun onHistoryChanged() {
        if (mode == Mode.HISTORY) messages = host.history()
        invalidate()
    }

    /** A drawing for us has arrived (the chime has already sounded). */
    fun onArrived() = checkArrivals()

    /** The slate has come back on screen. */
    fun onShown() = checkArrivals()

    /** The user asked to see a waiting drawing (they tapped the notification). */
    fun revealNow(messageId: String?) {
        if (host.identity == null || mode == Mode.SETUP || mode == Mode.REVEAL) return
        val waiting = host.unseen()
        val message = waiting.firstOrNull { it.id == messageId } ?: waiting.firstOrNull() ?: return
        reveal(message)
    }

    /** Back gesture: true if the slate had somewhere to go back to. */
    fun goBack(): Boolean = when (mode) {
        Mode.VIEWING -> { openHistory(keepScroll = true); true }
        Mode.HISTORY -> { closeHistory(); true }
        Mode.DRAW -> { mode = Mode.CHOOSE; invalidate(); true }
        else -> false
    }

    // =============================================================================
    // Arrivals
    // =============================================================================

    private val midDrawing get() = strokes.isNotEmpty() || live != null || dissolving

    /** Shows a waiting drawing straight away, unless that would trample on work in progress. */
    private fun checkArrivals() {
        val waiting = host.unseen()
        val free = when (mode) {
            Mode.CHOOSE, Mode.HISTORY, Mode.VIEWING -> true
            Mode.DRAW -> !midDrawing
            else -> false
        }
        if (waiting.isNotEmpty() && free) reveal(waiting.first()) else invalidate()
    }

    private fun reveal(message: Message) {
        if (layout == null) { post { reveal(message) }; return }
        afterReveal = when (mode) {
            Mode.REVEAL -> afterReveal
            Mode.HISTORY, Mode.VIEWING -> afterHistory
            else -> mode
        }
        cancelTouch()
        shown = message
        clearSheet()
        replayed = 0
        replayBegan = SystemClock.uptimeMillis()
        mode = Mode.REVEAL
        invalidate()
    }

    private fun replayMillis(m: Message) = (m.drawing.pointCount * 5L).coerceIn(1200L, 6000L)

    private fun dismissReveal() {
        shown?.let { host.markSeen(it.id) }
        shown = null
        val next = host.unseen().firstOrNull()
        if (next != null) reveal(next) else { mode = afterReveal; invalidate() }
    }

    // =============================================================================
    // History
    // =============================================================================

    private fun openHistory(keepScroll: Boolean = false) {
        if (mode != Mode.HISTORY && mode != Mode.VIEWING) afterHistory = mode
        messages = host.history()
        if (!keepScroll) scrollY = 0f
        shown = null
        mode = Mode.HISTORY
        invalidate()
    }

    private fun closeHistory() {
        scroller.forceFinished(true)
        mode = afterHistory
        checkArrivals()
        invalidate()
    }

    // =============================================================================
    // Sending, wiping, keeping a name
    // =============================================================================

    private fun onTapsSettled() {
        val count = taps.settle(SystemClock.uptimeMillis()) ?: return
        if (dissolving || live != null) return
        when (FrameGesture.of(count)) {
            FrameGesture.SEND -> when (mode) {
                Mode.NAMING -> if (strokes.isNotEmpty()) {
                    host.keepName(Drawing(strokes.toList()))
                    dissolve(sparkle = true)
                }
                Mode.DRAW -> {
                    val to = recipient
                    // Sending an empty slate does nothing.
                    if (to != null && strokes.isNotEmpty()) {
                        host.send(to, Drawing(strokes.toList()))
                        dissolve(sparkle = true)
                    }
                }
                else -> {}
            }
            FrameGesture.WIPE -> if (mode == Mode.NAMING || mode == Mode.DRAW) {
                if (strokes.isNotEmpty()) dissolve(sparkle = false) else afterCleared()
            }
            FrameGesture.NONE -> {}
        }
    }

    /** The ink leaves the slate: in a rising shimmer when sent, or simply fading when wiped. */
    private fun dissolve(sparkle: Boolean) {
        val p = parchment
        val rnd = Random()
        motes = if (!sparkle) emptyList() else {
            val every = max(1, points / 170)
            strokes.flatMap { it.points }.filterIndexed { i, _ -> i % every == 0 }.map {
                Mote(
                    x = p.left + it.x * unit, y = p.top + it.y * unit,
                    delay = rnd.nextFloat() * 0.45f, drift = (rnd.nextFloat() - 0.5f) * unit * 0.06f,
                    size = unit * (0.006f + rnd.nextFloat() * 0.012f),
                )
            }
        }
        strokes.clear()
        points = 0
        dissolveBegan = SystemClock.uptimeMillis()
        dissolveFor = if (sparkle) 1500 else 450
        invalidate()
    }

    private fun afterCleared() {
        dissolveFor = 0
        motes = emptyList()
        ink?.eraseColor(Color.TRANSPARENT)
        if (mode == Mode.NAMING && host.identity != null) continueSetup() else checkArrivals()
        invalidate()
    }

    // =============================================================================
    // Size
    // =============================================================================

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 0 || h <= 0) return
        val l = Wood.layout(w, h, density)
        layout = l
        frame = Wood.paint(l, density)
        val pw = ceil(l.parchment.width()).toInt()
        val ph = ceil(l.parchment.height()).toInt()
        ink = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888).also { inkCanvas = Canvas(it) }
        sheet = null
        sheetCanvas = null
        thumbs.evictAll()
        // Whatever was on the slate is redrawn from its strokes at the new size.
        strokes.forEach { Ink.segment(inkCanvas!!, it.points, l.scale, 0f, 0f, inkPaint) }
        replayed = 0
    }

    private fun clearSheet() {
        val p = parchment
        if (sheet == null) {
            sheet = Bitmap.createBitmap(ceil(p.width()).toInt(), ceil(p.height()).toInt(), Bitmap.Config.ARGB_8888)
                .also { sheetCanvas = Canvas(it) }
        }
        sheet!!.eraseColor(Color.TRANSPARENT)
    }

    // =============================================================================
    // Drawing the slate
    // =============================================================================

    override fun onDraw(canvas: Canvas) {
        val l = layout ?: return
        val p = l.parchment
        val now = SystemClock.uptimeMillis()
        canvas.drawBitmap(frame!!, 0f, 0f, null)

        if (mode == Mode.HISTORY || mode == Mode.VIEWING) drawEyeGlow(canvas, l)
        drawKnocks(canvas, now)

        canvas.save()
        canvas.clipRect(p)
        when (mode) {
            Mode.NAMING -> {
                drawInk(canvas, now)
                if (!midDrawing) {
                    text(canvas, "Write your name upon the slate", p.centerX(), p.centerY(), 0.1f, 150)
                }
                hint(canvas, "Tap the frame three times to keep it  ·  five times to wipe")
            }
            Mode.SETUP -> drawSetup(canvas)
            Mode.CHOOSE -> drawChoose(canvas, now)
            Mode.DRAW -> {
                drawInk(canvas, now)
                recipient?.let { drawCorner(canvas, "to", it) }
                if (host.unseen().isNotEmpty()) drawStar(canvas, now)
                hint(canvas, "Tap the frame three times to send  ·  five times to wipe")
            }
            Mode.REVEAL -> drawReveal(canvas, now)
            Mode.HISTORY -> drawHistory(canvas)
            Mode.VIEWING -> drawViewing(canvas)
        }
        canvas.restore()
    }

    private fun text(canvas: Canvas, s: String, x: Float, y: Float, size: Float, alpha: Int = 200, align: Paint.Align = Paint.Align.CENTER) {
        textPaint.textSize = unit * size * SCRIPT_SCALE
        textPaint.textAlign = align
        textPaint.alpha = alpha
        // Shrink a line that would not fit (a narrow phone, or a long line).
        val room = parchment.width() * 0.94f
        val wide = textPaint.measureText(s)
        if (wide > room) textPaint.textSize *= room / wide
        // The hand is very fine; a touch of extra ink keeps small lines readable.
        textPaint.strokeWidth = textPaint.textSize * 0.014f
        canvas.drawText(s, x, y + textPaint.textSize * 0.3f, textPaint)
    }

    private fun hint(canvas: Canvas, s: String) {
        val p = parchment
        text(canvas, s, p.centerX(), p.bottom - unit * 0.045f, 0.048f, 150)
    }

    private fun drawInk(canvas: Canvas, now: Long) {
        val p = parchment
        if (dissolving) {
            val t = ((now - dissolveBegan).toFloat() / dissolveFor).coerceIn(0f, 1f)
            bitmapPaint.alpha = (255 * (1f - t * 1.7f).coerceIn(0f, 1f)).toInt()
            canvas.drawBitmap(ink!!, p.left, p.top - t * unit * 0.01f, bitmapPaint)
            bitmapPaint.alpha = 255
            for (m in motes) {
                val q = ((t - m.delay) / (1f - m.delay)).coerceIn(0f, 1f)
                if (q <= 0f || q >= 1f) continue
                val glow = sin(q * Math.PI).toFloat()
                sparkle(canvas, m.x + m.drift * q, m.y - q * q * unit * 0.12f, m.size * (0.6f + glow), glow)
            }
            if (t >= 1f) post { afterCleared() } else postInvalidateOnAnimation()
            return
        }
        canvas.drawBitmap(ink!!, p.left, p.top, null)
        live?.let { Ink.segment(canvas, it.points, unit, p.left, p.top, inkPaint) }
    }

    /** A four-pointed golden twinkle. */
    private fun sparkle(canvas: Canvas, x: Float, y: Float, r: Float, strength: Float) {
        val path = Path()
        for (i in 0 until 8) {
            val a = i * Math.PI / 4
            val rr = if (i % 2 == 0) r else r * 0.26f
            val px = x + (Math.cos(a) * rr).toFloat()
            val py = y + (Math.sin(a) * rr).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        glowPaint.maskFilter = null
        glowPaint.style = Paint.Style.FILL
        glowPaint.color = Color.argb((strength * 90).toInt().coerceIn(0, 255), 232, 190, 90)
        canvas.drawCircle(x, y, r * 1.1f, glowPaint)
        glowPaint.color = Color.argb((strength * 255).toInt().coerceIn(0, 255), 214, 160, 50)
        canvas.drawPath(path, glowPaint)
        glowPaint.color = Color.argb((strength * 230).toInt().coerceIn(0, 255), 255, 246, 214)
        canvas.drawCircle(x, y, r * 0.2f, glowPaint)
    }

    private fun drawKnocks(canvas: Canvas, now: Long) {
        if (knocks.isEmpty()) return
        knocks.removeAll { now - it.at > 420 }
        glowPaint.style = Paint.Style.STROKE
        glowPaint.maskFilter = null
        for (k in knocks) {
            val t = (now - k.at) / 420f
            glowPaint.strokeWidth = density * 2.5f * (1 - t)
            glowPaint.color = Color.argb((150 * (1 - t)).toInt(), 232, 190, 110)
            canvas.drawCircle(k.x, k.y, density * (10 + 34 * t), glowPaint)
        }
        if (knocks.isNotEmpty()) postInvalidateOnAnimation()
    }

    private fun drawEyeGlow(canvas: Canvas, l: Wood.Layout) {
        glowPaint.style = Paint.Style.STROKE
        glowPaint.strokeCap = Paint.Cap.ROUND
        glowPaint.strokeWidth = l.eyeRadius * 0.13f
        glowPaint.color = Color.argb(230, 232, 186, 96)
        glowPaint.maskFilter = BlurMaskFilter(l.eyeRadius * 0.12f, BlurMaskFilter.Blur.SOLID)
        canvas.drawPath(Wood.eyePath(l.eye, l.eyeRadius), glowPaint)
        glowPaint.maskFilter = null
    }

    // ---- the corner name, and the waiting star -----------------------------------

    private fun cornerBox(): RectF {
        val p = parchment
        return RectF(p.left + unit * 0.025f, p.top + unit * 0.02f, p.left + unit * 0.5f, p.top + unit * 0.14f)
    }

    /** A small label ("to", "from") followed by a handwritten name. */
    private fun drawCorner(canvas: Canvas, label: String, who: Identity) {
        val box = cornerBox()
        text(canvas, label, box.left, box.centerY(), 0.06f, 150, Paint.Align.LEFT)
        val labelWide = textPaint.measureText(label) + unit * 0.02f
        drawName(canvas, who, RectF(box.left + labelWide, box.top, box.right, box.bottom), alignLeft = true)
    }

    private fun drawName(canvas: Canvas, who: Identity, box: RectF, alignLeft: Boolean = false) {
        // Never enlarge a name beyond the size it was written at.
        Ink.drawFitted(canvas, who.name, box, inkPaint, minWidth = density * 1.1f, maxScale = unit, alignLeft = alignLeft)
    }

    private fun starCentre(): Pair<Float, Float> = Pair(parchment.right - unit * 0.08f, parchment.top + unit * 0.085f)

    private fun drawStar(canvas: Canvas, now: Long) {
        val (x, y) = starCentre()
        val pulse = 0.5f + 0.5f * sin(now / 260.0).toFloat()
        sparkle(canvas, x, y, unit * (0.038f + 0.012f * pulse), 0.65f + 0.35f * pulse)
        postInvalidateOnAnimation()
    }

    // ---- setup pages ---------------------------------------------------------------

    private fun drawSetup(canvas: Canvas) {
        val p = parchment
        val lines = when (setupStep) {
            SetupStep.CHIME -> listOf("Your Maglet would like to chime", "when a message arrives.")
            SetupStep.AWAKE -> listOf("To hear other witches while it sleeps,", "your Maglet must never be put to rest.")
            null -> emptyList()
        }
        lines.forEachIndexed { i, line -> text(canvas, line, p.centerX(), p.top + unit * (0.32f + i * 0.12f), 0.092f, 220) }
        text(canvas, "Tap the parchment, then choose Allow", p.centerX(), p.top + unit * 0.7f, 0.07f, 160)
    }

    // ---- choosing who to send to ---------------------------------------------------

    private fun chooseCells(): List<Cell<Identity>> {
        val peers = host.peers()
        if (peers.isEmpty()) return emptyList()
        val p = parchment
        val area = RectF(p.left + unit * 0.06f, p.top + unit * 0.2f, p.right - unit * 0.06f, p.bottom - unit * 0.14f)
        val cols = when {
            peers.size <= 3 -> peers.size
            peers.size <= 6 -> 3
            else -> 4
        }
        val rows = ceil(peers.size / cols.toFloat()).toInt()
        val cw = area.width() / cols
        val ch = min(area.height() / rows, unit * 0.34f)
        val top = area.centerY() - ch * rows / 2
        return peers.mapIndexed { i, who ->
            val left = area.left + (i % cols) * cw
            val y = top + (i / cols) * ch
            Cell(RectF(left + cw * 0.06f, y + ch * 0.08f, left + cw * 0.94f, y + ch * 0.92f), who)
        }
    }

    private fun drawChoose(canvas: Canvas, now: Long) {
        val p = parchment
        val cells = chooseCells()
        if (cells.isEmpty()) {
            text(canvas, "No witches with Maglets nearby", p.centerX(), p.centerY() - unit * 0.04f, 0.1f, 200)
            val dots = ".".repeat(1 + ((now / 600) % 3).toInt())
            text(canvas, "still looking$dots", p.centerX(), p.centerY() + unit * 0.09f, 0.06f, 140)
            postInvalidateDelayed(300)
        } else {
            text(canvas, "Who is your message for?", p.centerX(), p.top + unit * 0.1f, 0.085f, 200)
            for (cell in cells) drawName(canvas, cell.item, cell.box)
        }
        hint(canvas, "Every witch on the network can see every message")
    }

    // ---- an arriving drawing -------------------------------------------------------

    private fun drawReveal(canvas: Canvas, now: Long) {
        val m = shown ?: return
        val p = parchment
        val total = m.drawing.pointCount
        val upTo = if (replayed >= total) total else
            (total * (now - replayBegan).toFloat() / replayMillis(m)).toInt().coerceIn(0, total)
        if (upTo > replayed) {
            Ink.draw(sheetCanvas!!, m.drawing, unit, 0f, 0f, inkPaint, from = replayed, to = upTo)
            replayed = upTo
        }
        canvas.drawBitmap(sheet!!, p.left, p.top, null)
        if (replayed < total) {
            // The invisible hand: a glint where the ink is appearing.
            pointAt(m.drawing, max(0, replayed - 1))?.let { (x, y) ->
                sparkle(canvas, p.left + x * unit, p.top + y * unit, unit * 0.022f, 0.9f)
            }
            postInvalidateOnAnimation()
        }
        drawCorner(canvas, "from", m.from)
        hint(canvas, "Tap their name to answer  ·  tap the slate to put it away")
    }

    private fun pointAt(d: Drawing, index: Int): Pair<Float, Float>? {
        var i = index
        for (s in d.strokes) {
            if (i < s.points.size) return s.points[i].let { Pair(it.x, it.y) }
            i -= s.points.size
        }
        return null
    }

    // ---- history -------------------------------------------------------------------

    private val historyCols = 3
    private fun cardGap() = unit * 0.04f
    private fun cardWidth() = (parchment.width() - cardGap() * (historyCols + 1)) / historyCols
    private fun thumbHeight() = cardWidth() / Slate.ASPECT
    private fun rowHeight() = thumbHeight() + unit * 0.17f + cardGap()
    private fun historyTop() = unit * 0.2f
    private fun maxScroll(): Float {
        val rows = ceil(messages.size / historyCols.toFloat())
        return max(0f, historyTop() + rows * rowHeight() + unit * 0.02f - parchment.height())
    }

    private fun cardBox(index: Int): RectF {
        val p = parchment
        val left = p.left + cardGap() + (index % historyCols) * (cardWidth() + cardGap())
        val top = p.top + historyTop() + (index / historyCols) * rowHeight() - scrollY
        return RectF(left, top, left + cardWidth(), top + rowHeight() - cardGap())
    }

    private fun thumb(m: Message): Bitmap {
        thumbs.get(m.id)?.let { return it }
        val w = cardWidth().toInt().coerceAtLeast(1)
        val h = thumbHeight().toInt().coerceAtLeast(1)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Ink.draw(Canvas(b), m.drawing, h.toFloat(), 0f, 0f, inkPaint, minWidth = density * 0.9f)
        thumbs.put(m.id, b)
        return b
    }

    private fun drawHistory(canvas: Canvas) {
        val p = parchment
        if (scroller.computeScrollOffset()) {
            scrollY = scroller.currY.toFloat()
            postInvalidateOnAnimation()
        }
        scrollY = scrollY.coerceIn(0f, maxScroll())

        text(canvas, "Every witch on the network can see every message", p.centerX(), p.top + unit * 0.085f - scrollY, 0.075f, 220)
        if (messages.isEmpty()) {
            text(canvas, "Nothing has been sent yet", p.centerX(), p.centerY(), 0.08f, 150)
            return
        }
        glowPaint.maskFilter = null
        glowPaint.style = Paint.Style.STROKE
        glowPaint.strokeWidth = density * 1.2f
        glowPaint.color = Color.argb(70, 60, 40, 20)
        for (i in messages.indices) {
            val box = cardBox(i)
            if (box.bottom < p.top || box.top > p.bottom) continue
            val m = messages[i]
            val picture = RectF(box.left, box.top, box.right, box.top + thumbHeight())
            canvas.drawRoundRect(picture, unit * 0.012f, unit * 0.012f, glowPaint)
            canvas.drawBitmap(thumb(m), picture.left, picture.top, null)
            drawFromTo(canvas, m, RectF(box.left, picture.bottom + unit * 0.01f, box.right, picture.bottom + unit * 0.095f), 0.045f)
            text(canvas, whenSent(m.sentAt), box.centerX(), picture.bottom + unit * 0.13f, 0.042f, 140)
        }
    }

    /** "<name> to <name>", each name in its owner's own hand. */
    private fun drawFromTo(canvas: Canvas, m: Message, box: RectF, textSize: Float) {
        textPaint.textSize = unit * textSize * SCRIPT_SCALE
        val word = textPaint.measureText(" to ")
        val each = (box.width() - word) / 2
        drawName(canvas, m.from, RectF(box.left, box.top, box.left + each, box.bottom))
        text(canvas, "to", box.centerX(), box.centerY(), textSize, 150)
        drawName(canvas, m.to, RectF(box.right - each, box.top, box.right, box.bottom))
    }

    private fun drawViewing(canvas: Canvas) {
        val m = shown ?: return
        val p = parchment
        canvas.drawBitmap(sheet!!, p.left, p.top, null)
        drawFromTo(canvas, m, RectF(p.left + unit * 0.03f, p.top + unit * 0.02f, p.left + unit * 0.75f, p.top + unit * 0.13f), 0.055f)
        hint(canvas, whenSent(m.sentAt))
    }

    private fun whenSent(at: Long): String {
        val then = Calendar.getInstance().apply { timeInMillis = at }
        val today = Calendar.getInstance()
        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        fun sameDay(a: Calendar, b: Calendar) =
            a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
        return when {
            sameDay(then, today) -> "today at $time"
            sameDay(then, yesterday) -> "yesterday at $time"
            else -> SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(at)) + " at $time"
        }
    }

    // =============================================================================
    // Touch
    // =============================================================================

    private fun isStylus(e: MotionEvent, index: Int) =
        e.getToolType(index).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }

    /** A stylus is "in use" while it touches or hovers, and for a moment after. */
    private fun stylusInUse(now: Long) = stylusDown || now - stylusLast < 700

    override fun onHoverEvent(e: MotionEvent): Boolean {
        if (isStylus(e, 0)) stylusLast = e.eventTime
        return super.onHoverEvent(e)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (layout == null) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> pointerDown(e, e.actionIndex)
            MotionEvent.ACTION_MOVE -> pointerMove(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> pointerUp(e, e.actionIndex)
            MotionEvent.ACTION_CANCEL -> cancelTouch()
        }
        return true
    }

    private fun cancelTouch() {
        live = null
        activeId = -1
        activeRole = Role.NONE
        stylusDown = false
        velocity?.recycle()
        velocity = null
        invalidate()
    }

    private fun pointerDown(e: MotionEvent, index: Int) {
        val stylus = isStylus(e, index)
        val now = e.eventTime
        if (activeId != -1) {
            // A second touch. The only one that matters is the pen arriving after a palm:
            // the palm's line is thrown away and the pen takes over.
            if (!(stylus && !activeIsStylus)) return
            live = null
        }
        if (stylus) { stylusDown = true; stylusLast = now }
        val x = e.getX(index)
        val y = e.getY(index)
        activeId = e.getPointerId(index)
        activeIsStylus = stylus
        downX = x; downY = y; lastY = y; downAt = now; moved = false
        activeRole = roleAt(x, y, stylus, now)

        when (activeRole) {
            Role.INK -> {
                if (stylus && android.os.Build.VERSION.SDK_INT >= 26) requestUnbufferedDispatch(e)
                if (strokes.isEmpty()) drawingBegan = now
                live = StrokeBuilder(maxPoints = (Slate.MAX_POINTS - points).coerceAtLeast(0))
                addInk(x, y, e.getPressure(index), now)
            }
            Role.PARCHMENT -> if (mode == Mode.HISTORY) {
                scroller.forceFinished(true)
                velocity = VelocityTracker.obtain().also { it.addMovement(e) }
            }
            else -> {}
        }
        invalidate()
    }

    private fun roleAt(x: Float, y: Float, stylus: Boolean, now: Long): Role {
        val l = layout!!
        val p = l.parchment
        val eyeReach = max(l.eyeRadius * 1.5f, 26f * density)
        if (hypot(x - l.eye.x, y - l.eye.y) < eyeReach && mode != Mode.NAMING && mode != Mode.SETUP) return Role.EYE
        if (!p.contains(x, y)) {
            // A palm resting on the wood while the pen writes is not a tap.
            return if (!stylus && stylusDown) Role.NONE else Role.FRAME
        }
        if (mode == Mode.NAMING || mode == Mode.DRAW) {
            if (dissolving) return Role.NONE
            if (mode == Mode.DRAW) {
                if (cornerBox().contains(x, y)) return Role.CORNER
                val (sx, sy) = starCentre()
                if (host.unseen().isNotEmpty() && hypot(x - sx, y - sy) < unit * 0.1f) return Role.STAR
            }
            // While a stylus is in use, fingers and palms leave no ink.
            if (!stylus && stylusInUse(now)) return Role.NONE
            return Role.INK
        }
        return Role.PARCHMENT
    }

    private fun addInk(x: Float, y: Float, pressure: Float, time: Long) {
        val p = parchment
        val force = if (activeIsStylus) pressure else Slate.FINGER_PRESSURE
        live?.add((x - p.left) / unit, (y - p.top) / unit, force, (time - drawingBegan).toInt())
    }

    private fun pointerMove(e: MotionEvent) {
        val index = e.findPointerIndex(activeId)
        if (index < 0) return
        val x = e.getX(index)
        val y = e.getY(index)
        if (hypot(x - downX, y - downY) > touchSlop * (if (activeRole == Role.FRAME) 2.5f else 1f)) moved = true
        when (activeRole) {
            Role.INK -> {
                if (activeIsStylus) stylusLast = e.eventTime
                for (h in 0 until e.historySize) {
                    addInk(e.getHistoricalX(index, h), e.getHistoricalY(index, h), e.getHistoricalPressure(index, h), e.getHistoricalEventTime(h))
                }
                addInk(x, y, e.getPressure(index), e.eventTime)
                invalidate()
            }
            Role.PARCHMENT -> if (mode == Mode.HISTORY) {
                velocity?.addMovement(e)
                if (moved) {
                    scrollY = (scrollY - (y - lastY)).coerceIn(0f, maxScroll())
                    invalidate()
                }
                lastY = y
            }
            else -> {}
        }
    }

    private fun pointerUp(e: MotionEvent, index: Int) {
        val id = e.getPointerId(index)
        if (isStylus(e, index)) { stylusDown = false; stylusLast = e.eventTime }
        if (id != activeId) return
        val x = e.getX(index)
        val y = e.getY(index)
        val role = activeRole
        val tapped = !moved && e.eventTime - downAt < 700
        activeId = -1
        activeRole = Role.NONE

        when (role) {
            Role.INK -> {
                addInk(x, y, e.getPressure(index), e.eventTime)
                live?.takeIf { it.size > 0 }?.build()?.let { stroke ->
                    strokes += stroke
                    points += stroke.points.size
                    Ink.segment(inkCanvas!!, stroke.points, unit, 0f, 0f, inkPaint)
                }
                live = null
            }
            Role.FRAME -> if (tapped) knock(x, y, e.eventTime)
            Role.EYE -> if (tapped) {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (mode == Mode.HISTORY || mode == Mode.VIEWING) closeHistory()
                else if (mode != Mode.REVEAL && !dissolving) openHistory()
            }
            Role.CORNER -> if (tapped) { mode = Mode.CHOOSE; checkArrivals() }
            Role.STAR -> if (tapped) host.unseen().firstOrNull()?.let { reveal(it) }
            Role.PARCHMENT -> parchmentUp(x, y, tapped)
            Role.NONE -> {}
        }
        invalidate()
    }

    private fun knock(x: Float, y: Float, now: Long) {
        taps.tap(now)
        knocks += Knock(x, y, now)
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        removeCallbacks(settleTaps)
        postDelayed(settleTaps, taps.pauseMs + 20)
    }

    private fun parchmentUp(x: Float, y: Float, tapped: Boolean) {
        when (mode) {
            Mode.SETUP -> if (tapped) setupStep?.let { host.beginSetupStep(it) }
            Mode.CHOOSE -> if (tapped) {
                chooseCells().firstOrNull { it.box.contains(x, y) }?.let {
                    recipient = it.item
                    mode = Mode.DRAW
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    checkArrivals()
                }
            }
            Mode.REVEAL -> if (tapped) {
                val m = shown ?: return
                when {
                    cornerBox().contains(x, y) -> {
                        // Answer them: put this away and start (or carry on) a drawing to its sender.
                        recipient = m.from
                        afterReveal = Mode.DRAW
                        dismissReveal()
                    }
                    replayed < m.drawing.pointCount -> {
                        // An impatient tap finishes the drawing rather than hiding it half-seen.
                        Ink.draw(sheetCanvas!!, m.drawing, unit, 0f, 0f, inkPaint, from = replayed)
                        replayed = m.drawing.pointCount
                    }
                    else -> dismissReveal()
                }
            }
            Mode.HISTORY -> {
                val v = velocity
                velocity = null
                if (tapped) {
                    messages.indices.firstOrNull { cardBox(it).contains(x, y) }?.let { view(messages[it]) }
                } else if (v != null) {
                    v.computeCurrentVelocity(1000)
                    if (abs(v.yVelocity) > ViewConfiguration.get(context).scaledMinimumFlingVelocity) {
                        scroller.fling(0, scrollY.toInt(), 0, -v.yVelocity.toInt(), 0, 0, 0, maxScroll().toInt())
                    }
                }
                v?.recycle()
            }
            Mode.VIEWING -> if (tapped) openHistory(keepScroll = true)
            else -> {}
        }
    }

    private fun view(m: Message) {
        shown = m
        clearSheet()
        Ink.draw(sheetCanvas!!, m.drawing, unit, 0f, 0f, inkPaint)
        mode = Mode.VIEWING
    }

    private companion object {
        const val SCRIPT_SCALE = 1.3f
    }

    // =============================================================================
    // For tests and previews
    // =============================================================================

    internal fun debugScribble(drawing: Drawing) {
        val l = layout ?: return
        strokes += drawing.strokes
        points += drawing.pointCount
        drawing.strokes.forEach { Ink.segment(inkCanvas!!, it.points, l.scale, 0f, 0f, inkPaint) }
        invalidate()
    }

    internal val debugLayout get() = layout
    internal val debugInkPoints get() = points
}
