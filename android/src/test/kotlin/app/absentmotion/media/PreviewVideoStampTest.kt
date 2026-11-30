package app.absentmotion.media

import app.absentmotion.model.Scene
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewVideoStampTest {
    private val scene = Scene.parse("<scene width=\"100\" height=\"100\" fps=\"30\" totalTime=\"1000\"/>")

    @Test fun anOldScrubFrameCannotAcknowledgeANewRequestedTime() {
        val stamp = PreviewVideoStamp(scene, 100, exactSource = true)
        assertTrue(stamp.matches(scene, 100))
        assertFalse(stamp.matches(scene, 133))
        assertFalse(stamp.matches(scene, 66))
        assertFalse(stamp.matches(Scene(scene.node.with("width", "200")), 100))
    }

    @Test fun approximateVideoCannotAcknowledgeTheRequestedFrame() {
        assertFalse(PreviewVideoStamp(scene, 100, exactSource = false).matches(scene, 100))
        assertTrue(videoTimestampMatches(133_010, 133_000))
        assertFalse(videoTimestampMatches(166_666, 133_333))
        assertFalse(videoTimestampMatches(100_000, 133_333))
    }
}
