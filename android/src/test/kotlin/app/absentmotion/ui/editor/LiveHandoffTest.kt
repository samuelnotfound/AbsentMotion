package app.absentmotion.ui.editor

import app.absentmotion.engine.RenderedView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveHandoffTest {
    @Test fun keepsThePreviousFrameVisibleWhileTheNextCachedFrameDecodes() {
        val live = LiveHandoff()
        val stale = RenderedView(1L, 0)
        live.onCached(1)
        live.onLive(2L)
        assertTrue(live.draws(true, 2, 66, false, stale, 1))
        assertFalse(live.draws(true, 2, 66, false, RenderedView(2L, 66, exact = false), 1))
        assertTrue(live.draws(true, 2, 66, true, stale, 2))
    }

    @Test fun keepsTheLastCachedImageAcrossPlaybackLoopWhileTheFirstFrameDecodes() {
        val live = LiveHandoff()
        val surface = RenderedView(7L, 0)
        live.onLive(7L)
        live.onCached(59)
        assertTrue(live.draws(true, 0, 0, false, surface, 59))
        assertTrue(live.draws(true, 0, 0, true, surface, 0))
    }

    @Test fun holdsThePreviousImageWhileALiveFrameIsCopiedIntoTheCache() {
        val live = LiveHandoff()
        live.onCached(29)
        live.onLive(42L)
        val fresh = RenderedView(42L, 1000)
        assertTrue(live.draws(true, 30, 1000, false, fresh, 29, holdForCache = true))
        assertTrue(live.draws(true, 30, 1000, true, fresh, 30, holdForCache = true))
        assertFalse(live.draws(true, 30, 1000, false, fresh, 29))
    }

    @Test fun holdsLastCachedFrameUntilLiveSurfaceRendersNewFrame() {
        val live = LiveHandoff()
        val stale = RenderedView(10L, 0)
        live.onLive(10L)
        assertFalse(live.draws(playing = true, frame = 0, timeMs = 0, ready = false, rendered = stale, shownFrame = 0))

        live.onCached(28)
        live.onCached(29)
        assertTrue(live.draws(playing = true, frame = 29, timeMs = 966, ready = true, rendered = stale, shownFrame = 29))

        assertTrue(live.draws(playing = true, frame = 30, timeMs = 1000, ready = false, rendered = stale, shownFrame = 29))

        live.onLive(42L)
        assertTrue(live.draws(playing = true, frame = 30, timeMs = 1000, ready = false, rendered = stale, shownFrame = 29))

        live.onLive(43L)
        assertTrue(live.draws(playing = true, frame = 31, timeMs = 1033, ready = false, rendered = stale, shownFrame = 29))

        val fresh = RenderedView(43L, 1033)
        assertFalse(live.draws(playing = true, frame = 31, timeMs = 1033, ready = false, rendered = fresh, shownFrame = 29))

        live.onCached(50)
        live.onLive(50L)
        assertFalse(live.draws(playing = true, frame = 51, timeMs = 1700, ready = false, rendered = fresh, shownFrame = 29))
    }
}
