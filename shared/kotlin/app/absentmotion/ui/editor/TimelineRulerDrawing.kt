package app.absentmotion.ui.editor

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min

internal val WorkAreaTop = 2.dp
internal val WorkAreaHeight = 13.dp
internal val CacheBarHeight = 3.dp
internal val CacheBarTop = WorkAreaTop + WorkAreaHeight + 2.dp
internal val RulerTicksTop = CacheBarTop + CacheBarHeight + 1.dp
internal val TickWidth = 1.dp
internal val TickShort = 5.dp

internal fun DrawScope.drawWorkAreaBand(startX: Float, endX: Float, left: Float, color: Color, field: Color) {
    val clipLeft = left.coerceIn(0f, size.width)
    clipRect(left = clipLeft, right = size.width, bottom = size.height) {
        val top = WorkAreaTop.toPx()
        val height = WorkAreaHeight.toPx()
        val from = max(startX, clipLeft)
        val to = min(endX, size.width)
        if (to > from) drawRect(field.copy(alpha = 0.48f), Offset(from, top), Size(to - from, height))
        val handle = minOf(8.dp.toPx(), ((endX - startX) / 2).coerceAtLeast(2.dp.toPx()))
        val shape = CornerRadius(2.dp.toPx())
        drawRoundRect(color, Offset(startX, top), Size(handle, height), shape)
        drawRoundRect(color, Offset(endX - handle, top), Size(handle, height), shape)
    }
}

internal fun DrawScope.drawTimeTicks(
    fps: Int,
    firstSecond: Int,
    lastSecond: Int,
    lastFrame: Int,
    dpPerSecond: Float,
    color: Color,
    secondStep: Int = 1,
    frameX: (Int) -> Float,
) {
    val step = (1..fps).firstOrNull { fps % it == 0 && it * dpPerSecond / fps >= 3f } ?: fps
    for (second in firstSecond..lastSecond step secondStep) for (i in 0 until fps step step) {
        val frame = second * fps + i
        if (frame > lastFrame) return
        val height = when {
            i == 0 -> 18.dp
            i * 2 == fps -> 12.dp
            else -> TickShort
        }
        drawRect(color.copy(alpha = if (i == 0 || i * 2 == fps) 0.78f else 0.58f),
            Offset(frameX(frame), RulerTicksTop.toPx()), Size(TickWidth.toPx(), height.toPx()))
    }
}
