package io.github.mattburns.maglet.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TapCounterTest {
    @Test fun `nothing happens until tapping pauses`() {
        val c = TapCounter(pauseMs = 600)
        c.tap(0); c.tap(200); c.tap(400)
        assertNull(c.settle(400))
        assertNull(c.settle(999))
        assertEquals(3, c.settle(1000))
    }

    @Test fun `five taps are never mistaken for three`() {
        val c = TapCounter(pauseMs = 600)
        val seen = ArrayList<Int>()
        var t = 0L
        repeat(5) {
            c.tap(t)
            // The UI may ask at any moment between taps; slow taps 500 ms apart are still one burst.
            c.settle(t + 499)?.let(seen::add)
            t += 500
        }
        c.settle(t + 600)?.let(seen::add)
        assertEquals(listOf(5), seen)
        assertEquals(FrameGesture.WIPE, FrameGesture.of(seen.single()))
    }

    @Test fun `a pause starts a new burst`() {
        val c = TapCounter(pauseMs = 600)
        c.tap(0); c.tap(100); c.tap(200)
        assertEquals(3, c.settle(800))
        assertNull(c.settle(900))
        c.tap(1000); c.tap(1100)
        assertEquals(2, c.settle(1700))
    }

    @Test fun `settling with no taps gives nothing`() {
        assertNull(TapCounter().settle(10_000))
    }

    @Test fun `reset forgets a burst`() {
        val c = TapCounter()
        c.tap(0); c.tap(1)
        c.reset()
        assertNull(c.settle(5_000))
    }

    @Test fun `three sends, five wipes, anything else does nothing`() {
        assertEquals(FrameGesture.NONE, FrameGesture.of(1))
        assertEquals(FrameGesture.NONE, FrameGesture.of(2))
        assertEquals(FrameGesture.SEND, FrameGesture.of(3))
        assertEquals(FrameGesture.NONE, FrameGesture.of(4))
        assertEquals(FrameGesture.WIPE, FrameGesture.of(5))
        assertEquals(FrameGesture.WIPE, FrameGesture.of(7))
    }
}
