package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

@Composable
internal fun PlayBarLayout(
    modifier: Modifier,
    background: Color,
    transportOnly: Boolean,
    undo: @Composable (Modifier) -> Unit,
    redo: @Composable (Modifier) -> Unit,
    previous: @Composable (Modifier) -> Unit,
    playback: @Composable (Modifier) -> Unit,
    next: @Composable (Modifier) -> Unit,
    clipboard: @Composable (Modifier) -> Unit,
    preview: @Composable (Modifier) -> Unit,
    popup: @Composable () -> Unit = {},
) {
    Row(modifier.background(background)) {
        val cell = Modifier.weight(1f).fillMaxHeight()
        if (!transportOnly) {
            undo(cell)
            redo(cell)
        }
        previous(cell)
        playback(cell)
        next(cell)
        clipboard(cell)
        if (!transportOnly) preview(cell)
        popup()
    }
}
