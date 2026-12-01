package app.absentmotion.ui.editor

import androidx.compose.ui.semantics.contentDescription
import app.absentmotion.ui.adaptive.deskLayout
import androidx.compose.ui.semantics.semantics
import app.absentmotion.ui.theme.pressShape
import android.graphics.Rect
import android.os.Build
import app.absentmotion.platform.SystemClock
import app.absentmotion.platform.ViewConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import app.absentmotion.editor.PreviewCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.clearSelection
import app.absentmotion.editor.MultiSelect
import app.absentmotion.editor.Viewpoint
import app.absentmotion.editor.place
import app.absentmotion.editor.withWorldLocation
import app.absentmotion.editor.movedTogether
import app.absentmotion.editor.setCrop
import app.absentmotion.editor.setPivot
import app.absentmotion.model.cropBox
import app.absentmotion.model.cropIndex
import app.absentmotion.model.cropRatio
import app.absentmotion.editor.inverseMap
import app.absentmotion.editor.LayerPoints
import app.absentmotion.editor.projected
import app.absentmotion.editor.unmapVector
import app.absentmotion.model.Pt
import app.absentmotion.platform.Matrix
import app.absentmotion.engine.PreviewView
import app.absentmotion.model.withGradient
import app.absentmotion.model.cameraGesture
import app.absentmotion.model.camera3dGesture
import app.absentmotion.model.gradient
import app.absentmotion.model.PropRef
import app.absentmotion.ui.editor.panels.Turn
import app.absentmotion.model.textAlign
import app.absentmotion.model.withResizedTextWrap
import app.absentmotion.model.wrapWidth
import app.absentmotion.model.onTextPath
import app.absentmotion.ui.editor.panels.EyedropperLoupe
import app.absentmotion.ui.editor.panels.SnapScene
import app.absentmotion.ui.editor.panels.pivotFrame
import app.absentmotion.ui.editor.panels.previewSnapAxes
import app.absentmotion.ui.editor.panels.snapScene
import app.absentmotion.ui.editor.panels.turnStep
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.presence
import app.absentmotion.ui.theme.Presence
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import app.absentmotion.R
import app.absentmotion.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.absentmotion.ui.HoldName

internal val EditorState.livePanel get() = if (showsLayerInspector) panel else EditorPanel.Tools

private val EditorState.gizmoProperty: PropRef?
    get() = keyTarget?.ref?.copy(component = null)?.takeIf {
        livePanel == EditorPanel.MoveTransform && !pivotEditing && !playing && !panZoomMode && !lookOnly && !orbiting && !easingOpen && !editingGroupMember
    }

internal fun previewFrame(width: Float, height: Float, reserve: Float, sceneW: Float, sceneH: Float, zoom: Float, pan: Offset): Triple<Float, Float, Float> {
    val free = width - reserve.coerceAtMost(width / 2f)
    val fit = if (width == 0f) 1f else min(free / sceneW, height / sceneH)
    val scale = fit * zoom
    val dx = min(width / 2f, free - sceneW * fit / 2f) - (sceneW / 2 - pan.x) * scale
    val dy = height / 2 - (sceneH / 2 - pan.y) * scale
    return Triple(scale, dx, dy)
}

private val SameFloats = object : androidx.compose.runtime.SnapshotMutationPolicy<FloatArray?> {
    override fun equivalent(a: FloatArray?, b: FloatArray?) = a contentEquals b
}

@Composable
fun Preview(state: EditorState, modifier: Modifier = Modifier, reserveEnd: Dp = 0.dp) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val scene = state.scene
    val editingText = state.livePanel == EditorPanel.EditText
    val mediaRevision by state.engine.mediaRevision.collectAsState()
    val fixedView = state.drawing is app.absentmotion.editor.TrackMode || state.drawing is app.absentmotion.editor.FaceMode
    val viewZoom = if (fixedView) 1f else state.canvasZoom
    val viewPan = if (fixedView) Offset.Zero else state.canvasPan
    val (scale, dx, dy) = previewFrame(size.width.toFloat(), size.height.toFloat(), with(LocalDensity.current) { reserveEnd.toPx() }, scene.width.toFloat(), scene.height.toFloat(), viewZoom, viewPan)
    val fit = scale / viewZoom
    val divisor = state.previewDivisor(fit)
    val quality = 1f / divisor
    val selection = if (MultiSelect.active) MultiSelect.rootIds.toList() else listOfNotNull(state.selectedId)
    val refPx = if (LocalWide.current) LocalDensity.current.density * PhoneWidth.value / 1080f else 0f

    var gesture by remember { mutableIntStateOf(IDLE) }
    var tapGeneration by remember { mutableIntStateOf(0) }
    val editingPivot = state.pivotEditing && state.livePanel == EditorPanel.MoveTransform
    val handles = when {
        state.drawing != null -> state.drawing!!.handlesCode
        state.livePanel == EditorPanel.Crop -> HIDDEN
        gesture != IDLE -> gesture
        editingPivot && !state.playing -> PIVOT_ONLY
        state.livePanel == EditorPanel.MoveTransform && state.keyTarget?.ref?.copy(component = null) == PropRef.Location -> -2
        state.livePanel == EditorPanel.Effects -> 8
        state.livePanel != EditorPanel.Tools -> -1
        else -> 8
    }
    val shownId = state.selectedId?.takeIf { handles != HIDDEN && !editingText } ?: 0
    val editorCamera = state.editorCamera.takeUnless { fixedView }
    val baseView = if (size.width > 0) PreviewView(
        0, scale * quality, dx * quality, dy * quality, shownId, handles,
        pixels = state.pixelMode, divisor = divisor, gridSpacing = if (state.gridMode) state.gridSpacing.toFloat() else 0f,
        solo = state.soloMode, soloIds = selection, camera = state.cameraMode, guides = state.snapGuides, refPx = refPx * quality,
        accurateBlur = state.settings.fullMotionBlur, editorCamera = editorCamera, scrubbing = state.timelineScrubbing,
        frameAccurate = state.frameAccuratePlayback,
    ) else null
    val cacheMatch by remember(state, mediaRevision) { derivedStateOf { cacheMatches(state, mediaRevision) } }
    val cacheUsable = cacheMatch && PreviewCache.player != null
    val usable = rememberUpdatedState(cacheUsable)
    val cachedMoving = remember(state) {
        derivedStateOf {
            val frame = state.frame
            if (!usable.value || !state.playing && !state.timelineScrubbing || !PreviewCache.covers(frame)) false
            else PreviewCache.video(frame)?.let { it == state.shownPreviewVideo } ?: (PreviewCache.player?.shown?.frame == frame)
        }
    }
    val cachedPlaying = remember(state) { derivedStateOf { state.playing && cachedMoving.value } }
    val live = remember { LiveHandoff() }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    SideEffect {
        if (size.width > 0 && size.height > 0 && fit > 0f) {
            state.previewFit = fit
            PreviewCache.checkerCell = 25f * (if (refPx > 0f) refPx else size.width / 1080f) / fit.coerceAtLeast(0.001f) / divisor
        }
    }
    LaunchedEffect(state, context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            launch {
                state.engine.displayedFrames.collect { frame ->
                    try { PreviewCache.rememberDisplayedFrame(state, context, frame) }
                    finally { frame.cacheWrite?.complete() }
                }
            }
            snapshotFlow {
                if (state.settings.backgroundPreview && !state.playing && !state.timelineScrubbing && !state.exportOpen &&
                    PreviewCache.phase != PreviewCache.Phase.Rendering && !PreviewCache.paused && size.width > 0 &&
                    state.previewChange == null && state.editorCamera == null && state.drawing == null &&
                    state.soloMode == 0 && !state.pixelMode && state.scene.layers.isNotEmpty())
                    Triple(PreviewCache.keyOf(state, mediaRevision), state.frame, PreviewCache.checkerCell) else null
            }.collectLatest { request ->
                if (request == null) return@collectLatest
                delay(120)
                val (key, frame, cell) = request
                PreviewCache.prepareAround(state, context, key, frame, cell)
            }
        }
    }
    LaunchedEffect(baseView, scene.node, state.previewChange, mediaRevision, state.settings.backgroundPreview, PreviewCache.paused) {
        if (baseView != null) {
            snapshotFlow {
                val frame = state.frame
                val ready = cachedMoving.value
                val waitingForCache = state.playing && usable.value && PreviewCache.covers(frame)
                Triple(state.timeMs, frame, ready to waitingForCache)
            }.collect { (timeMs, frame, cache) ->
                val (ready, waitingForCache) = cache
                if (ready) live.onCached(frame)
                else if (!waitingForCache) {
                    val view = baseView.copy(timeMs = timeMs, cacheDisplay = PreviewCache.wantsDisplayedFrame(state, frame))
                    state.previewView = view
                    state.previewViewSerial = state.engine.setView(view)
                    live.onLive(state.previewViewSerial)
                }
            }
        }
    }

    var quad by remember { mutableStateOf<FloatArray?>(null, SameFloats) }
    var plane by remember { mutableStateOf<FloatArray?>(null, SameFloats) }
    var world by remember { mutableStateOf<FloatArray?>(null, SameFloats) }
    var pivotProjection by remember { mutableStateOf<PivotProjection?>(null) }
    var spatialProjection by remember { mutableStateOf<SpatialGizmoProjection?>(null) }
    var gizmoContour by remember { mutableStateOf<Path?>(null) }
    val showSpatialControls = state.gizmoProperty != null && state.selected?.applies3DTransforms == true
    var pivotSnaps by remember { mutableStateOf(emptySet<Int>()) }
    var quadFor by remember { mutableStateOf<Any?>(null) }
    val cropping = state.livePanel == EditorPanel.Crop
    val shownChange = state.previewChange
    LaunchedEffect(state.selectedId, scene, mediaRevision, state.cameraMode, editorCamera, cropping, shownChange, showSpatialControls) {
        if (quadFor != Triple(state.selectedId, cropping, shownChange)) {
            quadFor = Triple(state.selectedId, cropping, shownChange)
            quad = null
            plane = null
            world = null
            pivotProjection = null
            spatialProjection = null
            gizmoContour = null
        }
        if (cropping && shownChange == null) return@LaunchedEffect
        snapshotFlow { state.timeMs.takeUnless { state.playing } }.collectLatest { timeMs ->
            if (timeMs == null) return@collectLatest
            val id = state.selectedId
            val corners = id?.let { state.engine.layerQuad(it, timeMs) }
            val matrices = id?.let { state.engine.layerMatrix(it, timeMs) }
            val contour = id?.let { layerId ->
                if (corners == null || matrices == null || !showSpatialControls || scene.layer(layerId)?.kind != "shape") return@let null
                state.engine.layerOutline(layerId, timeMs)?.let { svg ->
                    runCatching { PathParser().parsePathString(svg).toPath().apply { transform(selectionMatrix(matrices)) } }.getOrNull()
                }
            }
            quad = corners
            plane = matrices?.copyOfRange(9, 18)
            world = matrices?.copyOfRange(0, 9)
            pivotProjection = if (quad == null) null else matrices?.let(PivotProjection::from)
            spatialProjection = if (corners == null) null else matrices?.let(SpatialGizmoProjection::from)
            gizmoContour = contour
        }
    }

    var multiBox by remember { mutableStateOf<FloatArray?>(null, SameFloats) }
    val multiIds = MultiSelect.rootIds
    LaunchedEffect(multiIds, scene, mediaRevision, state.cameraMode, editorCamera) {
        if (multiIds.isEmpty()) { multiBox = null; return@LaunchedEffect }
        snapshotFlow { state.timeMs.takeUnless { state.playing } }.collectLatest { timeMs ->
            if (timeMs == null) return@collectLatest
            val boxes = multiIds.mapNotNull { state.engine.layerBounds(it, timeMs) }
            multiBox = if (boxes.isEmpty()) null else floatArrayOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] })
        }
    }

    val adjust = state.pointAdjust.takeIf { state.livePanel == EditorPanel.Effects }
    var hint by remember { mutableStateOf(false) }
    var hintLabel by remember { mutableStateOf("") }
    adjust?.let { hintLabel = it.label }
    LaunchedEffect(adjust) {
        hint = adjust != null
        if (adjust != null) { delay(2500); hint = false }
    }

    val scope = rememberCoroutineScope()
    val tick = rememberHaptic(state)
    val snapScene by produceState<SnapScene?>(null, state.selectedId, state.scene.layers, state.timeMs, state.playing) {
        val id = state.selectedId ?: return@produceState
        if (state.playing) return@produceState
        delay(120)
        value = state.snapScene(id)
    }
    val currentScale by rememberUpdatedState(scale)
    val currentOffset by rememberUpdatedState(Offset(dx, dy))

    val view = LocalView.current
    val screenDensity = LocalDensity.current.density
    val focusManager = LocalFocusManager.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val edgeQuad = quad.takeUnless { state.playing }
    val edgePoints = if (edgeQuad == null || state.selectedId == null) emptyList() else {
        val corners = List(4) { Offset(edgeQuad[2 * it], edgeQuad[2 * it + 1]) * scale + Offset(dx, dy) }
        if (state.livePanel == EditorPanel.Crop) state.selected?.takeIf { it.cropIndex >= 0 }?.let { cropHandles(corners, it.cropBox()) }.orEmpty() else handlesOf(corners)
    }
    DisposableEffect(view, edgePoints, origin) {
        if (Build.VERSION.SDK_INT >= 29) {
            view.systemGestureExclusionRects = GestureEdges.bands(edgePoints.map { it + origin }, view.width.toFloat(), screenDensity).map { Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) }
        }
        onDispose { if (Build.VERSION.SDK_INT >= 29) view.systemGestureExclusionRects = emptyList() }
    }

    var wheelEnd by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val wheelView = if (!deskLayout || fixedView) Modifier else app.absentmotion.platform.previewWheel { delta, at, zoom, alt, shift ->
        if (alt && !zoom && state.selectedId != null && !state.playing) {
            val amount = if (delta.y != 0f) delta.y else delta.x
            if (shift) state.editSelected(key = WHEEL_KEY) { it.withRotation(it.rotation + wheelTurn(amount)) }
            else wheelScaleLayer(state, at, wheelFactor(amount), plane, scale, Offset(dx, dy))
            wheelEnd?.cancel()
            val wheelNode = state.scene.node
            wheelEnd = scope.launch { delay(WHEEL_IDLE_MS); if (state.scene.node === wheelNode) state.endGesture() }
        } else if (zoom || alt) {
            val next = (state.canvasZoom * kotlin.math.exp(-delta.y * 0.1f)).coerceIn(0.01f, 64f)
            val about = (at - Offset(dx, dy)) / scale - Offset(state.scene.width / 2f, state.scene.height / 2f)
            state.canvasPan = pinchedPan(state.canvasPan, about, next / state.canvasZoom)
            state.canvasZoom = next
            state.zoomShown++
        } else {
            state.canvasPan -= delta * (40f / scale)
            state.zoomShown++
        }
    }
    val panScale by rememberUpdatedState(scale)
    val middlePan = if (!deskLayout || fixedView) Modifier else Modifier.pointerInput(state) {
        awaitPointerEventScope {
            var last: Offset? = null
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                val from = last
                if (from == null) {
                    if (event.type != PointerEventType.Press || !event.buttons.isTertiaryPressed) continue
                    last = change.position
                    state.zoomShown++
                } else if (event.buttons.isTertiaryPressed) {
                    state.canvasPan += (change.position - from) / panScale
                    last = change.position
                } else last = null
                event.changes.forEach { it.consume() }
            }
        }
    }
    var touching by remember { mutableStateOf(false) }
    val touchWatch = Modifier.pointerInput(Unit) {
        awaitPointerEventScope { while (true) touching = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed } }
    }
    Box(modifier.background(Am.PreviewBg).onSizeChanged { size = it }.onGloballyPositioned { origin = it.positionInRoot() }.then(wheelView).then(middlePan).then(touchWatch)) {
        app.absentmotion.platform.SceneSurface(state.engine, divisor, size, Modifier.fillMaxSize(), stillKey = state) { state.previewSurface = it }
        CachedFrame(state, cacheUsable, live, dx, dy, scene.width * scale, scene.height * scale)
        if (state.cameraMode && state.scene.depthOrder && state.settings.rotate3d && state.selected?.kind == "camera") {
            Text(
                stringResource(R.string.drag_here_to_rotate_in_3d),
                Modifier.align(Alignment.TopCenter).padding(top = 8.dp).clip(RoundedCornerShape(20.dp))
                    .background(Am.Panel.copy(alpha = 0.92f)).padding(horizontal = 12.dp, vertical = 6.dp),
                color = Am.OnDark, fontSize = 12.sp, maxLines = 1,
            )
        }
        if (state.countInRemaining > 0) Text(
            state.countInRemaining.toString(), Modifier.align(Alignment.Center), color = Color.White,
            fontSize = 96.sp, fontWeight = FontWeight.Bold, style = TextStyle(shadow = Shadow(Color.Black, Offset(2f, 2f), 8f)),
        )
        Box(
            Modifier.fillMaxSize().then(if (!fixedView && state.orbiting && state.viewpoint.custom) Modifier.pointerInput(state) {
                detectDragGestures { change, motion ->
                    change.consume()
                    state.orbit(motion.x / density * 0.45f, motion.y / density * 0.45f)
                }
            } else Modifier.pointerInput(state) {
                var lastTwoFingerTap = -1_000_000L
                awaitEachGesture {
                    val down = awaitFirstDown()
                    tapGeneration++
                    if (deskLayout && app.absentmotion.platform.textFieldFocused()) focusManager.clearFocus()
                    val canvasGesture = state.editingGroupMember || (state.selectedId == null && MultiSelect.rootIds.isEmpty()) || state.panZoomMode || state.livePanel == EditorPanel.Crop
                    val multi = MultiSelect.rootIds.takeIf { it.isNotEmpty() && state.selectedId == null && !canvasGesture && !state.playing && state.drawing == null }
                    val multiFrom = multi?.let { state.scene }
                    val multiQuad = multi?.let { multiBox }?.let { b -> listOf(Offset(b[0], b[1]), Offset(b[2], b[1]), Offset(b[2], b[3]), Offset(b[0], b[3])).map { it * currentScale + currentOffset } }
                    val multiCorner = multiQuad?.let { HandleHit.at(it, down.position, HandleHit.reach(it, density)) } ?: -1
                    val multiGrab = if (multiCorner >= 0 && multiQuad != null) multiQuad[multiCorner] - down.position else Offset.Zero
                    var multiShift = Offset.Zero
                    var multiZoom = 1f
                    var fingers = 1
                    var drifted = false
                    val starts = HashMap<PointerId, Offset>()
                    val startLayer = state.selected.takeUnless { state.editingGroupMember }
                    val shownQuad = quad
                    val frameQuad = shownQuad?.let { q -> startLayer?.let { uncroppedQuad(q, it) } ?: q }
                    val startQuad = (if (state.livePanel == EditorPanel.ColorFill || state.livePanel == EditorPanel.EditText) frameQuad else shownQuad)?.takeUnless { state.playing }
                        ?.let { q -> List(4) { Offset(q[2 * it], q[2 * it + 1]) * currentScale + currentOffset } }
                    val planeView = plane?.let { v -> Matrix().apply { setValues(v) } }
                    val adjusting = state.pointAdjust.takeIf { state.livePanel == EditorPanel.Effects }
                    val cropFrom = startLayer?.takeIf { state.livePanel == EditorPanel.Crop && startQuad != null && it.cropIndex >= 0 }?.cropBox()
                    val cropGrab = if (cropFrom != null && startQuad != null) cropGrabAt(startQuad, cropFrom, down.position, density) else -1
                    val cropLock = state.cropAspect?.let { r -> startQuad?.let { q -> cropRatio(r, (q[1] - q[0]).getDistance(), (q[3] - q[0]).getDistance()) } }
                    val turning = state.turner
                    val points = state.layerPoints.takeIf { startLayer != null && !state.playing && !state.panZoomMode }
                    val worldView = world?.takeUnless { state.playing }?.let { v -> Matrix().apply { setValues(v) } }?.takeIf { it.invert(Matrix()) }
                    fun onScreen(p: Pt): Offset? = if (points?.scene == true) Offset(p.x, p.y).takeIf { it.x.isFinite() && it.y.isFinite() }?.let { it * currentScale + currentOffset }
                        else world?.takeIf { worldView != null }?.projected(p)?.let { Offset(it.x, it.y) * currentScale + currentOffset }
                    fun inLayer(at: Offset): Pt? = worldView?.inverseMap(((at - currentOffset) / currentScale).let { Pt(it.x, it.y) })
                    val adjustBox = if (adjusting != null && worldView != null) world?.let { pivotFrame(it, frameQuad).box } else null
                    val gradientMode = startLayer != null && startQuad != null && !state.panZoomMode && state.livePanel == EditorPanel.ColorFill && startLayer.fillType == "gradient"
                    val pivot = startLayer?.let { layer -> if (layer.applies3DTransforms) layer.pivot else layer.pivot.copyOf().also { it[2] = 0f } }
                    val pivotDrag = if (state.pivotEditing && state.livePanel == EditorPanel.MoveTransform && !state.playing &&
                        !state.panZoomMode && !state.lookOnly && startLayer?.locked == false && pivot != null) {
                        pivotProjection?.let { project ->
                            val box = world?.let { pivotFrame(it, frameQuad).box }
                            PivotDrag(project, pivot, box, currentScale, currentOffset, startLayer.applies3DTransforms, density)
                        }
                    } else null
                    val pivotGrab = pivotDrag?.hit(down.position)
                    val gizmoLayer = startLayer?.takeIf { it.applies3DTransforms && !it.locked && it.kind != "camera" && it.activeAt(state.sampleMs) }
                    val gizmoProperty = state.gizmoProperty
                    val spatial = if (gizmoProperty == null) null else gizmoLayer?.let { layer ->
                        spatialProjection?.let {
                            layer to SpatialGizmo(it, currentScale, currentOffset, density, -layer.pivot[2])
                        }
                    }
                    val moveControl = if (gizmoProperty == PropRef.Location) spatial?.let { (layer, control) ->
                        control.axisHit(down.position)?.let { Triple(layer, control, it) }
                    } else null
                    val scaleControl = if (gizmoProperty == PropRef.Scale) gizmoLayer?.let { layer ->
                        pivotProjection?.let {
                            val axes = PivotDrag(it, layer.pivot, null, currentScale, currentOffset, true, density)
                            axes.hit(down.position)?.let { axis -> Triple(layer, axes, axis) }
                        }
                    } else null
                    val rotate = state.rotateInLayerSpace
                    val rotateRing: ((Offset) -> Unit)? = if (rotate == null) null else spatial?.let { (layer, control) ->
                        control.ringHit(down.position)?.let { ring ->
                            var angle = ring.angle
                            val update: (Offset) -> Unit = { point ->
                                control.ringAngle(point, ring.copy(angle = angle))?.let { next ->
                                    angle = next
                                    val angles = rotate(layer, ring.axis, next - ring.angle)
                                    state.editSelected(TRANSFORM_GIZMO) { current ->
                                        Turn().withValues(current, angles)
                                    }
                                }
                            }
                            update
                        }
                    }
                    val pointGrab = if (gradientMode) -1 else points?.points?.indices?.mapNotNull { i -> onScreen(points.points[i])?.let { i to (it - down.position).getDistance() } }
                        ?.filter { it.second < 24.dp.toPx() }?.minByOrNull { it.second }?.first ?: -1
                    val grabOffset = if (pointGrab >= 0) (onScreen(points!!.points[pointGrab]) ?: down.position) - down.position else Offset.Zero
                    if (pointGrab >= 0) points?.pick?.invoke(pointGrab)
                    val handle = if (pointGrab >= 0) -1 else if (startLayer != null && startQuad != null && state.livePanel == EditorPanel.EditText && !startLayer.onTextPath) {
                        val centre = if (startLayer.textAlign == "right") (startQuad[0] + startQuad[3]) / 2f else (startQuad[1] + startQuad[2]) / 2f
                        if ((centre - down.position).getDistance() < 24.dp.toPx()) 9 else -1
                    } else if (gradientMode) {
                        nearestGradientHandle(startLayer, startQuad, down.position)
                    } else if (startLayer != null && startQuad != null && startLayer.kind != "camera" && (state.livePanel == EditorPanel.Tools || (state.livePanel == EditorPanel.Effects && adjusting == null))) {
                        HandleHit.at(handlesOf(startQuad), down.position, HandleHit.reach(startQuad, density))
                    } else {
                        -1
                    }
                    if (handle in 0..9) gesture = handle
                    val handleGrab = if (handle in 0..7 && startQuad != null) handleGrab(handle, startQuad, down.position) else Offset.Zero
                    val grab = if (handle >= 10 && startLayer != null && startQuad != null) startLayer.gradient.let { g ->
                        boxPoint(startQuad, if (handle == 10) g.x0 else g.x1, if (handle == 10) g.y0 else g.y1) - down.position
                    } else Offset.Zero
                    val startPivot = pivot?.let { pivotProjection?.project(it)?.let { point -> point * currentScale + currentOffset } }
                    val snapAxes = snapScene?.takeIf { startLayer != null && it.id == startLayer.id && plane.isFlat() && !state.playing && startLayer.kind != "camera" && turning == null }
                        ?.let { state.scene.previewSnapAxes(startLayer!!, state.sampleMs, it, SnapReach.toPx() / currentScale) }
                    var snapping = snapAxes != null
                    var snapTravel = Offset.Zero
                    var snapShown = Offset.Zero
                    var moved = false
                    var held = Offset.Zero
                    var cancelled = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed } && event.changes.any { it.isConsumed }) cancelled = true
                        val pan = event.calculatePan()
                        val zoom = event.calculateZoom()
                        val position = event.changes.first().position
                        fingers = maxOf(fingers, event.changes.size)
                        if (!drifted) drifted = event.changes.any { (it.position - starts.getOrPut(it.id) { it.position }).getDistance() > viewConfiguration.touchSlop }
                        if (!moved) {
                            moved = event.changes.size > 1 || (position - down.position).getDistance() > viewConfiguration.touchSlop
                            if (!moved) held += pan
                        }
                        if (moved && startLayer != null && state.selectedId != startLayer.id) {
                            held = Offset.Zero
                        } else if (moved && multi != null && multiFrom != null) {
                            val ms = state.sampleMs
                            if (multiCorner >= 0 && multiQuad != null) {
                                val centre = (multiQuad[0] + multiQuad[2]) / 2f
                                val factor = if (fingers == 1) handleScale(multiCorner, multiQuad, centre, position + multiGrab, floatArrayOf(1f, 1f), 8.dp.toPx())?.get(0) else null
                                if (factor != null) {
                                    val about = (centre - currentOffset) / currentScale
                                    state.edit(MULTI_KEY) { multiFrom.movedTogether(multi, ms, about.x, about.y, factor, 0f, 0f) }
                                }
                            } else {
                                val centroid = event.calculateCentroid(useCurrent = false)
                                if (centroid.isSpecified && (zoom != 1f || pan + held != Offset.Zero)) {
                                    val about = (centroid - currentOffset) / currentScale
                                    multiShift = about + (multiShift - about) * zoom + (pan + held) / currentScale
                                    held = Offset.Zero
                                    multiZoom *= zoom
                                    state.edit(MULTI_KEY) { multiFrom.movedTogether(multi, ms, 0f, 0f, multiZoom, multiShift.x, multiShift.y) }
                                }
                            }
                        } else if (moved && moveControl != null) {
                            val (layer, control, axis) = moveControl
                            if (fingers == 1) {
                                val change = control.move(axis, position - down.position)
                                if (change.all(Float::isFinite)) {
                                    val before = layer.location
                                    state.editSelected(TRANSFORM_GIZMO) {
                                        it.withTransform("location", before[0] + change[0], before[1] + change[1], before[2] + change[2])
                                    }
                                }
                            }
                            event.changes.forEach { it.consume() }
                        } else if (moved && scaleControl != null) {
                            val (layer, scaleAxes, scaleAxis) = scaleControl
                            if (fingers == 1) {
                                val axis = scaleAxes.axisDirection(scaleAxis) ?: if (scaleAxis == 2) Offset(0f, -1f) else continue
                                val travel = position - down.position
                                val distance = travel.x * axis.x + travel.y * axis.y
                                val factor = (1f + distance / 36.dp.toPx()).coerceIn(0.01f, 100f)
                                val before = layer.scale
                                state.inlineTransformAxis = scaleAxis
                                state.editSelected(TRANSFORM_GIZMO) { it.withScaleOnAxis(scaleAxis, grownScale(before[scaleAxis], factor), before) }
                            }
                            event.changes.forEach { it.consume() }
                        } else if (moved && pivotGrab != null) {
                            if (fingers == 1) {
                                pivotDrag.move(pivotGrab, position - down.position)?.let { (value, snaps) ->
                                    if (snaps.any { it !in pivotSnaps }) tick(HapticFeedbackType.SegmentTick)
                                    pivotSnaps = snaps
                                    state.setPivot(value[0], value[1], PIVOT_DRAG, value[2].takeIf { pivotGrab == 2 })
                                }
                            }
                            event.changes.forEach { it.consume() }
                        } else if (moved && pointGrab >= 0 && points != null && fingers == 1) {
                            gesture = HIDDEN
                            inLayer(position + grabOffset)?.let { points.move(pointGrab, it) }
                        } else if (moved && startLayer != null && handle >= 10 && startQuad != null) {
                            if (fingers == 1) {
                                val (u, v) = boxFraction(startQuad, position + grab)
                                state.editSelected("gradient-handle") { l ->
                                    val g = l.gradient
                                    l.withGradient(if (handle == 10) g.copy(x0 = u, y0 = v) else g.copy(x1 = u, y1 = v))
                                }
                            }
                        } else if (moved && startLayer != null && handle == 9 && startQuad != null) {
                            val axis = startQuad[1] - startQuad[0]
                            val drag = position - down.position
                            val along = (drag.x * axis.x + drag.y * axis.y) / axis.getDistance().coerceAtLeast(1e-3f)
                            val localX = along / currentScale * (planeView?.unmapVector(Pt(1f, 0f))?.length ?: 1f) / abs(state.scene.place(startLayer, state.sampleMs).sx).coerceAtLeast(1e-3f)
                            val factor = when (startLayer.textAlign) { "center" -> 2f; "right" -> -1f; else -> 1f }
                            val width = (startLayer.wrapWidth + localX * factor).roundToInt().coerceAtLeast(50)
                            state.editSelected("text-wrap") { startLayer.withResizedTextWrap(width) }
                        } else if (moved && startLayer != null && handle >= 0 && startQuad != null) {
                            val pivot = startPivot ?: ((startQuad[0] + startQuad[2]) / 2f)
                            if (deskLayout && event.keyboardModifiers.isAltPressed) {
                                val turn = handleTurn(down.position - pivot, position - pivot)
                                state.editSelected(key = "preview-handle") { it.withRotation(startLayer.rotation + turn) }
                                continue
                            }
                            if (startLayer.kind == "embedScene" || (frameQuad !== shownQuad && !inside(startQuad, pivot))) {
                                val scaled = handleScale(handle, startQuad, (startQuad[0] + startQuad[2]) / 2f, position + handleGrab, startLayer.scale, 8.dp.toPx()) ?: continue
                                val shift = (centreKept(startQuad, pivot, startLayer.scale, scaled) / currentScale).let { Pt(it.x, it.y) }.let { planeView?.unmapVector(it) ?: it }
                                state.editSelected(key = "preview-handle") {
                                    state.scene.withWorldLocation(startLayer, state.sampleMs) { x, y -> x + shift.x to y + shift.y }.withTransform("scale", *scaled)
                                }
                                continue
                            }
                            val scaled = handleScale(handle, startQuad, pivot, position + handleGrab, startLayer.scale, 8.dp.toPx()) ?: continue
                            state.editSelected(key = "preview-handle") { it.withTransform("scale", scaled[0], scaled[1]) }
                        } else if (moved && adjusting != null) {
                            hint = false
                            val step = pan + held
                            held = Offset.Zero
                            if (step != Offset.Zero) {
                                val from = inLayer(position - step)
                                val to = inLayer(position)
                                val width = adjustBox?.let { it[2] - it[0] } ?: 0f
                                val height = adjustBox?.let { it[3] - it[1] } ?: 0f
                                if (!adjusting.scene && from != null && to != null && width > 0f && height > 0f) adjusting.move(to.x - from.x, to.y - from.y, width, height)
                                else (step / currentScale).let { adjusting.move(it.x, it.y, state.scene.width.toFloat(), state.scene.height.toFloat()) }
                            }
                        } else if (moved && cropFrom != null && startQuad != null && cropGrab >= 0 && fingers == 1) {
                            val d = boxFraction(startQuad, position) - boxFraction(startQuad, down.position)
                            state.setCrop(if (cropGrab == CROP_INSIDE) cropFrom.moved(d.x, d.y) else cropFrom.dragged(cropGrab, d.x, d.y, cropLock), "crop-drag")
                        } else if (moved && canvasGesture && (event.changes.size > 1 || deskLayout)) {
                            val move = (pan + held) / currentScale
                            held = Offset.Zero
                            val next = (state.canvasZoom * zoom).coerceIn(0.01f, 64f)
                            val centroid = event.calculateCentroid(useCurrent = false)
                            val about = if (centroid.isSpecified) (centroid - currentOffset) / currentScale - Offset(state.scene.width / 2f, state.scene.height / 2f) else Offset.Zero
                            state.canvasPan = pinchedPan(state.canvasPan + move, about, next / state.canvasZoom)
                            state.canvasZoom = next
                            state.zoomShown++
                        } else if (moved && state.livePanel == EditorPanel.Crop) {
                            held = Offset.Zero
                        } else if (moved && startLayer?.kind == "camera" && !(canvasGesture && fingers > 1)) {
                            gesture = HIDDEN
                            val travelled = pan + held
                            val move = travelled / currentScale
                            held = Offset.Zero
                            val threeD = state.cameraMode && state.scene.depthOrder && state.settings.rotate3d
                            state.editSelected(key = "preview-gesture") { layer ->
                                if (threeD && fingers > 1) {
                                    val turn = turnStep(travelled.x / density, travelled.y / density, event.calculateRotation(), layer.rotation)
                                    layer.camera3dGesture(0f, 0f, turn[0], turn[1], turn[2], zoom)
                                } else if (threeD) {
                                    layer.camera3dGesture(move.x, move.y, 0f, 0f, 0f, zoom)
                                } else layer.cameraGesture(move.x, move.y, zoom)
                            }
                        } else if (moved && turning != null && !(canvasGesture && fingers > 1)) {
                            gesture = HIDDEN
                            if (fingers == 1 && rotateRing != null) {
                                rotateRing(position)
                            } else {
                                turning(if (fingers > 1) Offset.Zero else (pan + held) / density, if (fingers > 1) event.calculateRotation() else 0f)
                            }
                            held = Offset.Zero
                        } else if (moved && state.selectedId != null && !(canvasGesture && fingers > 1)) {
                            gesture = HIDDEN
                            val s = currentScale
                            val move = ((pan + held) / s).let { Pt(it.x, it.y) }.let { planeView?.unmapVector(it) ?: it }
                            held = Offset.Zero
                            val centroid = event.calculateCentroid(useCurrent = false)
                            val about = if (centroid.isSpecified) ((centroid - currentOffset) / s).let { Pt(it.x, it.y) }.let { planeView?.inverseMap(it) ?: it } else null
                            if (snapping && (fingers > 1 || zoom != 1f)) {
                                snapping = false
                                state.snapGuides = emptyList()
                            }
                            val axes = snapAxes?.takeIf { snapping }
                            if (axes != null) {
                                snapTravel += Offset(move.x, move.y)
                                val snapped = Offset(axes.first.map(snapTravel.x), axes.second.map(snapTravel.y))
                                val step = snapped - snapShown
                                snapShown = snapped
                                val guides = axes.first.guidesAt(snapped.x) + axes.second.guidesAt(snapped.y)
                                if (guides.any { it !in state.snapGuides }) tick(HapticFeedbackType.SegmentTick)
                                state.snapGuides = guides
                                if (step != Offset.Zero) state.editSelected(key = "preview-gesture") { layer ->
                                    state.scene.withWorldLocation(layer, state.sampleMs) { x, y -> x + step.x to y + step.y }
                                }
                            } else state.editSelected(key = "preview-gesture") { layer ->
                                if (zoom == 1f || about == null) {
                                    state.scene.withWorldLocation(layer, state.sampleMs) { x, y -> x + move.x to y + move.y }
                                } else {
                                    state.scene.withWorldLocation(layer, state.sampleMs) { x, y -> about.x + (x - about.x) * zoom + move.x to about.y + (y - about.y) * zoom + move.y }
                                        .withTransform("scale", *layer.scale.map { grownScale(it, zoom) }.toFloatArray())
                                }
                            }
                        }
                        if (moved) event.changes.forEach { if (it.positionChanged()) it.consume() }
                    } while (event.changes.any { it.pressed })
                    if (snapAxes != null) state.snapGuides = emptyList()
                    gesture = IDLE
                    val farFromDots = gradientMode && gradientHandleDistance(startLayer, startQuad, down.position) > 24.dp.toPx()
                    if (canvasGesture && fingers == 2 && !drifted) {
                        if (down.uptimeMillis - lastTwoFingerTap < viewConfiguration.doubleTapTimeoutMillis) {
                            state.resetCanvasView()
                            lastTwoFingerTap = -1_000_000L
                        } else if (SystemClock.uptimeMillis() - down.uptimeMillis < viewConfiguration.doubleTapTimeoutMillis) {
                            lastTwoFingerTap = SystemClock.uptimeMillis()
                        }
                    }
                    val tapped = if (!moved && pointGrab < 0 && fingers == 1 && points?.tap != null && startQuad != null) {
                        inLayer(down.position)?.takeIf { v -> points.source(v).let(::onScreen)?.let { inside(startQuad, it) } == true }
                    } else null
                    if (pivotGrab != null) pivotSnaps = emptySet()
                    if (cancelled) {
                        if (moved) {
                            listOf<Any>("preview-gesture", "preview-handle", "gradient-handle", "text-wrap", "crop-drag", "turn", PIVOT_DRAG, TRANSFORM_GIZMO, MULTI_KEY).forEach { state.cancelGesture(it) }
                        }
                        state.endGesture()
                    } else if (moved) {
                        state.endGesture()
                    } else if (pointGrab >= 0 || pivotGrab != null || moveControl != null || scaleControl != null || rotateRing != null) {
                        state.endGesture()
                    } else if (tapped != null) {
                        points?.tap?.invoke(tapped)
                    } else if ((handle < 0 || farFromDots) && state.livePanel != EditorPanel.EditText && state.livePanel != EditorPanel.Crop) {
                        val point = (down.position - currentOffset) / currentScale
                        val generation = ++tapGeneration
                        scope.launch {
                            val hit = state.tapTarget(point.x, point.y)
                            if (generation != tapGeneration) return@launch
                            if (hit == 0L) {
                                state.clearSelection()
                            } else if (MultiSelect.active) {
                                MultiSelect.toggle(hit)
                            } else {
                                state.selectedId = hit.takeIf { it != 0L }
                                state.panel = EditorPanel.Tools
                            }
                        }
                    }
                }
            }),
        )
        if (!fixedView && state.viewpoint != Viewpoint.Scene) {
            val custom = state.viewpoint.custom
            val name = viewpointName(state.viewpoint)
            val action = if (state.orbiting) R.string.viewer_end_orbit else R.string.viewer_orbit
            val chip = Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(20.dp)).background(Am.Panel.copy(alpha = 0.92f))
            Text(
                if (custom) name + "  ·  " + stringResource(action) else name,
                chip.then(if (custom) Modifier.clickable { state.orbiting = !state.orbiting } else Modifier).padding(horizontal = 12.dp, vertical = 6.dp),
                color = if (state.orbiting) Am.Accent else Am.OnDark, fontSize = 12.sp, maxLines = 1,
            )
        }
        Presence(hint) { SwipeHint(hintLabel, Modifier.align(Alignment.Center).presence()) }
        if (!fixedView && state.drawing == null) CanvasZoomHud(state, Modifier.align(Alignment.TopStart))
        if (state.drawing == null && !editingText) {
            RenderPreviewNotes(state, cachedPlaying, Modifier.align(Alignment.TopCenter))
        }
        Presence(state.cameraTip && !LocalWide.current) { CameraTip(state, Modifier.align(Alignment.BottomEnd).presence()) }
        EyedropperLoupe(state, Modifier.fillMaxSize())
        val frame = quad.takeUnless { state.playing }?.takeIf { editingText || state.panel == EditorPanel.ColorFill }?.let { q -> state.selected?.let { uncroppedQuad(q, it) } ?: q }
        GradientHandles(state, frame, scale, Offset(dx, dy))
        CropOverlay(state, quad.takeUnless { state.playing }, scale, Offset(dx, dy))
        CropAutoView(state, quad.takeUnless { state.playing }, size, with(LocalDensity.current) { reserveEnd.toPx() }, touching)
        state.layerPoints?.let { points -> (world ?: FlatPlane.takeIf { points.scene })?.takeUnless { state.playing }?.let { LayerPointsOverlay(points, it, scale, Offset(dx, dy)) } }
        if (editingPivot && !state.playing && !state.panZoomMode && !state.lookOnly && !state.orbiting) {
            state.selected?.takeIf { !it.locked && it.kind != "camera" && it.activeAt(state.sampleMs) }?.let { layer ->
                val at = layer.pivot.let { if (layer.applies3DTransforms) it else floatArrayOf(it[0], it[1], 0f) }
                pivotProjection?.let { PivotGizmo(it, at, scale, Offset(dx, dy), layer.applies3DTransforms, pivotSnaps) }
            }
        }
        state.gizmoProperty?.let { property ->
            val layer = state.selected?.takeIf { it.applies3DTransforms && !it.locked && it.kind != "camera" && it.activeAt(state.sampleMs) }
            if (layer != null) {
                val offset = Offset(dx, dy)
                when {
                    state.rotateInLayerSpace != null || property == PropRef.Location -> spatialProjection?.let { projection ->
                        val rotate = state.rotateInLayerSpace != null
                        Canvas(Modifier.fillMaxSize()) {
                            val control = SpatialGizmo(projection, scale, offset, density, -layer.pivot[2])
                            val surface = gizmoSurface(gizmoContour, quad, scale, offset)
                            if (rotate) control.drawRings(this, surface) else control.drawArms(this, surface)
                        }
                    }
                    property == PropRef.Scale -> pivotProjection?.let { ScaleAxes(it, layer.pivot, scale, offset) }
                    else -> Unit
                }
            }
        }
        if (editingText) Canvas(Modifier.fillMaxSize()) {
            val q = frame ?: return@Canvas
            val points = List(4) { Offset(q[2 * it] * scale + dx, q[2 * it + 1] * scale + dy) }
            for (i in 0..3) drawLine(Am.Accent, points[i], points[(i + 1) % 4], 1.dp.toPx())
            if (state.selected?.onTextPath == true) return@Canvas
            val handle = if (state.selected?.textAlign == "right") (points[0] + points[3]) / 2f else (points[1] + points[2]) / 2f
            drawCircle(Am.AccentDeep, 10.dp.toPx(), handle)
            drawCircle(Am.Accent, 9.dp.toPx(), handle)
        }
    }
}

@Composable
private fun CanvasZoomHud(state: EditorState, modifier: Modifier) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(state.zoomShown) {
        if (state.zoomShown == 0) return@LaunchedEffect
        shown.snapTo(1f)
        delay(100)
        shown.animateTo(0f, tween(2000))
    }
    val selected = state.selectedId != null || MultiSelect.ids.isNotEmpty()
    Column(modifier.padding(start = 10.dp, top = 10.dp).width(50.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
        val zoomLabel = stringResource(R.string.camerapanel_zoom)
        Box(
            Modifier.size(40.dp).alpha(if (selected) 1f else shown.value)
                .then(if (selected) Modifier.semantics { contentDescription = zoomLabel }.clickable(press, null, role = androidx.compose.ui.semantics.Role.Button) { state.panZoomMode = !state.panZoomMode } else Modifier),
            Alignment.Center,
        ) {
            Box(Modifier.pressShape(press, RoundedCornerShape(3.dp))) { CanvasZoomIcon(on = state.panZoomMode, guide = !selected) }
            if (selected) HoldName(zoomLabel)
        }
        Text(
            "${(state.canvasZoom * 100).toInt()}%", Modifier.alpha(shown.value), color = Am.Caption.copy(alpha = 0.6f), fontSize = 12.sp,
            fontWeight = FontWeight.Bold, maxLines = 1,
            style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.5f), blurRadius = 3f), fontFamily = androidx.compose.material3.LocalTextStyle.current.fontFamily),
        )
    }
}

@Composable
private fun SwipeHint(label: String, modifier: Modifier) {
    val shape = RoundedCornerShape(8.dp)
    Box(modifier.size(175.dp, 110.dp).clip(shape).background(Color(0xB3222222)).border(0.7.dp, Am.PreviewBg.copy(alpha = 0.8f), shape), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val length = 21.dp.toPx()
            val head = 6.dp.toPx()
            val width = 1.2.dp.toPx()
            val tips = listOf(
                Offset(0f, -1f) to Offset(size.width / 2, 10.dp.toPx()), Offset(0f, 1f) to Offset(size.width / 2, size.height - 10.dp.toPx()),
                Offset(-1f, 0f) to Offset(15.dp.toPx(), size.height / 2), Offset(1f, 0f) to Offset(size.width - 15.dp.toPx(), size.height / 2),
            )
            for ((dir, tip) in tips) {
                val side = Offset(dir.y, dir.x)
                drawLine(Color.White, tip, tip - dir * length, width, StrokeCap.Round)
                drawLine(Color.White, tip, tip - dir * head + side * head, width, StrokeCap.Round)
                drawLine(Color.White, tip, tip - dir * head - side * head, width, StrokeCap.Round)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.drag_to_adjust), color = Color.White, fontSize = deskSp(11f), lineHeight = 14.sp, maxLines = 1)
            Text(label, color = Am.Accent, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

private val SnapReach = 16.dp
private val FlatPlane = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

internal fun FloatArray?.isFlat(): Boolean = this == null || size == 9 && indices.all { abs(this[it] - FlatPlane[it]) < 1e-3f }
private const val IDLE = -10
private const val HIDDEN = -11
private const val PIVOT_ONLY = -3

private fun handlesOf(corners: List<Offset>): List<Offset> = corners + List(4) { (corners[it] + corners[(it + 1) % 4]) / 2f }

internal fun handleGrab(handle: Int, corners: List<Offset>, down: Offset): Offset = handlesOf(corners)[handle] - down

internal fun handleScale(handle: Int, corners: List<Offset>, pivot: Offset, now: Offset, start: FloatArray, reach: Float): FloatArray? {
    val grabbed = handlesOf(corners)[handle] - pivot
    if (handle < 4) {
        if (grabbed.getDistance() < reach) return null
        val factor = ((now - pivot).getDistance() / grabbed.getDistance()).coerceAtLeast(0.01f)
        return FloatArray(start.size) { start[it] * factor }
    }
    val axis = handlesOf(corners)[handle] - (corners[0] + corners[2]) / 2f
    val length = axis.getDistance()
    if (length < 1e-3f) return null
    val along = (grabbed.x * axis.x + grabbed.y * axis.y) / length
    if (abs(along) < reach) return null
    val factor = (((now - pivot).x * axis.x + (now - pivot).y * axis.y) / length / along).coerceAtLeast(0.01f)
    val axisIndex = if (handle % 2 == 0) 1 else 0
    return start.copyOf().also { it[axisIndex] *= factor }
}

internal fun centreKept(corners: List<Offset>, pivot: Offset, start: FloatArray, scaled: FloatArray): Offset {
    val centre = (corners[0] + corners[2]) / 2f
    val handles = handlesOf(corners)
    val ex = handles[5] - centre
    val ey = handles[6] - centre
    val det = ex.x * ey.y - ex.y * ey.x
    if (abs(det) < 1e-6f) return Offset.Zero
    val d = centre - pivot
    val u = (d.x * ey.y - d.y * ey.x) / det
    val v = (ex.x * d.y - ex.y * d.x) / det
    val kx = if (start[0] != 0f) scaled[0] / start[0] else 1f
    val ky = if (start[1] != 0f) scaled[1] / start[1] else 1f
    return d - ex * (u * kx) - ey * (v * ky)
}

internal fun grownScale(scale: Float, zoom: Float) = if (scale == 0f && zoom > 1f) 0.01f * zoom else scale * zoom

internal const val MULTI_KEY = "preview-multi"

internal const val WHEEL_KEY = "preview-wheel"
internal const val WHEEL_IDLE_MS = 500L

internal fun wheelFactor(amount: Float): Float = kotlin.math.exp(-amount * 0.06f).coerceIn(0.5f, 2f)

internal fun wheelTurn(amount: Float): Float = (-amount * 5f).coerceIn(-45f, 45f)

internal fun handleTurn(from: Offset, to: Offset): Float {
    if (from.getDistance() < 1f || to.getDistance() < 1f) return 0f
    var turn = Math.toDegrees((kotlin.math.atan2(-to.y, to.x) - kotlin.math.atan2(-from.y, from.x)).toDouble()).toFloat()
    if (turn > 180f) turn -= 360f else if (turn < -180f) turn += 360f
    return turn
}

private fun wheelScaleLayer(state: EditorState, at: Offset, factor: Float, plane: FloatArray?, scale: Float, offset: Offset) {
    val planeView = plane?.let { v -> Matrix().apply { setValues(v) } }
    val about = ((at - offset) / scale).let { Pt(it.x, it.y) }.let { planeView?.inverseMap(it) ?: it }
    state.editSelected(key = WHEEL_KEY) { layer ->
        state.scene.withWorldLocation(layer, state.sampleMs) { x, y -> about.x + (x - about.x) * factor to about.y + (y - about.y) * factor }
            .withTransform("scale", *layer.scale.map { grownScale(it, factor) }.toFloatArray())
    }
}

internal fun pinchedPan(pan: Offset, about: Offset, factor: Float): Offset = pan / factor + about * (1 / factor - 1)

internal fun EditorState.zoomCanvasAbout(at: Offset, factor: Float, move: Offset, scale: Float, offset: Offset) {
    val next = (canvasZoom * factor).coerceIn(0.01f, 64f)
    val about = (at - offset) / scale - Offset(scene.width / 2f, scene.height / 2f)
    canvasPan = pinchedPan(canvasPan + move / scale, about, next / canvasZoom)
    canvasZoom = next
    zoomShown++
}

internal fun Modifier.canvasNavigation(state: EditorState, frame: () -> Triple<Float, Float, Float>, onTap: ((Int) -> Unit)? = null): Modifier = composed {
    val view by rememberUpdatedState(frame)
    val tap by rememberUpdatedState(onTap)
    (if (deskLayout) app.absentmotion.platform.previewWheel { delta, at, zoom, alt, _ ->
        val (s, ox, oy) = view()
        if (zoom || alt) state.zoomCanvasAbout(at, kotlin.math.exp(-delta.y * 0.1f), Offset.Zero, s, Offset(ox, oy))
        else { state.canvasPan -= delta * (40f / s); state.zoomShown++ }
    } else Modifier).pointerInput(state) {
        awaitEachGesture {
            var first = awaitPointerEvent(PointerEventPass.Initial)
            while (first.type != PointerEventType.Press) first = awaitPointerEvent(PointerEventPass.Initial)
            var navigating = first.buttons.isTertiaryPressed || DrawingKeys.space && first.buttons.isPrimaryPressed
            if (navigating) first.changes.forEach { it.consume() }
            val began = first.changes.first().uptimeMillis
            val origins = HashMap<PointerId, Offset>()
            first.changes.forEach { origins[it.id] = it.position }
            var before: Pair<Float, Offset>? = null
            var fingers = 0
            var moved = false
            var ended = began
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.filter { it.pressed }
                val was = navigating
                navigating = navigating || event.buttons.isTertiaryPressed ||
                    pressed.none { it.type == PointerType.Stylus } && pressed.count { it.type == PointerType.Touch } > 1
                if (navigating && !was) before = state.canvasZoom to state.canvasPan
                fingers = maxOf(fingers, pressed.count { it.type == PointerType.Touch })
                event.changes.forEach { c -> if ((c.position - origins.getOrPut(c.id) { c.position }).getDistance() > viewConfiguration.touchSlop) moved = true }
                ended = event.changes.maxOf { it.uptimeMillis }
                if (navigating) {
                    val (s, ox, oy) = view()
                    val centroid = event.calculateCentroid(useCurrent = false)
                    if (centroid.isSpecified) state.zoomCanvasAbout(centroid, event.calculateZoom(), event.calculatePan(), s, Offset(ox, oy))
                    event.changes.forEach { it.consume() }
                }
            } while (pressed.isNotEmpty())
            val onTap = tap
            if (onTap != null && fingers >= 2 && !moved && ended - began < 350) {
                before?.let { (zoom, pan) -> state.canvasZoom = zoom; state.canvasPan = pan }
                onTap(fingers)
            }
        }
    }
}

internal suspend fun EditorState.tapTarget(x: Float, y: Float): Long {
    val time = timeMs
    val hit = engine.hitTest(x, y, time)
    val list = scene.layers
    val index = list.indexOfFirst { it.id == hit }
    if (index < 0 || !list[index].locked) return hit
    for (layer in list.subList(0, index).asReversed()) {
        if (layer.locked || !layer.activeAt(time) || layer.kind in setOf("nullobj", "camera", "light", "audio")) continue
        val quad = engine.layerQuad(layer.id, time) ?: continue
        if (inside(List(4) { Offset(quad[2 * it], quad[2 * it + 1]) }, Offset(x, y))) return layer.id
    }
    return 0L
}

private fun gizmoSurface(contour: Path?, quad: FloatArray?, scale: Float, offset: Offset): Path? {
    val shape = contour ?: quad?.let { corners ->
        Path().apply {
            moveTo(corners[0], corners[1])
            for (i in 1..3) lineTo(corners[2 * i], corners[2 * i + 1])
            close()
        }
    } ?: return null
    val toScreen = androidx.compose.ui.graphics.Matrix(floatArrayOf(
        scale, 0f, 0f, 0f,
        0f, scale, 0f, 0f,
        0f, 0f, 1f, 0f,
        offset.x, offset.y, 0f, 1f,
    ))
    return Path().apply { addPath(shape); transform(toScreen) }
}

private fun inside(quad: List<Offset>, at: Offset): Boolean {
    var sign = 0
    for (i in 0..3) {
        val a = quad[i]
        val b = quad[(i + 1) % 4]
        val cross = (b.x - a.x) * (at.y - a.y) - (b.y - a.y) * (at.x - a.x)
        val s = if (cross > 0) 1 else if (cross < 0) -1 else 0
        if (s != 0) { if (sign != 0 && s != sign) return false; sign = s }
    }
    return true
}

@Composable
private fun LayerPointsOverlay(points: LayerPoints, world: FloatArray, scale: Float, offset: Offset) {
    Canvas(Modifier.fillMaxSize()) {
        val shown = points.points.map { p -> (if (points.scene) Offset(p.x, p.y).takeIf { it.x.isFinite() && it.y.isFinite() } else world.projected(p)?.let { Offset(it.x, it.y) })?.let { it * scale + offset } }
        val line = 1.2.dp.toPx()
        val guide = points.guide.map { p -> world.projected(p)?.let { Offset(it.x, it.y) * scale + offset } }
        for (i in 1 until guide.size) {
            val from = guide[i - 1] ?: continue
            val to = guide[i] ?: continue
            drawLine(Color.Black.copy(alpha = 0.35f), from, to, line * 2.5f)
            drawLine(Color.White.copy(alpha = 0.8f), from, to, line)
        }
        for ((a, b) in points.lines) {
            val from = shown.getOrNull(a) ?: continue
            val to = shown.getOrNull(b) ?: continue
            drawLine(Color.Black.copy(alpha = 0.5f), from, to, line * 2.5f)
            drawLine(Am.Accent, from, to, line)
        }
        shown.forEachIndexed { i, at ->
            if (at == null) return@forEachIndexed
            val chosen = i == points.selected
            val r = (if (chosen) 8 else 6).dp.toPx()
            drawCircle(Color.Black.copy(alpha = 0.55f), r + 1.5.dp.toPx(), at)
            drawCircle(if (chosen) Am.Accent else Am.Gold, r, at)
            drawCircle(Color.White, r * 0.35f, at)
        }
    }
}
