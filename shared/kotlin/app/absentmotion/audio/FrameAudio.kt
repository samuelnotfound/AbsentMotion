package app.absentmotion.audio

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToLong

internal class FrameAudio(private val firstFrame: Int, private val fps: Int, val speed: Double) {
    val startMs = firstFrame * 1000.0 / fps

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    @Volatile private var shownUntil = firstFrame
    @Volatile private var rate = 0
    @Volatile private var played = 0L
    @Volatile private var stopped = false

    fun show(frame: Int) = lock.withLock {
        if (!stopped && frame + 1 > shownUntil) {
            shownUntil = frame + 1
            changed.signalAll()
        }
    }

    fun canAdvance(frame: Int, last: Boolean): Boolean {
        if (stopped || !last && frame == firstFrame) return true
        val outputRate = rate
        if (outputRate == 0) return false
        val boundary = sampleAt(if (last) frame + 1 else frame, outputRate)
        val tolerance = if (last) 0 else outputRate / 125
        return played >= boundary - tolerance
    }

    private fun sampleAt(frame: Int, rate: Int): Long =
        ((frame.toLong() - firstFrame) * rate / (fps * speed)).roundToLong()

    fun stream(
        rate: Int, block: Int, position: () -> Long, idle: () -> Unit,
        write: (timeMs: Double, frames: Int) -> Boolean,
    ) {
        this.rate = rate
        var written = 0L
        try {
            while (!stopped) {
                val frames = (sampleAt(shownUntil, rate) - written).coerceIn(0, block.toLong()).toInt()
                if (frames > 0) {
                    if (!write(startMs + written * (1000.0 * speed / rate), frames)) break
                    written += frames
                }
                played = position().coerceIn(played, written)
                if (frames == 0) lock.withLock {
                    if (!stopped && sampleAt(shownUntil, rate) <= written) {
                        if (played == written) idle()
                        if (played < written) changed.await(5, TimeUnit.MILLISECONDS) else changed.await()
                    }
                }
            }
        } finally {
            stop()
        }
    }

    fun stop() = lock.withLock {
        stopped = true
        changed.signalAll()
    }
}
