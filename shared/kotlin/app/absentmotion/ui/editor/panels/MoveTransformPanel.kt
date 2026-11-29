package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.theme.pressShape
import app.absentmotion.ui.editor.deskSp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.KeypadField
import app.absentmotion.editor.KeypadRequest
import app.absentmotion.engine.SnapGuide
import app.absentmotion.editor.centred
import app.absentmotion.editor.chain
import app.absentmotion.editor.place
import app.absentmotion.editor.setPivot
import app.absentmotion.editor.PIVOT_LIMIT
import app.absentmotion.editor.map
import app.absentmotion.model.Pt
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.ChromeIcons
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.editor.rememberHaptic
import app.absentmotion.ui.theme.Am
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import androidx.compose.ui.res.stringResource
import app.absentmotion.R
import app.absentmotion.ui.HoldName

@Composable
internal fun MoveTransformPanel(state: EditorState, layer: Layer, tab: Int, turn: Turn?, modifier: Modifier = Modifier, onFlip: (() -> Unit)? = null) {
    Box(modifier) {
        when (tab) {
            0 -> PositionTab(state, layer, onFlip, rulers = state.settings.positionRulers(layer.positionDimensionsSeparated))
            1, 3 -> when {
                turn == null -> RotationTab(state, layer)
                state.settings.rotateFree -> TurnTab(state, layer, turn)
                else -> AxesTab(state, layer, turn)
            }
            2 -> if (layer.kind == "camera") CameraSizeTab(state, layer) else SizeTab(state, layer)
            4 -> SkewTab(state, layer)
            else -> PivotTab(state, layer, onFlip)
        }
    }
}

private val transformAxisOrder = listOf(0, 1, 2)

private fun EditorState.inlineComponent(ref: PropRef): Int? =
    inlineProperty?.takeIf { it.copy(component = null) == ref }?.component

@Composable
private fun PositionTab(state: EditorState, layer: Layer, onFlip: (() -> Unit)?, rulers: Boolean) {
    val at = layer.location
    val spatial = layer.uses3D
    val separated = layer.positionDimensionsSeparated
    val focus = state.inlineComponent(PropRef.Location)
    var activeAxis by remember(layer.id, spatial, focus, separated) {
        val axis = if (separated) state.inlineTransformAxis else focus ?: 0
        mutableIntStateOf(axis.coerceIn(0, if (spatial) 2 else 1))
    }
    SideEffect { state.inlineTransformAxis = activeAxis }
    val depth = spatial && activeAxis == 2
    fun colour(which: Int): Color {
        val active = if (separated || depth) activeAxis == which else which < 2
        return if (active) Am.Accent else Am.OnDark
    }
    val axis by rememberUpdatedState(activeAxis)
    fun openKeypad(active: Int) {
        activeAxis = active
        val axes = when {
            separated -> listOf(active)
            spatial -> transformAxisOrder
            else -> listOf(0, 1)
        }
        val fields = axes.map { KeypadField("XYZ"[it].toString(), at[it]) }
        state.keypad = KeypadRequest(fields, axes.indexOf(active)) { values ->
            state.editSelected { current ->
                val position = current.location.copyOf()
                axes.forEachIndexed { index, component -> position[component] = values[index] }
                current.withTransform("location", *position)
            }
        }
    }
    val others by produceState(emptyList<SnapOther>(), layer.id, state.selectedScene.layers, state.timeMs, state.playing) {
        if (state.playing) return@produceState
        kotlinx.coroutines.delay(120)
        value = state.selectedScene.layers.filter { it.id != layer.id && it.kind != "audio" && it.activeAt(state.selectedSampleMs) }.map { o ->
            val at = state.selectedScene.place(o, state.selectedSampleMs)
            SnapOther(at.x, at.y, state.engine.layerBounds(o.id, state.timeMs))
        }
    }
    val box by produceState<FloatArray?>(null, layer.node, state.timeMs, state.playing) { if (!state.playing) value = state.engine.layerBounds(layer.id, state.timeMs) }
    val start by rememberUpdatedState { state.selectedScene.snapAxesFor(layer, state.selectedSampleMs, box, others) }
    val now by rememberUpdatedState(layer)
    val tick = rememberHaptic(state)
    DisposableEffect(Unit) { onDispose { state.snapGuides = emptyList() } }
    val timing = remember { LongArray(2) }
    val context = androidx.compose.ui.platform.LocalContext.current
    Box(
        Modifier.fillMaxSize().then(if (rulers) Modifier else Modifier.holdAndDoubleTap(timing, FlipSlop, onFlip).pointerInput(state) {
            var axes = SnapAxis(emptyList()) to SnapAxis(emptyList())
            var origin = now.location
            var travel = Offset.Zero
            var shown = Offset.Zero
            var straight = TrackpadAlignment()
            var dragAxis: Int? = null
            var scale = 1f
            fun done() { state.snapGuides = emptyList(); state.endGesture(); rulerTip(context) }
            detectDragGestures(
                onDragStart = {
                    scale = if (timing.heldBeforeMoving(android.os.SystemClock.uptimeMillis(), viewConfiguration.longPressTimeoutMillis)) FINE_FACTOR else 1f
                    axes = if (state.playing) SnapAxis(emptyList()) to SnapAxis(emptyList()) else start()
                    origin = now.location; travel = Offset.Zero; shown = Offset.Zero; straight = TrackpadAlignment()
                    dragAxis = axis.takeIf { it == 2 || now.positionDimensionsSeparated }
                    state.snapGuides = if (dragAxis == 2 || state.playing) emptyList() else axes.first.guidesAt(0f) + axes.second.guidesAt(0f)
                },
                onDragEnd = ::done, onDragCancel = ::done,
            ) { change, drag ->
                change.consume()
                travel += drag / density * scale
                if (dragAxis == 2) {
                    state.editSelected(key = "move-z") { l -> l.withTransform("location", l.location[0], l.location[1], origin[2] - travel.y) }
                    return@detectDragGestures
                }
                val aligned = when (dragAxis) {
                    0 -> Offset(travel.x, 0f)
                    1 -> Offset(0f, travel.y)
                    else -> if (state.playing) travel else straight.constrain(travel)
                }
                val snapped = if (state.playing) aligned else Offset(
                    if (aligned.x == 0f) 0f else axes.first.map(aligned.x),
                    if (aligned.y == 0f) 0f else axes.second.map(aligned.y),
                )
                val step = snapped - shown
                shown = snapped
                val guides = if (state.playing) emptyList() else axes.first.guidesAt(snapped.x) + axes.second.guidesAt(snapped.y)
                if (guides.any { it !in state.snapGuides }) tick(HapticFeedbackType.SegmentTick)
                state.snapGuides = if (state.playing) emptyList() else guides
                if (step != Offset.Zero) state.editSelected(key = "move") { l ->
                    val x = if (dragAxis == 1) l.location[0] else origin[0] + snapped.x
                    val y = if (dragAxis == 0) l.location[1] else origin[1] + snapped.y
                    l.withTransform("location", x, y, l.location[2])
                }
            }
        }),
    ) {
        if (rulers) {
            TransformRulers(
                state, ::colour, { formatFixed(at[it], 2) }, ::openKeypad, onSelect = { activeAxis = it }, depthEnabled = spatial,
                activeAxis = activeAxis.takeIf { separated },
                keyed = { layer.onKeyframe(PropRef.Location.copy(component = it)) },
                fieldWidth = 180.px, fieldHeight = 78.px,
                onDrag = { which, amount ->
                    state.editSelected(key = "position-$which") { l ->
                        val v = l.location.copyOf().also { it[which] += amount }
                        l.withTransform("location", *v)
                    }
                },
                onReset = { which ->
                    state.editSelected { l ->
                        val home = state.selectedScene.centred(l, state.selectedSampleMs).location
                        val v = l.location.copyOf().also { it[which] = home[which] }
                        l.withTransform("location", *v)
                    }
                },
            )
        } else {
            TrackpadCorners()
            Box(if (deskLayout) Modifier.fillMaxWidth().height(app.absentmotion.ui.editor.PanelHeight) else Modifier.matchParentSize(), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val hint = when {
                        depth -> stringResource(R.string.drag_to_move_along_z)
                        separated -> stringResource(R.string.position_drag_axis, "XYZ"[activeAxis].toString())
                        else -> stringResource(R.string.drag_here_to_move_the_layer)
                    }
                    TrackpadHint(hint, Modifier)
                    if (onFlip != null && !depth) FlipHint(stringResource(R.string.transform_double_tap_pivot))
                }
            }
            AxisFields(layer.uses3D, { formatFixed(at[it], 2) }, ::colour, { activeAxis = it }, ::openKeypad,
                Modifier.align(Alignment.TopCenter).padding(top = 17.px), depthVisible = true, width = 167.px, height = 78.px)
        }
    }
}

@Composable
private fun AxisFields(
    spatial: Boolean, value: (Int) -> String, colour: (Int) -> Color, onSelect: (Int) -> Unit, onType: (Int) -> Unit,
    modifier: Modifier = Modifier, depthVisible: Boolean = spatial,
    width: Dp = 153.px, height: Dp = 70.px,
) {
    Column(modifier) {
        Row {
            Row(Modifier.width(width * 2).height(height).clip(PanelShape).background(Am.Field)) {
                ValueCell(value(0), colour(0), Modifier.weight(1f), "X", { onSelect(0) }) { onType(0) }
                ValueCell(value(1), colour(1), Modifier.weight(1f), "Y", { onSelect(1) }) { onType(1) }
            }
            if (depthVisible) {
                Spacer(Modifier.width(20.px))
                NumberBox(value(2), if (spatial) colour(2) else Am.OnDarkDim,
                    Modifier.width(width).height(height).alpha(if (spatial) 1f else 0.55f),
                    fontSize = 10.5f, onSelect = { onSelect(2) }, onType = if (spatial) { { onType(2) } } else null)
            }
        }
        Row(Modifier.height(23.px)) {
            Caption("X", Modifier.width(width).fillMaxHeight())
            Caption("Y", Modifier.width(width).fillMaxHeight())
            if (depthVisible) {
                Spacer(Modifier.width(20.px))
                Caption("Z", Modifier.width(width).fillMaxHeight().alpha(if (spatial) 1f else 0.55f))
            }
        }
    }
}

@Composable
private fun ValueCell(text: String, color: Color, modifier: Modifier, label: String? = null, onSelect: () -> Unit = {}, onType: () -> Unit) {
    Box(modifier.fillMaxHeight().typeOnDoubleTap(onSelect = onSelect, onType = onType).semantics(mergeDescendants = true) { if (label != null) contentDescription = "$label, $text" }, contentAlignment = Alignment.Center) {
        Text(text, color = color, fontSize = deskSp(10.5f), maxLines = 1, softWrap = false)
    }
}

internal class SnapOther(val x: Float, val y: Float, val bounds: FloatArray?)

internal class Snap(val distance: Float, val guide: SnapGuide)

internal fun Scene.snapAxesFor(layer: Layer, timeMs: Int, mine: FloatArray?, others: List<SnapOther>): Pair<SnapAxis, SnapAxis> {
    val world = place(layer, timeMs)
    val parent = chain(layer).getOrNull(1)?.let { place(it, timeMs) }
    val tilted = layer.rendersIn3D && chain(layer).drop(1).takeWhile { it.rendersIn3D }
        .any { up -> up.uses3D && up.at(timeMs, fps).tilt.any { it % 360f != 0f } }
    if (parent != null && (parent.rot % 360f != 0f || tilted)) return SnapAxis(emptyList()) to SnapAxis(emptyList())
    return snapAxes(width.toFloat(), height.toFloat(), floatArrayOf(world.x, world.y), mine, others, parent?.sx ?: 1f, parent?.sy ?: 1f, canvasEdges = true)
}

internal class SnapScene(val id: Long, val mine: FloatArray?, val others: List<SnapOther>)

internal suspend fun EditorState.snapScene(id: Long): SnapScene {
    val ms = sampleMs
    val others = scene.layers.filter { it.id != id && it.kind != "audio" && it.activeAt(ms) }.map { o ->
        val at = scene.place(o, ms)
        SnapOther(at.x, at.y, engine.layerBounds(o.id, timeMs))
    }
    return SnapScene(id, engine.layerBounds(id, timeMs), others)
}

internal fun Scene.previewSnapAxes(layer: Layer, timeMs: Int, from: SnapScene, threshold: Float): Pair<SnapAxis, SnapAxis> {
    val world = place(layer, timeMs)
    return snapAxes(width.toFloat(), height.toFloat(), floatArrayOf(world.x, world.y), from.mine, from.others, 1f, 1f, threshold)
}

internal fun snapAxes(width: Float, height: Float, at: FloatArray, mine: FloatArray?, others: List<SnapOther>, sx: Float, sy: Float, threshold: Float = 25f, canvasEdges: Boolean = false): Pair<SnapAxis, SnapAxis> {
    val xs = arrayListOf(Snap((width / 2 - at[0]) / sx, SnapGuide(true, width / 2, true)))
    val ys = arrayListOf(Snap((height / 2 - at[1]) / sy, SnapGuide(false, height / 2, true)))
    if (canvasEdges && mine != null) {
        for ((axis, extent) in listOf(width, height).withIndex()) {
            val from = mine[axis]
            val to = mine[axis + 2]
            val unit = if (axis == 0) sx else sy
            val stops = if (axis == 0) xs else ys
            stops += Snap(-from / unit, SnapGuide(axis == 0, 0f, true))
            stops += Snap((extent - to) / unit, SnapGuide(axis == 0, extent, true))
            stops += Snap((extent - from - to) / (2f * unit), SnapGuide(axis == 0, extent / 2, true))
        }
    }
    for (o in others) {
        xs += Snap((o.x - at[0]) / sx, SnapGuide(true, o.x, false))
        ys += Snap((o.y - at[1]) / sy, SnapGuide(false, o.y, false))
        val b = o.bounds ?: continue
        if (mine == null) continue
        for (axis in 0..1) for (theirs in intArrayOf(axis, axis + 2)) for (own in intArrayOf(axis, axis + 2)) {
            (if (axis == 0) xs else ys) += Snap((b[theirs] - mine[own]) / (if (axis == 0) sx else sy), SnapGuide(axis == 0, b[theirs], false))
        }
    }
    return SnapAxis(xs, threshold) to SnapAxis(ys, threshold)
}

internal class TrackpadAlignment {
    private var direction = 0

    fun constrain(point: Offset): Offset {
        val x = abs(point.x)
        val y = abs(point.y)
        if (direction == 0 && maxOf(x, y) >= 6f) {
            direction = when {
                y <= x * 0.20f -> 1
                x <= y * 0.20f -> 2
                else -> -1
            }
        }
        if (direction == 1 && y > maxOf(10f, x * 0.25f) || direction == 2 && x > maxOf(10f, y * 0.25f)) direction = -1
        return when (direction) {
            1 -> Offset(point.x, 0f)
            2 -> Offset(0f, point.y)
            else -> point
        }
    }
}

internal class SnapAxis(snaps: List<Snap>, private val threshold: Float = 25f) {
    private val stops: List<Pair<Float, List<SnapGuide>>> = snaps.filter { it.distance.isFinite() }.sortedBy { it.distance }
        .fold(mutableListOf<Pair<Float, MutableList<SnapGuide>>>()) { out, snap ->
            val last = out.lastOrNull()
            if (last != null && snap.distance - last.first <= SAME) last.second += snap.guide else out += snap.distance to mutableListOf(snap.guide)
            out
        }

    fun map(travel: Float): Float {
        if (travel.isNaN()) return 0f
        val sign = if (travel < 0) -1f else 1f
        val far = abs(travel)
        var held = 0f
        stops.firstOrNull { abs(it.first) <= SAME }?.let { (at, _) ->
            if (far <= threshold / 2) return at
            held = threshold / 2
        }
        val ahead = stops.filter { it.first * sign > SAME }.map { it.first }.sortedBy { abs(it) }
        for (at in ahead) {
            val reached = abs(at) + held
            if (far < reached) break
            if (far <= reached + threshold) return at
            held += threshold
        }
        return sign * (far - held)
    }

    fun guidesAt(distance: Float): List<SnapGuide> = stops.firstOrNull { abs(it.first - distance) <= SAME }?.second ?: emptyList()

    private companion object {
        const val SAME = 0.01f
    }
}

@Composable
internal fun TrackpadCorners() {
    Canvas(Modifier.fillMaxSize()) {
        val inset = 24.5f.px.toPx()
        val right = size.width - inset
        val bottom = size.height - inset
        corner(inset, inset, 1f, 1f)
        corner(right, inset, -1f, 1f)
        corner(inset, bottom, 1f, -1f)
        corner(right, bottom, -1f, -1f)
    }
}

private fun DrawScope.corner(x: Float, y: Float, dx: Float, dy: Float) {
    val length = 25.px.toPx()
    val radius = 9.px.toPx()
    val mark = Path().apply {
        moveTo(x, y + dy * length)
        lineTo(x, y + dy * radius)
        quadraticTo(x, y, x + dx * radius, y)
        lineTo(x + dx * length, y)
    }
    drawPath(mark, PanelCaption, style = Stroke(3.px.toPx(), cap = StrokeCap.Round))
}

@Composable
private fun RotationTab(state: EditorState, layer: Layer) {
    val angle = layer.rotation
    RotationDial(
        state, angle, Modifier.fillMaxSize(),
        onDelta = { delta -> state.editSelected(key = "rotate") { l -> l.withRotation(l.rotation + delta) } },
        onReset = { state.editSelected { it.withRotation(0f) } },
    ) {
        Box(
            Modifier.align(Alignment.Center).height(140.px).widthIn(min = 267.px).clip(PanelShape).background(Am.Field).typeOnDoubleTap {
                state.keypad = KeypadRequest(listOf(KeypadField(ROTATION_LABEL, angle, "\u00B0")), 0) { v ->
                    state.editSelected { it.withRotation(v[0]) }
                }
            }.padding(horizontal = 24.px),
            contentAlignment = Alignment.Center,
        ) {
            Text(formatFixed(angle, 1).removeSuffix(".0") + "º", color = Am.Accent, fontSize = 32.5.sp, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun RotationDial(
    state: EditorState, angle: Float, modifier: Modifier,
    onDelta: (Float) -> Unit, onReset: () -> Unit, content: @Composable BoxScope.() -> Unit = {},
) {
    val update by rememberUpdatedState(onDelta)
    val reset by rememberUpdatedState(onReset)
    val timing = remember { LongArray(2) }
    val context = androidx.compose.ui.platform.LocalContext.current
    Box(
        modifier.holdAndDoubleTap(timing) { reset() }.pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val centre = Offset(size.width / 2f, size.height / 2f)
                var last = dialAngle(down.position - centre)
                var fine: Boolean? = null
                drag(down.id) { change ->
                    if (fine == null && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) fine = timing.heldBeforeMoving(change.uptimeMillis, viewConfiguration.longPressTimeoutMillis)
                    val now = dialAngle(change.position - centre)
                    var delta = now - last
                    if (delta > 180f) delta -= 360f else if (delta < -180f) delta += 360f
                    last = now
                    change.consume()
                    if (fine == true) delta *= FINE_FACTOR
                    if (delta != 0f) update(delta)
                }
                state.endGesture()
                if (fine != null) rulerTip(context)
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val centre = Offset(size.width / 2f, size.height / 2f)
            val radius = minOf(227.px.toPx(), size.minDimension * 0.39f)
            drawCircle(Am.Well, radius, centre, style = Stroke(7.px.toPx()))
            drawArc(
                PanelGreen, startAngle = 0f, sweepAngle = -(angle % 360f), useCenter = false,
                topLeft = centre - Offset(radius, radius), size = Size(radius * 2, radius * 2), style = Stroke(6.px.toPx()),
            )
            val radians = Math.toRadians(angle.toDouble())
            val knob = centre + Offset((radius * cos(radians)).toFloat(), (-radius * sin(radians)).toFloat())
            val knobRadius = minOf(49.px.toPx(), radius * 0.22f)
            drawCircle(Color.Black.copy(alpha = 0.25f), knobRadius, knob + Offset(0f, 2.px.toPx()))
            drawCircle(Am.OnDark, knobRadius, knob)
        }
        content()
    }
}

private const val ROTATION_LABEL = ""

private fun dialAngle(fromCentre: Offset): Float = Math.toDegrees(atan2(-fromCentre.y, fromCentre.x).toDouble()).toFloat()

internal class Sides(val x: Float, val y: Float, val upright: Boolean)

internal fun sidesOf(q: FloatArray): Sides {
    val dx = q[2] - q[0]
    val dy = q[3] - q[1]
    return Sides(hypot(dx, dy), hypot(q[6] - q[0], q[7] - q[1]), abs(dy) > abs(dx) * 1.001f)
}

private class BoxAt(val sides: Sides, val sx: Float, val sy: Float)

@Composable
private fun layerBox(state: EditorState, layer: Layer): Pair<BoxAt?, Pair<Float, Float>?> {
    val measured by produceState<BoxAt?>(null, layer.node, state.sampleMs, state.playing) {
        if (!state.playing) value = state.engine.layerQuad(layer.id, state.sampleMs)?.let { q -> BoxAt(sidesOf(q), layer.scale[0], layer.scale[1]) }
    }
    return measured to measured?.let { m ->
        val x = m.sides.x * if (m.sx != 0f) abs(layer.scale[0] / m.sx) else 1f
        val y = m.sides.y * if (m.sy != 0f) abs(layer.scale[1] / m.sy) else 1f
        if (m.sides.upright) y to x else x to y
    }
}

@Composable
internal fun TransformSummary(state: EditorState, layer: Layer, modifier: Modifier) {
    val at = layer.location
    val box = if (layer.kind == "camera") null else layerBox(state, layer).second
    val rows = listOfNotNull(
        R.string.a11y_tab_move to "X ${formatFixed(at[0], 2)}   Y ${formatFixed(at[1], 2)}   Z ${formatFixed(at[2], 2)}",
        R.string.a11y_tab_rotate to formatFixed(layer.rotation, 1) + "º",
        box?.let { R.string.panel_size to "W ${formatFixed(it.first, 1)}   H ${formatFixed(it.second, 1)}" },
        R.string.a11y_tab_skew to "X ${formatFixed(layer.skew[0], 1)}º   Y ${formatFixed(layer.skew[1], 1)}º",
        if (layer.kind == "camera") null else R.string.a11y_tab_pivot to "X ${formatFixed(layer.pivot[0], 2)}   Y ${formatFixed(layer.pivot[1], 2)}",
    )
    Column(modifier.clipToBounds().padding(horizontal = 16.dp, vertical = 10.dp)) {
        for ((label, value) in rows) Row(Modifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(label), color = Am.OnDarkDim, fontSize = 13.sp, maxLines = 1)
            Text(value, Modifier.weight(1f), color = Am.OnDark, fontSize = 13.sp, maxLines = 1, softWrap = false, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
    }
}

@Composable
private fun SpatialSizeTab(state: EditorState, layer: Layer) {
    val axis = state.inlineTransformAxis.coerceIn(0, 2)
    val separated = layer.scaleDimensionsSeparated
    val values = layer.scale
    fun select(which: Int) { state.inlineTransformAxis = which }
    val drag = remember(layer.id) { FloatArray(4) }
    fun change(which: Int, value: Float, key: Any? = null, start: FloatArray? = null) {
        state.editSelected(key) { current ->
            current.withScaleOnAxis(which, value.coerceIn(-1000f, 1000f), start ?: current.scale)
        }
    }
    fun type(which: Int) {
        select(which)
        state.keypad = KeypadRequest(listOf(KeypadField("XYZ"[which].toString(), values[which] * 100f, "%")), 0) {
            change(which, it[0] / 100f)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            TransformRulers(state, { if (axis == it || layer.scaleLinked && !separated) Am.Accent else Am.OnDark },
                { formatFixed(values[it] * 100f, 1) + "%" }, ::type, ::select,
                { which, dx ->
                    drag[3] += dx / 100f
                    change(which, drag[which] + drag[3], "size-axis-$which", drag.copyOf(3))
                },
                { which -> change(which, 1f) }, activeAxis = axis.takeIf { separated },
                keyed = { layer.onKeyframe(PropRef.Scale.copy(component = it)) },
                onStart = { which ->
                    select(which)
                    (state.selected?.scale?.takeIf { it.size == 3 } ?: values).copyInto(drag, endIndex = 3)
                    drag[3] = 0f
                })
        }
        Box(Modifier.align(Alignment.CenterHorizontally).size(26.dp).clip(PanelShape)
            .clickable { state.editSelected { it.withScaleLinked(!it.scaleLinked) } }, contentAlignment = Alignment.Center) {
            PanelIcon(if (layer.scaleLinked) PanelIcons.Link else PanelIcons.Unlink, Am.OnDark, size = 18.dp,
                description = stringResource(R.string.a11y_keep_proportions))
        }
    }
}

@Composable
private fun SizeTab(state: EditorState, layer: Layer) {
    if (layer.uses3D) {
        SpatialSizeTab(state, layer)
        return
    }
    val linked = layer.scaleLinked
    val (measured, box) = layerBox(state, layer)
    val upright = measured?.sides?.upright == true
    val separated = layer.scaleDimensionsSeparated
    val focus = state.inlineComponent(PropRef.Scale)
    var active by remember(layer.id, focus, upright, separated) {
        val axis = if (separated) state.inlineTransformAxis.coerceIn(0, 1) else 0
        mutableIntStateOf(if (upright && separated) 1 - axis else axis)
    }
    if (separated) SideEffect { state.inlineTransformAxis = if (upright) 1 - active else active }
    val percent = state.editingGroupMember
    val (boxW, boxH) = if (percent) abs(layer.scale[0]) * 100f to abs(layer.scale[1]) * 100f else box ?: (0f to 0f)
    val unit = if (percent) "%" else ""
    fun Layer.updateScale(x: Float, y: Float): Layer = withTransform("scale", x, y)

    fun stretch(factor: Float, isWidth: Boolean, key: Any? = null) = state.editSelected(key) { l ->
        val s = l.scale
        val first = isWidth != upright
        l.updateScale(if (first || linked) s[0] * factor else s[0], if (!first || linked) s[1] * factor else s[1])
    }
    val drag = remember { floatArrayOf(1f, 1f, 0f) }
    fun resize(isWidth: Boolean, key: Any) = state.editSelected(key) { l ->
        val first = isWidth != upright
        val ref = if (linked) maxOf(abs(drag[0]), abs(drag[1])) else abs(drag[if (first) 0 else 1])
        val factor = RulerMath.scale(ref, drag[2]) / ref.coerceAtLeast(1e-4f)
        val fromZero = if (ref < 1e-4f) (drag[2] * 0.01f).coerceAtLeast(0f) else null
        val s = l.scale
        l.updateScale(if (first || linked) fromZero ?: (drag[0] * factor) else s[0], if (!first || linked) fromZero ?: (drag[1] * factor) else s[1])
    }
    val widthLabel = stringResource(R.string.transform_width)
    val heightLabel = stringResource(R.string.transform_height)
    fun openKeypad(isWidth: Boolean) {
        active = if (isWidth) 0 else 1
        val old = if (isWidth) boxW else boxH
        if ((!percent && box == null) || !(old > 0f)) return
        val field = KeypadField(if (isWidth) widthLabel else heightLabel, old, unit)
        state.keypad = KeypadRequest(listOf(field), 0) { v -> if (v[0] > 0f) stretch(v[0] / old, isWidth) }
    }
    fun colour(which: Int) = if (active == which || linked && !separated) Am.Accent else Am.OnDark

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.TopCenter).padding(top = 42.px)) {
            Row {
                NumberBox(formatFixed(boxW, 1) + unit, colour(0), Modifier.width(177.px).height(70.px), onSelect = { active = 0 }) { openKeypad(true) }
                Spacer(Modifier.width(14.px))
                Box(
                    Modifier.size(70.px).clip(PanelShape).background(Am.Inactive).clickable { state.editSelected { it.withScaleLinked(!it.scaleLinked) } },
                    contentAlignment = Alignment.Center,
                ) {
                    PanelIcon(if (linked) PanelIcons.Link else PanelIcons.Unlink, Am.OnDark, size = 58.px, description = stringResource(R.string.a11y_keep_proportions))
                    HoldName(stringResource(R.string.a11y_keep_proportions))
                }
                Spacer(Modifier.width(14.px))
                NumberBox(formatFixed(boxH, 1) + unit, colour(1), Modifier.width(177.px).height(70.px), onSelect = { active = 1 }) { openKeypad(false) }
            }
            Row(Modifier.height(23.px)) {
                Caption(widthLabel, Modifier.width(177.px).fillMaxHeight())
                Spacer(Modifier.width(98.px))
                Caption(heightLabel, Modifier.width(177.px).fillMaxHeight())
            }
        }
        for (which in if (linked) 0..0 else 0..1) {
            key(linked, which) {
                RulerSpinner(
                    colour(which),
                    onDrag = { dx -> drag[2] += dx; resize(which == 0, "size-$which") },
                    onEnd = { state.endGesture() },
                    modifier = when {
                        linked -> Modifier.padding(top = 160.px).fillMaxWidth().height(378.px)
                        which == 0 -> Modifier.padding(top = 137.px).fillMaxWidth().height(194.px)
                        else -> Modifier.padding(top = 345.px).fillMaxWidth().height(193.px)
                    },
                    onStart = {
                        active = which
                        state.selected?.scale?.let { drag[0] = it[0]; drag[1] = it[1] }
                        drag[2] = 0f
                    },
                    onReset = {
                        state.editSelected { l ->
                            val s = l.scale
                            l.updateScale(if (linked || which == 0) 1f else s[0], if (linked || which == 1) 1f else s[1])
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun SkewTab(state: EditorState, layer: Layer) {
    val focus = state.inlineComponent(PropRef.Skew)
    var active by remember(layer.id, focus) { mutableIntStateOf(focus ?: 0) }
    if (focus != null) SideEffect { state.inlineTransformAxis = active }
    val skew = layer.skew
    val xSkew = stringResource(R.string.transform_x_skew)
    val ySkew = stringResource(R.string.transform_y_skew)
    fun openKeypad(which: Int) {
        active = which
        val fields = listOf(KeypadField(xSkew, skew[0], "\u00B0"), KeypadField(ySkew, skew[1], "\u00B0"))
        state.keypad = KeypadRequest(fields, which) { v -> state.editSelected { it.withSkew(v[0], v[1]) } }
    }
    fun colour(which: Int) = if (active == which) Am.Accent else Am.OnDark

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.TopCenter).padding(top = 42.px)) {
            Row {
                NumberBox(formatFixed(skew[0], 1) + "º", colour(0), Modifier.width(177.px).height(70.px), onSelect = { active = 0 }) { openKeypad(0) }
                Spacer(Modifier.width(14.px))
                NumberBox(formatFixed(skew[1], 1) + "º", colour(1), Modifier.width(177.px).height(70.px), onSelect = { active = 1 }) { openKeypad(1) }
            }
            Row(Modifier.height(23.px)) {
                Caption(xSkew, Modifier.width(177.px).fillMaxHeight())
                Spacer(Modifier.width(14.px))
                Caption(ySkew, Modifier.width(177.px).fillMaxHeight())
            }
        }
        for (which in 0..1) {
            RulerSpinner(
                colour(which),
                onDrag = { dx ->
                    val d = dx * DEGREES_PER_DP
                    state.editSelected(key = "skew-$which") { l ->
                        val s = l.skew
                        l.withSkew(if (which == 0) s[0] + d else s[0], if (which == 1) s[1] + d else s[1])
                    }
                },
                onEnd = { state.endGesture() },
                modifier = Modifier.padding(top = (if (which == 0) 137 else 345).px).fillMaxWidth().height((if (which == 0) 194 else 193).px),
                onStart = { active = which },
                onReset = { state.editSelected { l -> l.skew.let { s -> l.withSkew(if (which == 0) 0f else s[0], if (which == 1) 0f else s[1]) } } },
            )
        }
    }
}

private const val DEGREES_PER_DP = 0.25f
private const val AXIS_DEGREES_PER_DP = 0.5f


internal class PivotFrame(val world: android.graphics.Matrix, val box: FloatArray?) {
    fun local(at: Pt, v: Pt): Pt? {
        val o = world.map(at)
        val a = world.map(Pt(at.x + 1f, at.y)) - o
        val b = world.map(Pt(at.x, at.y + 1f)) - o
        val det = a.x * b.y - a.y * b.x
        if (!(abs(det) > 1e-6f) || !det.isFinite()) return null
        return Pt((v.x * b.y - v.y * b.x) / det, (a.x * v.y - a.y * v.x) / det)
    }
}

internal fun pivotFrame(matrix: FloatArray, quad: FloatArray?): PivotFrame {
    val world = android.graphics.Matrix().apply { setValues(matrix.copyOfRange(0, 9)) }
    val inverse = android.graphics.Matrix()
    if (quad == null || !world.invert(inverse)) return PivotFrame(world, null)
    val local = quad.copyOf().also { inverse.mapPoints(it) }
    val xs = floatArrayOf(local[0], local[2], local[4], local[6])
    val ys = floatArrayOf(local[1], local[3], local[5], local[7])
    return PivotFrame(world, floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max()))
}

@Composable
private fun PivotTab(state: EditorState, layer: Layer, onFlip: (() -> Unit)?) {
    val saved = layer.pivot
    val spatial = layer.uses3D
    val at = if (spatial) saved else floatArrayOf(saved[0], saved[1], 0f)
    val focus = state.inlineComponent(PropRef.Pivot)
    var activeAxis by remember(layer.id, spatial, focus) { mutableIntStateOf(focus ?: 0) }
    if (focus != null) SideEffect { state.inlineTransformAxis = activeAxis }
    val frame by produceState<PivotFrame?>(null, layer.id, layer.node, state.timeMs, state.playing, state.cameraMode, state.editorCamera) {
        if (state.playing) return@produceState
        val m = state.engine.layerMatrix(layer.id, state.timeMs)
        value = m?.let { pivotFrame(it, state.engine.layerQuad(layer.id, state.timeMs)) }
    }
    val now by rememberUpdatedState(layer)
    val seen by rememberUpdatedState(frame)
    DisposableEffect(state) {
        state.pivotEditing = true
        onDispose { state.pivotEditing = false }
    }
    fun openKeypad(active: Int) {
        val axes = if (spatial) transformAxisOrder else listOf(0, 1)
        val fields = axes.map { axis -> KeypadField("XYZ"[axis].toString(), at[axis], min = -PIVOT_LIMIT, max = PIVOT_LIMIT) }
        state.keypad = KeypadRequest(fields, axes.indexOf(active)) { v ->
            if (spatial) state.setPivot(v[0], v[1], z = v[2]) else state.setPivot(v[0], v[1])
        }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val timing = remember { LongArray(2) }
    Box(
        Modifier.fillMaxSize().holdAndDoubleTap(timing, FlipSlop, onFlip).pointerInput(state) {
            var origin = floatArrayOf(0f, 0f, 0f)
            var travel = Offset.Zero
            var scale = 1f
            fun done() { state.endGesture(); rulerTip(context) }
            detectDragGestures(
                onDragStart = {
                    scale = if (timing.heldBeforeMoving(android.os.SystemClock.uptimeMillis(), viewConfiguration.longPressTimeoutMillis)) FINE_FACTOR else 1f
                    origin = now.pivot
                    travel = Offset.Zero
                },
                onDragEnd = ::done, onDragCancel = ::done,
            ) { change, drag ->
                change.consume()
                travel += drag / density * scale
                if (activeAxis == 2 && spatial) {
                    state.setPivot(origin[0], origin[1], "pivot-pad", z = origin[2] + travel.x)
                } else {
                    val local = if (state.editingGroupMember) Pt(travel.x, travel.y)
                        else seen?.local(Pt(origin[0], origin[1]), Pt(travel.x, travel.y)) ?: return@detectDragGestures
                    state.setPivot(origin[0] + local.x, origin[1] + local.y, "pivot-pad")
                }
            }
        },
    ) {
        TrackpadCorners()
        Column(Modifier.align(Alignment.Center).padding(bottom = 150.px), horizontalAlignment = Alignment.CenterHorizontally) {
            TrackpadHint(stringResource(if (spatial && activeAxis == 2) R.string.drag_to_move_along_z else R.string.drag_here_to_move_the_pivot), Modifier)
            if (onFlip != null) FlipHint(stringResource(R.string.transform_double_tap_layer))
        }
        AxisFields(spatial, { formatFixed(at[it], 2) }, { if (activeAxis == it) Am.Accent else Am.OnDark },
            { activeAxis = it }, ::openKeypad, Modifier.align(Alignment.TopCenter).padding(top = 17.px))
        val box = frame?.box
        val names = PivotCells.map { stringResource(it) }
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 40.px)) {
            for (row in 0..2) {
                Row {
                    for (col in 0..2) {
                        val x = box?.let { it[0] + (it[2] - it[0]) * col / 2f }
                        val y = box?.let { it[1] + (it[3] - it[1]) * row / 2f }
                        val here = x != null && y != null && abs(x - at[0]) < 0.01f && abs(y - at[1]) < 0.01f
                        val press = remember { MutableInteractionSource() }
                        Box(
                            Modifier.size(72.px).then(if (x != null && y != null) Modifier.clickable(press, null, role = Role.Button) { state.setPivot(x, y) } else Modifier.dimmed())
                                .semantics { contentDescription = names[row * 3 + col]; selected = here }.padding(5.px).pressShape(press, PanelShape).background(if (here) PanelDark else Am.Field),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(14.px).clip(androidx.compose.foundation.shape.CircleShape).background(if (here) Am.Accent else Am.OnDark))
                            if (x != null && y != null) HoldName(names[row * 3 + col])
                        }
                    }
                }
            }
        }
    }
}

private val PivotCells = listOf(
    R.string.a11y_pivot_top_left, R.string.a11y_pivot_top, R.string.a11y_pivot_top_right,
    R.string.a11y_pivot_left, R.string.a11y_pivot_center, R.string.a11y_pivot_right,
    R.string.a11y_pivot_bottom_left, R.string.a11y_pivot_bottom, R.string.a11y_pivot_bottom_right,
)

private val FlipSlop = 20.dp

@Composable
private fun FlipHint(text: String) {
    Text(text, Modifier.padding(top = 4.dp, start = 8.dp, end = 8.dp), color = PanelCaption.copy(alpha = 0.7f), maxLines = 1, textAlign = TextAlign.Center, fontSize = 11.sp)
}

@Composable
private fun AxesTab(state: EditorState, layer: Layer, turn: Turn) {
    val separated = turn.effect < 0 && layer.rotationDimensionsSeparated
    val axis = state.inlineTransformAxis
    SideEffect { state.keyTarget = turn.target(layer, axis) }
    TurnHook(state, turn)
    val values = turn.values(layer)
    fun select(which: Int) { state.inlineTransformAxis = which }
    fun colour(which: Int) = if (turn.effect < 0 && !separated || which == axis) Am.Accent else Am.OnDark
    fun drag(which: Int, amount: Float) {
        state.editSelected(key = "axis-$which") { l ->
            val v = turn.values(l)
            v[which] += amount
            turn.withValues(l, v)
        }
    }
    fun reset(which: Int) {
        state.editSelected { l -> turn.values(l).let { v -> v[which] = turn.default(which); turn.withValues(l, v) } }
    }
    TransformRulers(state, ::colour, { formatFixed(values[it], 1) + "º" }, { turn.openKeypad(state, layer, it) },
        ::select, { which, dx -> drag(which, dx * AXIS_DEGREES_PER_DP) }, ::reset,
        activeAxis = axis.takeIf { separated }, keyed = { layer.onKeyframe(turn.target(layer, it).ref) })
}

@Composable
private fun TransformRulers(
    state: EditorState, colour: (Int) -> Color, value: (Int) -> String, onType: (Int) -> Unit,
    onSelect: (Int) -> Unit, onDrag: (Int, Float) -> Unit, onReset: (Int) -> Unit, depthEnabled: Boolean = true,
    activeAxis: Int? = null, keyed: (Int) -> Boolean = { false },
    fieldWidth: Dp = 167.px, fieldHeight: Dp = 70.px, onStart: (Int) -> Unit = onSelect,
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.px, vertical = 12.px)) {
        for (which in transformAxisOrder) {
            val enabled = which != 2 || depthEnabled
            val tint = if (enabled) colour(which) else Am.OnDarkDim
            Row(Modifier.fillMaxWidth().weight(1f).alpha(if (enabled) 1f else 0.38f), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(62.px).fillMaxHeight().padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (activeAxis == which) Am.Field else Color.Transparent)
                    .clickable(enabled = enabled) { onSelect(which) }, contentAlignment = Alignment.Center) {
                    Text("XYZ"[which].toString(), color = tint, fontSize = 13.sp)
                    if (activeAxis != null && keyed(which)) {
                        Canvas(Modifier.align(Alignment.TopEnd).padding(3.dp).size(5.dp, 7.dp)) {
                            val diamond = Path().apply {
                                moveTo(center.x, 0f)
                                lineTo(size.width, center.y)
                                lineTo(center.x, size.height)
                                lineTo(0f, center.y)
                                close()
                            }
                            drawPath(diamond, tint)
                        }
                    }
                }
                RulerSpinner(
                    tint,
                    onDrag = { dx -> onDrag(which, dx) },
                    onEnd = { state.endGesture() },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onStart = { onStart(which) },
                    onReset = { onReset(which) }, enabled = enabled,
                )
                NumberBox(value(which), tint, Modifier.width(fieldWidth).height(fieldHeight),
                    fontSize = 10.5f, onSelect = { onSelect(which) }, onType = if (enabled) { { onType(which) } } else null)
            }
        }
    }
}

@Composable
private fun TrackpadHint(text: String, modifier: Modifier) {
    Text(
        text, modifier.padding(horizontal = 8.dp), color = PanelCaption, maxLines = 2, textAlign = TextAlign.Center, lineHeight = 17.sp,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(9.sp, 15.sp, 0.5.sp),
    )
}
