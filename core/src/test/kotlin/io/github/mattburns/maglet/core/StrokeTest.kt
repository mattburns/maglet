package io.github.mattburns.maglet.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class StrokeTest {
    @Test fun `strokes survive the trip through JSON with points and pressure`() {
        val original = Drawing(listOf(
            Stroke(listOf(InkPoint(0.1234f, 0.5f, 0.25f, 0), InkPoint(1.65f, 1f, 1f, 16), InkPoint(0f, 0f, 0f, 40))),
            Stroke(listOf(InkPoint(0.8f, 0.3f, 0.6f, 900))),
        ))
        val json = MagletJson.encodeToString(Drawing.serializer(), original)
        val back = MagletJson.decodeFromString(Drawing.serializer(), json)
        assertEquals(2, back.strokes.size)
        original.strokes.zip(back.strokes).forEach { (a, b) ->
            assertEquals(a.points.size, b.points.size)
            a.points.zip(b.points).forEach { (p, q) ->
                assertEquals(p.x, q.x, 0.0001f)
                assertEquals(p.y, q.y, 0.0001f)
                assertEquals(p.pressure, q.pressure, 0.001f)
                assertEquals(p.t, q.t)
            }
        }
        // Re-encoding is stable, so a relayed message is byte-identical.
        assertEquals(json, MagletJson.encodeToString(Drawing.serializer(), back))
    }

    @Test fun `the wire form is compact integers, not a bitmap`() {
        val json = MagletJson.encodeToString(Drawing.serializer(), Drawing(listOf(Stroke(listOf(InkPoint(0.5f, 0.25f, 0.5f, 7))))))
        assertEquals("""{"strokes":[[5000,2500,500,7]]}""", json)
    }

    @Test fun `hostile coordinates are clamped onto the slate`() {
        val d = MagletJson.decodeFromString(Drawing.serializer(), """{"strokes":[[-900,999999,5000,-3]]}""")
        assertEquals(InkPoint(0f, 1f, 1f, 0), d.strokes[0].points[0])
    }

    @Test fun `builder clamps, and drops samples that barely moved`() {
        val b = StrokeBuilder(minDistance = 0.01f)
        assertTrue(b.add(-1f, 2f, 3f, 0))
        assertEquals(InkPoint(0f, 1f, 1f, 0), b.points[0])
        assertFalse(b.add(0.001f, 1f, 0.5f, 5))
        assertTrue(b.add(0.2f, 0.9f, 0.5f, 10))
        assertEquals(2, b.build().points.size)
    }

    @Test fun `builder stops at its point limit`() {
        val b = StrokeBuilder(maxPoints = 3)
        repeat(10) { b.add(it * 0.1f, 0.5f, 0.5f, it) }
        assertEquals(3, b.size)
    }

    @Test fun `bounds cover all the ink`() {
        assertNull(Drawing().bounds())
        val b = Drawing(listOf(
            Stroke(listOf(InkPoint(0.2f, 0.4f, 1f, 0), InkPoint(0.9f, 0.1f, 1f, 1))),
            Stroke(listOf(InkPoint(0.5f, 0.8f, 1f, 2))),
        )).bounds()!!
        assertEquals(Bounds(0.2f, 0.1f, 0.9f, 0.8f), b)
        assertEquals(0.7f, b.width, 1e-6f)
    }

    @Test fun `pressing harder makes a wider line`() {
        val widths = (0..10).map { Slate.inkWidth(it / 10f) }
        assertEquals(widths.sorted(), widths)
        assertEquals(Slate.MIN_WIDTH, widths.first(), 1e-6f)
        assertEquals(Slate.MAX_WIDTH, widths.last(), 1e-6f)
        assertTrue(widths.last() > widths.first() * 3)
    }

    @Test fun `messages from strangers are checked`() {
        val a = person(1); val b = person(2)
        val good = Message(UUID.randomUUID().toString(), a, b, 5, squiggle())
        assertTrue(good.isWellFormed())
        assertFalse(good.copy(id = "../../etc/passwd").isWellFormed())
        assertFalse(good.copy(drawing = Drawing()).isWellFormed())
        assertFalse(good.copy(from = a.copy(id = "nope")).isWellFormed())
        assertFalse(good.copy(sentAt = 0).isWellFormed())
    }

    @Test fun `empty drawings are empty`() {
        assertTrue(Drawing().isEmpty)
        assertTrue(Drawing(listOf(Stroke(emptyList()))).isEmpty)
        assertFalse(squiggle().isEmpty)
    }
}
