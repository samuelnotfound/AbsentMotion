package app.absentmotion.ui.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.skipBack
import app.absentmotion.editor.skipForward
import app.absentmotion.editor.trimWorkAreaToPlayhead
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.tutorial.tutorialTarget

@Composable
fun PlayBar(state: EditorState, modifier: Modifier = Modifier, transportOnly: Boolean = false) {
    var menuOpen by remember { mutableStateOf(false) }
    PlayBarLayout(
        modifier = modifier,
        background = TimelinePanelColor,
        transportOnly = transportOnly,
        undo = { cell ->
            BarButton(ChromeIcons.Undo, stringResource(R.string.play_undo), cell.tutorialTarget("undo"), enabled = state.canUndo) { state.undo() }
        },
        redo = { cell ->
            BarButton(ChromeIcons.Redo, stringResource(R.string.play_redo), cell.tutorialTarget("redo"), enabled = state.canRedo) { state.redo() }
        },
        previous = { cell ->
            BarButton(ChromeIcons.SkipBack, stringResource(R.string.play_skip_back), cell.tutorialTarget("skip_back"),
                onLongClick = { state.trimWorkAreaToPlayhead(start = true) }, tint = Color.White) { state.skipBack() }
        },
        playback = { cell -> PlaybackControl(state, cell.tutorialTarget("play")) },
        next = { cell ->
            BarButton(ChromeIcons.SkipForward, stringResource(R.string.play_skip_forward), cell.tutorialTarget("skip_forward"),
                onLongClick = { state.trimWorkAreaToPlayhead(start = false) }, tint = Color.White) { state.skipForward() }
        },
        clipboard = { cell ->
            BarButton(ChromeIcons.CopyPaste, stringResource(R.string.play_copy_paste), cell) { menuOpen = true }
        },
        preview = { cell ->
            Box(cell) {
                BarButton(
                    if (state.previewPanelOpen) ChromeIcons.PreviewModeOpen else ChromeIcons.PreviewMode, stringResource(R.string.play_preview_mode), Modifier.fillMaxSize(),
                    iconSize = DpSize(24.dp, 36.dp),
                ) { state.previewPanelOpen = !state.previewPanelOpen }
                if (state.cameraMode && !state.previewPanelOpen) Icon(ChromeIcons.PreviewCamera, null, Modifier.align(Alignment.Center).size(20.dp, 37.dp), tint = Am.Accent)
            }
        },
        popup = { Presence(menuOpen) { CopyPasteMenu(state) { menuOpen = false } } },
    )
}
