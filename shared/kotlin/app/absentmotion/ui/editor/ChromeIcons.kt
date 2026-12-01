package app.absentmotion.ui.editor

import app.absentmotion.ui.HoldName
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.tutorial.tutorialGuard
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.absentmotion.ui.theme.Am

internal const val DimAlpha = 0.35f

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BarButton(
    icon: ImageVector,
    description: String,
    modifier: Modifier,
    enabled: Boolean = true,
    iconSize: DpSize = DpSize(24.dp, 24.dp),
    onLongClick: (() -> Unit)? = null,
    hint: String? = null,
    tint: Color = Color.Unspecified,
    onClick: () -> Unit = {},
) {
    Box(
        modifier.tutorialGuard().alpha(if (enabled) 1f else DimAlpha).then(
            if (!enabled) Modifier else if (onLongClick == null) Modifier.clickable(onClick = onClick) else Modifier.combinedClickable(onLongClick = onLongClick, onClick = onClick),
        ),
        contentAlignment = Alignment.Center,
    ) {
        if (deskLayout && (hint ?: description).isNotEmpty()) {
            app.absentmotion.platform.Hint(hint ?: description) {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Icon(icon, description, Modifier.size(iconSize), tint = if (tint == Color.Unspecified) Am.OnDark else tint)
                    if (onLongClick == null) HoldName(description)
                }
            }
        } else {
            Icon(icon, description, Modifier.size(iconSize), tint = if (tint == Color.Unspecified) Am.OnDark else tint)
            if (onLongClick == null) HoldName(description)
        }
    }
}

@Composable
internal fun LayerParentIcon(modifier: Modifier = Modifier, back: Color = Am.TopBar, ink: Color = Color.White, dot: Color = Am.Accent) {
    Canvas(modifier.size(40.dp, 42.dp)) {
        val d = density
        val line = 1.6f * d
        drawRoundRect(
            ink, Offset(9f * d, 11.5f * d), Size(14f * d, 14f * d), CornerRadius(2.5f * d),
            style = Stroke(line, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.6f * d, 2.6f * d))),
        )
        drawRoundRect(back, Offset(16.5f * d, 18.5f * d), Size(13.5f * d, 13.5f * d), CornerRadius(2.5f * d))
        drawRoundRect(ink, Offset(16.5f * d, 18.5f * d), Size(13.5f * d, 13.5f * d), CornerRadius(2.5f * d), style = Stroke(line))
        val centre = Offset(32.5f * d, 11.5f * d)
        drawCircle(back, 6f * d, centre)
        drawCircle(dot, 6f * d, centre, style = Stroke(line))
        drawCircle(dot, 2.2f * d, centre)
    }
}
