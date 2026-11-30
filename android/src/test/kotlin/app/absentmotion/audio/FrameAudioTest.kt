package app.absentmotion.audio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameAudioTest {
    @Test fun theMixerWaitsForVisibleFramesAndDrainsTheFinalFrame() {
        val audio = FrameAudio(firstFrame = 3, fps = 30, speed = 1.0)
        val position = AtomicLong()
        val writes = LinkedBlockingQueue<Pair<Double, Int>>()
        val idle = CountDownLatch(1)
        val worker = Thread {
            audio.stream(48_000, 1024, position::get, { idle.countDown() }) { time, frames ->
                writes.add(time to frames)
            }
        }.apply { isDaemon = true; start() }
        try {
            assertTrue(idle.await(2, SECONDS))
            assertNull(writes.peek())

            audio.show(3)
            assertEquals(100.0 to 1024, writes.poll(2, SECONDS))
            val remainder = checkNotNull(writes.poll(2, SECONDS))
            assertEquals(100.0 + 1024 * 1000.0 / 48_000, remainder.first, 1e-9)
            assertEquals(576, remainder.second)
            assertFalse(audio.canAdvance(3, last = true))
            assertFalse(audio.canAdvance(4, last = false))

            position.set(1600)
            app.absentmotion.awaitCondition("first frame was played", timeoutMs = 2000) { audio.canAdvance(3, last = true) }
            assertNull(writes.peek())

            audio.show(4)
            val next = checkNotNull(writes.poll(2, SECONDS))
            assertEquals(4 * 1000.0 / 30, next.first, 1e-9)
            assertEquals(1024, next.second)
        } finally {
            audio.stop()
            worker.join(2000)
        }
        assertFalse(worker.isAlive)
    }

    @Test fun slowerPlaybackReleasesMoreSamplesForTheSameProjectFrame() {
        for ((speed, expected) in listOf(0.5 to 3200, 0.25 to 6400)) {
            val audio = FrameAudio(firstFrame = 3, fps = 30, speed = speed)
            audio.show(3)
            var wrote = 0
            audio.stream(48_000, expected / 2, { wrote.toLong() }, { error("Audio ran out before the frame ended") }) { time, frames ->
                assertEquals(100.0 + wrote * 1000.0 * speed / 48_000, time, 1e-9)
                wrote += frames
                if (wrote == expected) audio.stop()
                true
            }
            assertEquals(expected, wrote)
        }
    }
}
