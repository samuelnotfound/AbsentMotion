package app.absentmotion.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.absentmotion.editor.CachedPreviewSample
import java.io.File

@Suppress("UNUSED_PARAMETER")
internal fun previewVideoCacheAvailable(width: Int, height: Int): Boolean = false

@Suppress("UNUSED_PARAMETER")
internal fun previewVideoComplete(file: File, count: Int, fps: Int): Boolean = false

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun CachedVideoPreview(
    sample: CachedPreviewSample, modifier: Modifier,
    onShown: (CachedPreviewSample?) -> Unit, onFailed: (CachedPreviewSample) -> Unit,
) {}
