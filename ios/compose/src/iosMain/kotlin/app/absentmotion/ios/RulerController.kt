package app.absentmotion.ios

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.ComposeUIViewController
import app.absentmotion.ui.editor.drawTimeTicks
import app.absentmotion.ui.editor.drawWorkAreaBand
import platform.UIKit.UIViewController
import kotlin.math.ceil

class RulerModel {
    internal var state by mutableStateOf(RulerState())
        private set

    fun update(fps: Int, lastFrame: Int, workStart: Int, workEnd: Int) {
        state = RulerState(fps, lastFrame, workStart, workEnd)
    }
}

internal data class RulerState(val fps: Int = 30, val lastFrame: Int = 0, val workStart: Int = 0, val workEnd: Int = 1)

fun rulerController(model: RulerModel): UIViewController =
    ComposeUIViewController {
        Canvas(Modifier.fillMaxSize()) {
            val state = model.state
            val frameWidth = size.width / (state.lastFrame + 1)
            val dpPerSecond = frameWidth / density * state.fps
            val stride = ceil(3f / dpPerSecond).toInt().coerceIn(1, state.lastFrame.coerceAtLeast(1))
            drawWorkAreaBand(state.workStart * frameWidth, state.workEnd * frameWidth, 0f,
                Color(0xFFFF8F66), Color(0xFF353941))
            drawTimeTicks(state.fps, 0, state.lastFrame / state.fps, state.lastFrame, dpPerSecond,
                Color(0xFFA6ACB8), secondStep = stride) { it * frameWidth }
        }
    }
