package app.absentmotion.media

import app.absentmotion.model.Scene

internal enum class PreviewAvailability { Exact, Approximate, Unavailable }

internal data class PreviewVideoStamp(val scene: Scene, val timeMs: Int, val exactSource: Boolean, val uri: String? = null) {
    fun matches(scene: Scene, timeMs: Int): Boolean =
        exactSource && this.scene == scene && this.timeMs == timeMs
}

internal fun videoTimestampMatches(decodedUs: Long, requestedUs: Long): Boolean =
    kotlin.math.abs(decodedUs - requestedUs) <= 1_000L
