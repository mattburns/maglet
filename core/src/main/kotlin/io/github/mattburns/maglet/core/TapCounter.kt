package io.github.mattburns.maglet.core

/**
 * Counts taps on the wooden frame. Nothing happens until tapping has paused
 * for [pauseMs], so five taps are never mistaken for three on the way past.
 *
 * Pure and clockless: the caller passes the time in. Call [tap] for each tap,
 * then [settle] once the pause has elapsed (and at any time before; it returns
 * null until the taps have really stopped).
 */
class TapCounter(val pauseMs: Long = 600) {
    private var count = 0
    private var lastTap = 0L

    /** Records a tap and returns how many have been made in this burst. */
    fun tap(nowMs: Long): Int {
        count++
        lastTap = nowMs
        return count
    }

    /** The finished burst's tap count, once tapping has paused; otherwise null. */
    fun settle(nowMs: Long): Int? {
        if (count == 0 || nowMs - lastTap < pauseMs) return null
        val result = count
        count = 0
        return result
    }

    fun reset() {
        count = 0
    }
}

enum class FrameGesture {
    SEND, WIPE, NONE;

    companion object {
        /** Exactly three sends. Five (or a few more, for eager fingers) wipes. Four is nothing. */
        fun of(taps: Int): FrameGesture = when {
            taps == 3 -> SEND
            taps >= 5 -> WIPE
            else -> NONE
        }
    }
}
