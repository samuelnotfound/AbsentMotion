package app.absentmotion.engine

import app.absentmotion.model.Scene
import androidx.compose.runtime.mutableStateOf

data class RenderedView(
    val serial: Long, val timeMs: Int, val exact: Boolean = true, internal val cacheWrite: PreviewFrameWrite? = null,
)

class PreviewFrameWrite internal constructor() {
    private val completed = mutableStateOf(false)
    internal val isCompleted: Boolean get() = completed.value
    internal fun complete() { completed.value = true }
}

data class SnapGuide(val vertical: Boolean, val at: Float, val wide: Boolean)

data class EditorCamera(val yaw: Float, val pitch: Float, val orthographic: Boolean)

data class PreviewView(
    val timeMs: Int, val scale: Float, val dx: Float, val dy: Float, val selectedId: Long = 0, val handles: Int = 8,
    val pixels: Boolean = false, val divisor: Int = 1, val gridSpacing: Float = 0f, val solo: Int = 0,
    val soloIds: List<Long> = emptyList(), val camera: Boolean = true, val guides: List<SnapGuide> = emptyList(),
    val refPx: Float = 0f, val accurateBlur: Boolean = false, val editorCamera: EditorCamera? = null, val scrubbing: Boolean = false, val frameAccurate: Boolean = false,
    val cacheDisplay: Boolean = false,
)

internal data class DisplayedPreviewFrame(
    val scene: Scene, val view: PreviewView, val resources: Long, val pixels: ByteArray,
    val cacheWrite: PreviewFrameWrite?,
)

