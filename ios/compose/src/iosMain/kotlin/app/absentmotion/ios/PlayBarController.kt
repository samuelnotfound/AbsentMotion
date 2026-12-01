package app.absentmotion.ios

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import app.absentmotion.ui.editor.ChromeIcons
import app.absentmotion.ui.editor.PlayBarLayout
import platform.UIKit.UIViewController

interface PlayBarHandler {
    fun perform(action: PlayBarAction)
}

enum class PlayBarAction {
    UNDO, REDO, PREVIOUS, PLAYBACK, NEXT, WORK_START, WORK_END, CLIPBOARD, PREVIEW,
}

class PlayBarModel {
    internal var playing by mutableStateOf(false)
        private set
    internal var canUndo by mutableStateOf(false)
        private set
    internal var canRedo by mutableStateOf(false)
        private set

    fun update(playing: Boolean, canUndo: Boolean, canRedo: Boolean) {
        this.playing = playing
        this.canUndo = canUndo
        this.canRedo = canRedo
    }
}

fun playBarController(model: PlayBarModel, handler: PlayBarHandler): UIViewController =
    ComposeUIViewController {
        val onAction = handler::perform
        MaterialTheme(colorScheme = darkColorScheme()) {
            PlayBarLayout(
                modifier = Modifier.fillMaxSize(),
                background = Color(0xFF1C1E24),
                transportOnly = false,
                undo = { cell -> Cell(cell, ChromeIcons.Undo, "Undo", PlayBarAction.UNDO, onAction, enabled = model.canUndo) },
                redo = { cell -> Cell(cell, ChromeIcons.Redo, "Redo", PlayBarAction.REDO, onAction, enabled = model.canRedo) },
                previous = { cell ->
                    Cell(cell, ChromeIcons.SkipBack, "Previous Marker", PlayBarAction.PREVIOUS, onAction,
                        longAction = PlayBarAction.WORK_START, tint = Color.White)
                },
                playback = { cell ->
                    Cell(cell, if (model.playing) ChromeIcons.Pause else ChromeIcons.PlayRepeat,
                        if (model.playing) "Pause" else "Play", PlayBarAction.PLAYBACK, onAction, tint = Color.White)
                },
                next = { cell ->
                    Cell(cell, ChromeIcons.SkipForward, "Next Marker", PlayBarAction.NEXT, onAction,
                        longAction = PlayBarAction.WORK_END, tint = Color.White)
                },
                clipboard = { cell -> Cell(cell, ChromeIcons.CopyPaste, "Clipboard", PlayBarAction.CLIPBOARD, onAction) },
                preview = { cell -> Cell(cell, ChromeIcons.PreviewMode, "Preview Options", PlayBarAction.PREVIEW, onAction) },
            )
        }
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Cell(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    action: PlayBarAction,
    onAction: (PlayBarAction) -> Unit,
    enabled: Boolean = true,
    longAction: PlayBarAction? = null,
    tint: Color = Color(0xFFF2F3F5),
) {
    Box(
        modifier.alpha(if (enabled) 1f else 0.35f).combinedClickable(
            enabled = enabled,
            onClick = { onAction(action) },
            onLongClick = longAction?.let { { onAction(it) } },
        ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.sizeIn(maxWidth = 24.dp).size(icon.defaultWidth, icon.defaultHeight), tint = tint)
    }
}
