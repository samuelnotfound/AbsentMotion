package app.absentmotion.library

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewQualityTest {
    @Test fun theOldDraftSwitchBecomesHalf() {
        assertEquals(PreviewQuality.Half, PreviewQuality.of(null, draft = true))
        assertEquals(PreviewQuality.Full, PreviewQuality.of(null, draft = false))
    }

    @Test fun aSavedChoiceWinsOverTheOldSwitch() {
        assertEquals(PreviewQuality.Quarter, PreviewQuality.of("Quarter", draft = true))
        assertEquals(PreviewQuality.Full, PreviewQuality.of("Full", draft = true))
        assertEquals(PreviewQuality.Half, PreviewQuality.of("Half", draft = false))
    }

    @Test fun anUnknownValueFallsBackToTheOldSwitch() {
        assertEquals(PreviewQuality.Half, PreviewQuality.of("Eighth", draft = true))
        assertEquals(PreviewQuality.Full, PreviewQuality.of("", draft = false))
    }

    @Test fun eachChoiceDividesThePreviewResolution() {
        assertEquals(listOf(1, 2, 4), listOf(PreviewQuality.Full, PreviewQuality.Half, PreviewQuality.Quarter).map { it.divisor })
        for (q in PreviewQuality.entries) assertEquals(q, PreviewQuality.of(q.name, draft = false))
    }

    @Test fun autoFitsTheViewerAndCapsPreviewPixelsWithoutChangingFixedChoices() {
        val auto = PreviewQuality.of(null, draft = false, autoByDefault = true)
        assertEquals(PreviewQuality.Auto, auto)
        assertEquals(PreviewQuality.Full, PreviewQuality.of("Full", draft = false, autoByDefault = true))
        assertEquals(1, auto.divisorFor(1280, 720, 0.8f, lowRam = false))
        assertEquals(2, auto.divisorFor(1920, 1080, 0.5f, lowRam = false))
        assertEquals(4, auto.divisorFor(3840, 2160, 0.5f, lowRam = false))
        assertEquals(2, auto.divisorFor(1280, 720, 0.8f, lowRam = true))
        assertEquals(1, PreviewQuality.Full.divisorFor(3840, 2160, 0.2f, lowRam = true))
    }
}
