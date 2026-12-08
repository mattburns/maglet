package io.github.mattburns.maglet.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.IntArraySerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The slate's coordinate space. Every device draws on a parchment of the same
 * shape: one unit is the parchment's height, so x runs 0..[ASPECT] and y 0..1.
 * A drawing therefore looks the same on a tablet and on a phone.
 */
object Slate {
    const val ASPECT = 1.65f

    /** Ink width, in slate units, for a pressure of 0..1. */
    fun inkWidth(pressure: Float): Float {
        val p = pressure.coerceIn(0f, 1f)
        return MIN_WIDTH + (MAX_WIDTH - MIN_WIDTH) * p.pow(0.8f)
    }

    const val MIN_WIDTH = 0.0018f
    const val MAX_WIDTH = 0.0090f

    /** Pressure used for fingers, which report nothing trustworthy. */
    const val FINGER_PRESSURE = 0.42f

    const val MAX_POINTS = 100_000
}

/** One sample of the pen: position in slate units, pressure 0..1, time in ms since the drawing began. */
data class InkPoint(val x: Float, val y: Float, val pressure: Float, val t: Int)

data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
}

/** A single unbroken line of ink. Immutable. */
@Serializable(with = StrokeSerializer::class)
class Stroke(val points: List<InkPoint>) {
    override fun equals(other: Any?) = other is Stroke && other.points == points
    override fun hashCode() = points.hashCode()
    override fun toString() = "Stroke(${points.size} points)"
}

/**
 * On the wire a stroke is a flat list of integers, four per point:
 * x and y in 1/10000 of a slate unit, pressure in 1/1000, time in ms.
 */
object StrokeSerializer : KSerializer<Stroke> {
    private val delegate = IntArraySerializer()
    override val descriptor: SerialDescriptor = delegate.descriptor

    private const val XY = 10_000f
    private const val P = 1_000f

    fun snapXY(v: Float): Float = (v * XY).roundToInt() / XY
    fun snapP(v: Float): Float = (v * P).roundToInt() / P

    override fun serialize(encoder: Encoder, value: Stroke) {
        val out = IntArray(value.points.size * 4)
        value.points.forEachIndexed { i, pt ->
            out[i * 4] = (pt.x * XY).roundToInt()
            out[i * 4 + 1] = (pt.y * XY).roundToInt()
            out[i * 4 + 2] = (pt.pressure * P).roundToInt()
            out[i * 4 + 3] = pt.t
        }
        encoder.encodeSerializableValue(delegate, out)
    }

    override fun deserialize(decoder: Decoder): Stroke {
        val raw = decoder.decodeSerializableValue(delegate)
        val points = ArrayList<InkPoint>(raw.size / 4)
        for (i in 0 until raw.size / 4) {
            points += InkPoint(
                x = (raw[i * 4] / XY).coerceIn(0f, Slate.ASPECT),
                y = (raw[i * 4 + 1] / XY).coerceIn(0f, 1f),
                pressure = (raw[i * 4 + 2] / P).coerceIn(0f, 1f),
                t = max(0, raw[i * 4 + 3]),
            )
        }
        return Stroke(points)
    }
}

@Serializable
data class Drawing(val strokes: List<Stroke> = emptyList()) {
    val pointCount: Int get() = strokes.sumOf { it.points.size }
    val isEmpty: Boolean get() = pointCount == 0

    /** The box that contains all the ink, or null for an empty drawing. */
    fun bounds(): Bounds? {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (s in strokes) for (p in s.points) {
            l = min(l, p.x); t = min(t, p.y); r = max(r, p.x); b = max(b, p.y)
        }
        return if (l > r) null else Bounds(l, t, r, b)
    }
}

/**
 * Collects pen samples into a [Stroke]: clamps them to the slate, and drops
 * samples that have barely moved so a resting pen doesn't pile up points.
 */
class StrokeBuilder(private val minDistance: Float = 0.0012f, private val maxPoints: Int = Slate.MAX_POINTS) {
    private val pts = ArrayList<InkPoint>()
    val points: List<InkPoint> get() = pts
    val size: Int get() = pts.size

    /** Returns true if the sample was kept. */
    fun add(x: Float, y: Float, pressure: Float, t: Int): Boolean {
        if (pts.size >= maxPoints) return false
        // Snap to the wire's grid, so what we keep is exactly what peers will hold.
        val cx = StrokeSerializer.snapXY(x.coerceIn(0f, Slate.ASPECT))
        val cy = StrokeSerializer.snapXY(y.coerceIn(0f, 1f))
        val cp = StrokeSerializer.snapP(pressure.coerceIn(0f, 1f))
        val last = pts.lastOrNull()
        if (last != null) {
            val dx = cx - last.x
            val dy = cy - last.y
            if (dx * dx + dy * dy < minDistance * minDistance) return false
        }
        pts += InkPoint(cx, cy, cp, max(t, last?.t ?: 0))
        return true
    }

    fun build(): Stroke = Stroke(pts.toList())
}

/** Who someone is: a device id plus their name as they wrote it. */
@Serializable
data class Identity(val id: String, val name: Drawing)

/** One sent drawing. Immutable; identified by a UUID. */
@Serializable
data class Message(
    val id: String,
    val from: Identity,
    val to: Identity,
    val sentAt: Long,
    val drawing: Drawing,
) {
    val ref get() = MessageRef(id, sentAt)

    /** Checks everything a stranger on the network could get wrong. */
    fun isWellFormed(): Boolean =
        isUuid(id) && isUuid(from.id) && isUuid(to.id) && sentAt > 0 &&
            !drawing.isEmpty && drawing.pointCount <= Slate.MAX_POINTS &&
            from.name.pointCount <= Slate.MAX_POINTS && to.name.pointCount <= Slate.MAX_POINTS
}

@Serializable
data class MessageRef(val id: String, val sentAt: Long)

private val UUID_PATTERN = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

/** Ids become file names, so they must be exactly UUID-shaped. */
fun isUuid(s: String): Boolean = UUID_PATTERN.matches(s)

val MagletJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}
