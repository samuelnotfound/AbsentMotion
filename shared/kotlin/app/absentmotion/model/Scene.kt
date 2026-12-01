package app.absentmotion.model

import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlin.random.Random

const val NATIVE_AMVER = "1002592"

private val MotionBlurLayers = setOf("shape", "text", "drawing", "model", "embedScene")

@JvmInline
value class Scene(val node: XmlNode) {
    val title: String get() = node["title"] ?: ""
    val fromAlight: Boolean get() = node["am"]?.startsWith("com.alightcreative") == true || node["alightImport"] == "true" || node["amver"].let { it != null && it != NATIVE_AMVER }
    val width: Int get() = node["width"]?.toIntOrNull() ?: 1080
    val height: Int get() = node["height"]?.toIntOrNull() ?: 1080
    val fps: Int get() = node["fps"]?.toIntOrNull()?.takeIf { it > 0 } ?: 30
    val bgColor: Int get() = parseColor(node["bgcolor"]) ?: 0
    val totalTime: Int get() = node["totalTime"]?.toIntOrNull() ?: 0
    val depthOrder: Boolean get() = node["depthOrder"] == "true"
    val pieceOrder: Boolean get() = node["depthSort"] == "piece"
    val motionBlurAngle: Int get() = (node["motionBlurAngle"]?.toIntOrNull() ?: 180).coerceIn(0, 360)

    internal fun withMotionBlurAngle(angle: Int): Scene = Scene(node.with("motionBlurAngle", angle.coerceIn(0, 360).toString()))

    val isElement: Boolean get() = node["type"] == "element"

    val precompose: String get() = node["precompose"] ?: "dynamicResolution"

    val retime: String get() = node["retime"] ?: "off"

    val retimeIn: Int get() = node["retimeIn"]?.toIntOrNull() ?: 0
    val retimeOut: Int get() = node["retimeOut"]?.toIntOrNull() ?: 0

    val layers: List<Layer> get() = node.children.filter { it.name in LAYER_TAGS }.map { Layer(it) }

    val media: List<MediaDeclaration> get() = node.children.filter { it.name == "media" }.map(::MediaDeclaration)

    fun media(uri: String): MediaDeclaration? = media.firstOrNull { it.uri == uri }
    fun isMissing(uri: String): Boolean = media(uri)?.node?.get("missing") == "true"

    val bookmarks: List<Int> get() = node.children.filter { it.name == "bookmark" }.mapNotNull { it["t"]?.toIntOrNull() }.sorted()

    fun withBookmarkToggled(frame: Int): Scene {
        val here = { n: XmlNode -> n.name == "bookmark" && n["t"]?.toIntOrNull()?.let { frameAt(it) == frame } == true }
        return if (node.children.any(here)) Scene(node.copy(children = node.children.filterNot(here)))
        else withBookmarks(listOf(frameStart(frame)))
    }

    fun withBookmarks(times: List<Int>): Scene {
        val have = bookmarks.toHashSet()
        val added = times.distinct().filter { it !in have }.sorted().map { XmlNode("bookmark", mapOf("t" to "$it")) }
        if (added.isEmpty()) return this
        val kept = node.children.filter { it.name != "bookmark" }
        val all = (node.children.filter { it.name == "bookmark" } + added).sortedBy { it["t"]?.toIntOrNull() ?: 0 }
        val index = kept.indexOfFirst { it.name in LAYER_TAGS }.let { if (it < 0) kept.size else it }
        return Scene(node.copy(children = kept.take(index) + all + kept.drop(index)))
    }

    fun withMedia(media: MediaDeclaration): Scene {
        if (this.media(media.uri) != null) return this
        val index = node.children.indexOfFirst { it.name == "bookmark" || it.name in LAYER_TAGS }.let { if (it < 0) node.children.size else it }
        return Scene(node.copy(children = node.children.toMutableList().also { it.add(index, media.node) }))
    }

    fun layer(id: Long): Layer? = node.children.firstOrNull { it.name in LAYER_TAGS && (it["id"]?.toLongOrNull() ?: 0L) == id }?.let { Layer(it) }

    fun layerAt(id: Long, timeMs: Int): Layer? = layer(id)?.at(timeMs, fps)

    fun frameStart(frame: Int): Int = Math.floorDiv(frame * 1000L, fps.toLong()).toInt()
    fun frameAt(timeMs: Int): Int = frameOfMs(timeMs.toLong(), fps).toInt()
    fun frameTime(frame: Int): Int = ((2 * frame + 1) * 500L / fps).toInt()
    fun frameEnd(frame: Int): Int = frameStart(frame + 1) - 1
    fun endTimeFor(frame: Int, durationMs: Int): Int = frameEnd(frameAt(frameStart(frame) + durationMs.coerceAtLeast(1) - 1))
    fun firstShownFrame(start: Int): Int = frameAt(start).let { if (frameTime(it) < start) it + 1 else it }
    fun lastShownFrame(end: Int): Int = frameAt(end).let { if (frameTime(it) > end) it - 1 else it }
    fun showsAnyFrame(start: Int, end: Int): Boolean = firstShownFrame(start) <= lastShownFrame(end)
    val lastFrame: Int get() = frameAt(totalTime)
    val workAreaStartFrame: Int get() = (workAreaFrame("workAreaStart") ?: 0).coerceIn(0, lastFrame.coerceAtLeast(0))
    val workAreaEndFrame: Int get() = (workAreaFrame("workAreaEnd") ?: lastFrame.coerceAtLeast(0) + 1)
        .coerceIn(workAreaStartFrame + 1, lastFrame.coerceAtLeast(0) + 1)

    val workArea: IntRange get() = workAreaStartFrame until workAreaEndFrame

    private fun workAreaFrame(edge: String): Int? =
        node[edge + "Ms"]?.toIntOrNull()?.let(::nearestFrameBoundary) ?: node[edge]?.toIntOrNull()

    private fun nearestFrameBoundary(timeMs: Int): Int = Math.floorDiv(timeMs.toLong() * fps + 500L, 1000L)
        .coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    fun withWorkArea(startFrame: Int, endFrame: Int): Scene {
        val last = lastFrame.coerceAtLeast(0)
        val start = startFrame.coerceIn(0, last)
        val end = endFrame.coerceIn(start + 1, last + 1)
        val startMs = node["workAreaStartMs"]?.toIntOrNull()?.takeIf { nearestFrameBoundary(it) == start } ?: frameStart(start)
        val endMs = node["workAreaEndMs"]?.toIntOrNull()?.takeIf { nearestFrameBoundary(it) == end } ?: frameStart(end)
        return Scene(node.with("workAreaStartMs", startMs.toString()).with("workAreaEndMs", endMs.toString())
            .with("workAreaStart", start.toString()).with("workAreaEnd", end.toString()))
    }

    fun drawnFrames(start: Int, end: Int): Int = (frameAt(end) - frameAt(start - 1)).coerceAtLeast(0)

    fun movedClip(layer: Layer, start: Int, keepEnd: Boolean = false): Layer {
        val moved = layer.movedTo(start)
        val count = drawnFrames(layer.startTime, layer.endTime)
        if (count == 0 || drawnFrames(moved.startTime, moved.endTime) == count) return moved
        val from = if (keepEnd) frameStart(frameAt(moved.endTime) - count + 1) else start
        val to = if (keepEnd) moved.endTime else frameStart(frameAt(start - 1) + 1 + count) - 1
        return moved.copy(node = moved.node.with("startTime", "$from").with("endTime", "$to"))
    }

    fun withTitle(title: String) = Scene(node.with("title", title))
    fun withDepthOrder(on: Boolean) = Scene(node.with("depthOrder", on.toString()))
    fun withPieceOrder(on: Boolean) = Scene(node.with("depthSort", if (on) "piece" else "layer"))
    fun mixing(layer: Layer): Boolean = depthOrder && pieceOrder && layer.mixesPieces
    fun withMixing(id: Long, on: Boolean): Scene =
        (if (on) withDepthOrder(true).withPieceOrder(true) else this).update(id) { it.withMixPieces(on) }

    fun withSettings(width: Int, height: Int, fps: Int, bgColor: Int): Scene {
        var next = node.with("width", width.toString()).with("height", height.toString())
            .with("exportWidth", width.toString()).with("exportHeight", height.toString())
            .with("fps", fps.toString()).with("bgcolor", formatColor(bgColor))
        if (fps != this.fps) {
            for (edge in listOf("workAreaStart", "workAreaEnd")) {
                val ms = node[edge + "Ms"]?.toIntOrNull() ?: node[edge]?.toIntOrNull()?.let(::frameStart) ?: continue
                next = next.with(edge + "Ms", ms.toString()).with(edge, Scene(next).nearestFrameBoundary(ms).toString())
            }
        }
        return Scene(next)
    }

    fun update(id: Long, timeMs: Int? = null, change: (Layer) -> Layer): Scene = withChildren(
        node.children.map {
            if (it.name !in LAYER_TAGS || Layer(it).id != id) it
            else change(if (timeMs == null) Layer(it) else Layer(it).at(timeMs, fps)).node
        },
    )

    fun updateAll(ids: Set<Long>, timeMs: Int? = null, change: (Layer) -> Layer): Scene = withChildren(
        node.children.map {
            if (it.name !in LAYER_TAGS || Layer(it).id !in ids) it
            else change(if (timeMs == null) Layer(it) else Layer(it).at(timeMs, fps)).node
        },
    )

    fun add(layer: Layer, media: List<MediaDeclaration> = emptyList()): Scene {
        var next = media.fold(this) { scene, record -> scene.withMedia(record) }
        layer.node.mediaUris().forEach { uri ->
            next = next.withMedia(MediaDeclaration(XmlNode("media", mapOf("uri" to uri))))
        }
        return next.withChildren(next.node.children + unique(layer).node)
    }

    fun freeLayerId(): Long = generateSequence { Layer.newId() }.first { layer(it) == null }

    private fun unique(layer: Layer): Layer = if (this.layer(layer.id) == null) layer else layer.withId(freeLayerId())

    fun remove(id: Long): Scene = withChildren(node.children.filterNot { it.name in LAYER_TAGS && Layer(it).id == id }.map { it.withoutValueLinks(setOf(id)) })

    fun reorder(id: Long, index: Int): Scene = move(id, index).let { moved ->
        if (moved.layer(id)?.node?.get("pathLayer") == null) moved else moved.update(id) { it.copy(node = it.node.with("pathLayer", null)) }
    }

    fun move(id: Long, index: Int): Scene {
        val moving = layer(id) ?: return this
        val others = layers.filterNot { it.id == id }.toMutableList()
        others.add(index.coerceIn(0, others.size), moving)
        return withLayers(others)
    }

    internal fun withLayers(list: List<Layer>): Scene = withChildren(node.children.filterNot { it.name in LAYER_TAGS } + list.map { it.node })

    fun addAbove(layer: Layer, below: Long): Scene {
        val list = layers
        val index = list.indexOfFirst { it.id == below }
        if (index < 0) return add(layer)
        var end = index + 1
        if (!list.isMask(index)) while (end < list.size && list[end].leansOnBelow) end++
        val unique = unique(layer)
        return add(unique).move(unique.id, end)
    }

    fun withCopiesAbove(copies: Map<Long, Layer>): Scene {
        val list = layers
        val out = ArrayList<Layer>(list.size + copies.size)
        var i = 0
        while (i < list.size) {
            var end = i
            while (end < list.size && list[end].id in copies && list.isMask(end)) end++
            if (end == i && list[i].id in copies) {
                end = i + 1
                while (end < list.size && (list[end].id in copies || list[end].leansOnBelow)) end++
            }
            if (end == i) {
                out += list[i++]
                continue
            }
            val block = list.subList(i, end)
            out += block
            out += block.filter { it.id in copies }.map { copies.getValue(it.id) }
            i = end
        }
        return withLayers(out)
    }

    private fun withChildren(children: List<XmlNode>): Scene {
        val end = children.filter { it.name in LAYER_TAGS }.maxOfOrNull { Layer(it).endTime } ?: 0
        val before = identitySet(node.children)
        val after = identitySet(children)
        val dropped = node.children.filterNot { it in after }.flatMapTo(HashSet()) { it.mediaUris() }
        if (dropped.isNotEmpty()) dropped -= children.filterNot { it in before }.flatMapTo(HashSet()) { it.mediaUris() }
        val removed = if (dropped.isEmpty()) dropped else dropped - node.copy(children = children).mediaUris()
        return Scene(node.copy(children = children.filterNot { it.name == "media" && it["uri"] in removed }).with("totalTime", "$end"))
    }

    private fun identitySet(nodes: List<XmlNode>): Set<XmlNode> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<XmlNode, Boolean>(nodes.size * 2)).apply { addAll(nodes) }

    fun toXml(): String = node.with("modifiedTime", "${System.currentTimeMillis()}").toXml()

    companion object {
        val LAYER_TAGS = setOf("shape", "text", "drawing", "embedScene", "camera", "audio", "nullobj", "model", "light")

        fun parse(xml: String) = Scene(XmlNode.parse(xml).withoutAnyValueLinks())

        fun create(title: String, width: Int, height: Int, fps: Int, bgColor: Int) = Scene(
            XmlNode(
                "scene",
                linkedMapOf(
                    "title" to title, "width" to "$width", "height" to "$height",
                    "exportWidth" to "$width", "exportHeight" to "$height", "precompose" to "dynamicResolution",
                    "bgcolor" to formatColor(bgColor), "totalTime" to "0", "fps" to "$fps", "depthOrder" to "true",
                    "amver" to NATIVE_AMVER, "ffver" to "106",
                    "am" to "app.absentmotion", "amplatform" to "android", "retime" to "freeze", "retimeAdaptFPS" to "false",
                ),
            ),
        )
    }
}

enum class LabelColour(val id: String, val start: Int, val end: Int) {
    Ruby("+ruby", 0xFFE0314B.toInt(), 0xFF9E1B32.toInt()), Red("+red", 0xFFFF6B5E.toInt(), 0xFFD93A2E.toInt()),
    Orange("+orange", 0xFFFFA64D.toInt(), 0xFFE07A1F.toInt()), Yellow("+yellow", 0xFFFFD84D.toInt(), 0xFFE8B80C.toInt()),
    Green("+green", 0xFF5FD38D.toInt(), 0xFF2E9E5B.toInt()), Blue("+blue", 0xFF4FB3F6.toInt(), 0xFF2480D6.toInt()),
    DarkBlue("+darkblue", 0xFF3D5AE0.toInt(), 0xFF1F2F8F.toInt()), Purple("+purple", 0xFFA46BF0.toInt(), 0xFF6F3BC4.toInt()),
    Magenta("+magenta", 0xFFEC5FC2.toInt(), 0xFFB5278F.toInt()), Gray("+gray", 0xFFD4D7DD.toInt(), 0xFF9096A0.toInt()),
    Black("+black", 0xFF5B6070.toInt(), 0xFF2A2D38.toInt()),
}

private val FOLLOWS_BELOW = setOf("absent.movealongpath", "absent.repeatalongpath")

internal fun frameOfMs(timeMs: Long, fps: Int): Long = Math.floorDiv((timeMs + 1) * fps - 1, 1000L)

internal fun List<Layer>.isMask(index: Int): Boolean = index > 0 && this[index].node["clippingMask"] == "true"

internal fun XmlNode.followsBelow(text: Boolean): Boolean = this["hidden"] != "true" && (this["id"] in FOLLOWS_BELOW ||
    (text && this["id"] == "absent.textpath" && effectProperty("shape")?.let { p -> (listOfNotNull(p["value"]) + p.keyframes.map { it.v }).any { it.finiteFloat()?.roundToInt() == 2 } } == true))

internal val Layer.leansOnBelow: Boolean
    get() = node["clippingMask"] == "true" || effects.any { it.followsBelow(kind == "text") }

fun Scene.pinnedPath(layer: Layer): Layer {
    if (layer.node["pathLayer"] != null || layer.effects.none { it.followsBelow(layer.kind == "text") }) return layer
    val list = layers
    val below = list.getOrNull(list.indexOfFirst { it.id == layer.id } - 1) ?: return layer
    return layer.copy(node = layer.node.with("pathLayer", "${below.id}"))
}

fun Layer.withPinnedClock(): Layer =
    if (nested == null || node["retimeLength"] != null) this else copy(node = node.with("retimeLength", "${endTime - startTime + nestedCut}"))

data class Layer(val node: XmlNode, val t: Float = 0f, val snap: ClosedFloatingPointRange<Float> = t..t, val displayNumbers: Map<PropRef, FloatArray> = emptyMap()) {
    val mediaFill: MediaFill? get() {
        if (fillType != "media") return null
        val uri = node["fillImage"] ?: node["fillVideo"] ?: return null
        return MediaFill(uri, node["fillImage"] == null,
            MediaFillMode.entries.firstOrNull { it.xml == node["mediaFillMode"] } ?: MediaFillMode.Fill,
            node["inTime"]?.toIntOrNull() ?: 0, node["outTime"]?.toIntOrNull() ?: Int.MAX_VALUE,
            node["speed"]?.finiteFloat() ?: 1f)
    }

    val id: Long get() = node["id"]?.toLongOrNull() ?: 0
    val kind: String get() = node.name
    val canToggle3D: Boolean get() = kind == "shape" || kind == "text" || kind == "drawing" || kind == "embedScene" || kind == "nullobj"
    val uses3D: Boolean get() = kind == "camera" || kind == "light" || kind == "model" || when (node["threeD"]) {
        "true" -> true
        "false" -> false
        else -> canToggle3D && (hasDepthComponent("location", 2) || hasDepthComponent("tilt", 0) || hasDepthComponent("tilt", 1))
    }
    internal val canChooseRenderSpace: Boolean get() = kind == "embedScene"
    internal val canToggleMotionBlur: Boolean get() = kind in MotionBlurLayers
    internal val motionBlurEnabled: Boolean get() = canToggleMotionBlur && node["motionBlur"] == "true"
    internal fun withMotionBlur(on: Boolean): Layer = if (canToggleMotionBlur) copy(node = node.with("motionBlur", "true".takeIf { on })) else this
    internal val collapsesTransforms: Boolean get() = canChooseRenderSpace &&
        (node["collapseTransforms"]?.let { it == "true" } ?: (node["renderSpace"] == "scene"))
    internal val rendersIn3D: Boolean get() = uses3D || collapsesTransforms
    internal val applies3DTransforms: Boolean get() = uses3D

    internal fun withThreeD(on: Boolean): Layer = copy(node = node.with("threeD", on.toString()))

    internal fun withCollapsedTransforms(on: Boolean): Layer = if (canChooseRenderSpace) copy(node = node.with("collapseTransforms", on.toString())) else this

    private fun hasDepthComponent(name: String, component: Int): Boolean {
        val property = node.child("transform")?.child(name) ?: return false
        val axis = property.axis(component)
        val values = axis ?: property
        val index = if (axis == null) component else 0
        fun nonzero(value: String?) = value?.split(',')?.getOrNull(index)?.trim()?.finiteFloat()?.let { it != 0f } == true
        return nonzero(values["value"]) || values.keyframes.any { nonzero(it.v) }
    }

    val link: String? get() = node["link"]

    val nested: Scene? get() = if (kind == "embedScene") node.child("scene")?.let(::Scene) else null
    val label: String get() = node["label"] ?: if (kind == "text") content else ""
    val shape: String get() = node["s"] ?: ""
    val startTime: Int get() = node["startTime"]?.toIntOrNull() ?: 0
    val endTime: Int get() = maxOf(startTime, node["endTime"]?.toIntOrNull() ?: 0)
    val hidden: Boolean get() = node["hidden"] == "true"
    val locked: Boolean get() = node["lock"] == "all"
    val timingLocked: Boolean get() = node["lock"] == "all" || node["lock"] == "timing"
    val mixesPieces: Boolean get() = node["mixPieces"] != "false"
    fun withMixPieces(on: Boolean) = copy(node = node.with("mixPieces", if (on) null else "false"))
    val fillType: String get() = node["fillType"] ?: "none"
    val fillColor: Int get() = parseColor(element(PropRef.FillColor)?.valueAt(t)) ?: 0xFFFFFFFF.toInt()

    val location: FloatArray get() = transform("location", 0f, 0f, 0f)
    val pivot: FloatArray get() = transform("pivot", 0f, 0f, 0f)
    val scale: FloatArray
        get() {
            val xy = transform("scale", 1f, 1f).copyOf(2)
            if (!uses3D) return xy
            val legacy = if (kind == "nullobj" || kind == "model") kotlin.math.sqrt(kotlin.math.abs(xy[0] * xy[1])) else 1f
            return transform("scale", 1f, 1f, legacy)
        }
    val opacity: Float get() = transform("opacity", 1f)[0]

    val rotation: Float get() = -transform("rotation", 0f)[0]

    val skew: FloatArray get() = transform("skew", 0f, 0f).let { floatArrayOf(Math.toDegrees(it[0].toDouble()).toFloat(), Math.toDegrees(it[1].toDouble()).toFloat()) }

    val tilt: FloatArray get() = transform("tilt", 0f, 0f)

    private val sharedRotation by lazy {
        val pitch = propertyElement(PropRef.Tilt) ?: XmlNode("tilt")
        val roll = propertyElement(PropRef.Rotation) ?: XmlNode("rotation")
        val nodes = sequenceOf(pitch, roll) + pitch.children.asSequence().filter { it.name == "axis" }
        if (nodes.any { node -> node.children.any { it.name == "valueLink" || (it.name == "kf" && it.children.isNotEmpty()) } }) null
        else XmlNode(PropRef.RotationXYZ.name)
            .withAxis(0, pitch.axisTrack(0, "0,0"))
            .withAxis(1, pitch.axisTrack(1, "0,0"))
            .withAxis(2, roll.axisTrack(0, "0"))
            .joinTransformAxes(PropRef.RotationXYZ)
    }

    internal val rotationDimensionsSeparated: Boolean get() = node["rotationDimensionsSeparated"] == "true" || sharedRotation == null

    internal fun withRotationDimensionsSeparated(separated: Boolean): Layer? {
        val track = sharedRotation
        if (!separated && track == null) return null
        val result = if (track != null) withJoinedRotation(track) else this
        return result.copy(node = result.node.with("rotationDimensionsSeparated", if (separated) "true" else null))
    }

    private fun withJoinedRotation(track: XmlNode): Layer {
        fun project(ref: PropRef, components: IntRange): XmlNode {
            val property = propertyElement(ref) ?: XmlNode(ref.name)
            fun values(raw: String?) = raw?.split(',').orEmpty().let { parts ->
                components.joinToString(",") { parts.getOrElse(it) { "0" } }
            }
            val kept = property.copy(children = property.children.filterNot { it.name == "axis" || it.name == "kf" })
            val keys = track.keyframes
            return if (keys.isEmpty()) kept.with("value", values(track["value"]))
            else kept.withKeyframes(keys.map { it.copy(v = values(it.v)) })
        }
        return withPropertyElement(PropRef.Tilt, project(PropRef.Tilt, 0..1))
            .withPropertyElement(PropRef.Rotation, project(PropRef.Rotation, 2..2))
    }

    fun transform(name: String, vararg defaults: Float): FloatArray =
        displayNumbers[PropRef(PropRef.Kind.Transform, name)]?.let { values -> defaults.copyOf().also { values.copyInto(it, endIndex = minOf(values.size, it.size)) } } ?: floats(node.child("transform")?.child(name)?.valueAt(t), defaults)

    fun propText(name: String): String? = element(PropRef.shape(name))?.valueAt(t)

    fun prop(name: String): FloatArray? = propText(name)?.let { floats(it, FloatArray(0)) }

    fun activeAt(timeMs: Int): Boolean = !hidden && timeMs in startTime..endTime

    fun at(timeMs: Int, fps: Int): Layer {
        val length = (endTime - startTime).coerceAtLeast(1).toFloat()
        val frame = frameOfMs(timeMs.toLong(), fps)
        fun edge(f: Long) = (f * 1000 / fps - startTime - 0.5f) / length
        return copy(t = (timeMs - startTime) / length, snap = edge(frame)..edge(frame + 1))
    }

    fun timeOf(time: Float): Int = (startTime + time * (endTime - startTime)).roundToInt()

    fun withLabel(label: String) = copy(node = node.with("label", label))

    val labelColour: LabelColour? get() = LabelColour.entries.firstOrNull { it.id == node["tag"] }

    fun withLabelColour(colour: LabelColour?) = copy(node = node.with("tag", colour?.id))
    fun withHidden(hidden: Boolean) = copy(node = node.with("hidden", if (hidden) "true" else null))
    fun withLock(lock: String?) = copy(node = node.with("lock", lock))
    fun withId(id: Long) = copy(node = node.with("id", "$id"))

    fun withTimes(startTime: Int, endTime: Int) = copy(
        node = node.retimed(this.startTime, this.endTime, startTime, endTime).with("startTime", "$startTime").with("endTime", "$endTime"),
    )

    fun movedTo(startTime: Int) = copy(node = node.with("startTime", "$startTime").with("endTime", "${startTime + endTime - this.startTime}"))

    fun withFill(type: String, color: Int? = null): Layer =
        copy(node = node.with("fillType", type)).let { if (color == null) it else it.withValue(PropRef.FillColor, formatColor(color)) }

    fun withTransform(name: String, vararg values: Float): Layer {
        val ref = PropRef(PropRef.Kind.Transform, name)
        val separated = when (ref) {
            PropRef.Location -> positionDimensionsSeparated
            PropRef.Scale -> scaleDimensionsSeparated
            else -> false
        }
        val next = if (ref == PropRef.Scale && !separated && values.size == 2 && propertyElement(ref)?.hasDepthScale() == true)
            values + transform("scale", 1f, 1f, 1f)[2] else values
        return if (separated) withTransformAxes(ref, *next) else withValue(ref, formatFloats(next))
    }

    internal val positionDimensionsSeparated: Boolean
        get() = node["positionDimensionsSeparated"] == "true" ||
            propertyElement(PropRef.Location)?.children?.any { it.name == "axis" } == true

    internal fun withPositionDimensionsSeparated(separated: Boolean): Layer? {
        if (separated) return copy(node = node.with("positionDimensionsSeparated", "true"))
        val location = propertyElement(PropRef.Location)
        val combined = if (location == null) this else withElement(PropRef.Location, location.joinTransformAxes(PropRef.Location) ?: return null)
        return combined.copy(node = combined.node.with("positionDimensionsSeparated", null))
    }

    internal fun withTransformAxes(ref: PropRef, vararg values: Float): Layer {
        val before = if (ref == PropRef.Scale) scale else transform(ref.name, *floats(ref.axisDefaults(), FloatArray(0)))
        return values.indices.fold(this) { layer, index ->
            if (values[index] == before.getOrElse(index) { 0f }) layer
            else layer.withValue(ref.copy(component = index), formatFloats(floatArrayOf(values[index])))
        }
    }

    fun withRotation(degrees: Float): Layer {
        if (!uses3D || rotationDimensionsSeparated) return withTransform("rotation", -degrees)
        val angle = tilt
        return withValue(PropRef.RotationXYZ, formatFloats(floatArrayOf(angle[0], angle[1], -degrees)))
    }

    fun withSkew(x: Float, y: Float) = withTransform("skew", Math.toRadians(x.toDouble()).toFloat(), Math.toRadians(y.toDouble()).toFloat())

    fun withTilt(x: Float, y: Float): Layer {
        if (!uses3D) return withTransform("tilt", x, y)
        if (rotationDimensionsSeparated) return withTransformAxes(PropRef.Tilt, x, y)
        return withValue(PropRef.RotationXYZ, formatFloats(floatArrayOf(x, y, -rotation)))
    }

    val scaleLinked: Boolean get() = node["scaleLinked"] != "false"

    fun withScaleLinked(linked: Boolean): Layer {
        if (linked == scaleLinked) return this
        return copy(node = node.with("scaleLinked", if (linked) null else "false"))
    }

    internal fun withScaleOnAxis(axis: Int, value: Float, start: FloatArray = scale): Layer {
        val original = start[axis]
        val multiplier = if (original != 0f) value / original else null
        val allZero = start.all { it == 0f }
        val scaled = FloatArray(start.size) { index ->
            when {
                index == axis -> value
                !scaleLinked -> start[index]
                multiplier != null -> start[index] * multiplier
                allZero -> value
                else -> start[index]
            }
        }
        return withTransform("scale", *scaled)
    }

    private fun XmlNode.hasDepthScale(): Boolean = this["value"]?.count { it == ',' } == 2 ||
        keyframes.any { it.v.count { c -> c == ',' } == 2 } ||
        children.any { it.name == "axis" && it["index"] == "2" }

    private val sharedScale by lazy { propertyElement(PropRef.Scale)?.joinTransformAxes(PropRef.Scale) }

    internal val scaleDimensionsSeparated: Boolean
        get() {
            if (node["scaleDimensionsSeparated"] == "true") return true
            val scale = propertyElement(PropRef.Scale) ?: return false
            val hasAxisKeys = scale.children.any { it.name == "axis" && it.isKeyframed }
            if (!hasAxisKeys) return false
            return (!scaleLinked && node["scaleDimensionsSeparated"] == null) || sharedScale == null
        }

    internal fun withScaleDimensionsSeparated(separated: Boolean): Layer? {
        if (separated) return copy(node = node.with("scaleDimensionsSeparated", "true"))
        val scale = propertyElement(PropRef.Scale)
        val combined = if (scale == null) this else withElement(PropRef.Scale, scale.joinTransformAxes(PropRef.Scale) ?: return null)
        return combined.copy(node = combined.node.with("scaleDimensionsSeparated", "false"))
    }

    fun withProp(name: String, type: String, value: String): Layer {
        val ref = PropRef.shape(name)
        return if (element(ref) != null) withValue(ref, value)
        else copy(node = node.copy(children = node.children + XmlNode("property", linkedMapOf("name" to name, "type" to type, "value" to value))))
    }

    fun withProp(name: String, type: String, vararg values: Float): Layer = withProp(name, type, formatFloats(values))

    fun element(ref: PropRef): XmlNode? {
        val index = ref.component ?: return propertyElement(ref)
        return propertyElement(ref)?.axisTrack(index, ref.axisDefaults())
    }

    internal fun propertyElement(ref: PropRef): XmlNode? = when (ref.kind) {
        PropRef.Kind.Effect -> effects.getOrNull(ref.effectIndex)?.effectProperty(ref.name)
        PropRef.Kind.Transform -> if (ref == PropRef.RotationXYZ) sharedRotation else node.child("transform")?.child(ref.name)
        PropRef.Kind.Child -> node.path(ref.name)
        PropRef.Kind.Property -> node.children.firstOrNull { it.name == "property" && it["name"] == ref.name }
    }

    internal fun withElement(ref: PropRef, element: XmlNode): Layer {
        if (ref == PropRef.RotationXYZ) return withJoinedRotation(element)
        val index = ref.component ?: return withPropertyElement(ref, element)
        val property = propertyElement(ref) ?: XmlNode(ref.name, mapOf("value" to ref.axisDefaults()))
        if (property.children.any { it.name == "valueLink" && (it["component"]?.toIntOrNull() ?: 0) == index }) return this
        return withPropertyElement(ref, property.withAxis(index, element))
    }

    private fun withPropertyElement(ref: PropRef, element: XmlNode): Layer = copy(
        node = when (ref.kind) {
            PropRef.Kind.Effect -> withEffect(ref.effectIndex) { effect ->
                val old = effect.effectProperty(ref.name)
                val value = element.with("name", ref.name).copy(name = "property")
                effect.copy(children = if (old == null) effect.children + value else effect.children.map { if (it === old) value else it })
            }.node
            PropRef.Kind.Transform -> node.withChild("transform", (node.child("transform") ?: XmlNode("transform")).withChild(ref.name, element))
            PropRef.Kind.Child -> node.withPath(ref.name, element)
            PropRef.Kind.Property -> node.copy(children = node.children.map { if (it.name == "property" && it["name"] == ref.name) element else it })
        },
    )

    fun withValue(ref: PropRef, value: String): Layer =
        withElement(ref, (element(ref) ?: XmlNode(ref.name)).withValueAt(t, value, snap))

    fun keyframes(ref: PropRef): List<Keyframe> = element(ref)?.keyframes ?: emptyList()

    fun onKeyframe(ref: PropRef): Boolean = element(ref)?.hasVectorKeyAt(snap) == true

    fun withKeyframeToggled(ref: PropRef, fallback: String): Layer {
        val element = element(ref) ?: XmlNode(ref.name, mapOf("value" to fallback))
        return withElement(ref, element.withVectorKeyToggled(t, snap))
    }

    internal fun easingElement(ref: PropRef): XmlNode? {
        val element = element(ref) ?: return null
        return if (ref == PropRef.Scale && !scaleDimensionsSeparated) sharedScale else element
    }

    fun easing(ref: PropRef): Easing? {
        val element = easingElement(ref) ?: return null
        val index = element.stretchAt(snap)
        return if (index < 0) null else Easing.parse(element.keyframes[index].e)
    }

    fun stretchProgress(ref: PropRef): Float? {
        val element = easingElement(ref) ?: return null
        val index = element.stretchAt(snap)
        if (index < 0) return null
        val keys = element.keyframes
        val span = keys[index].t - keys[index - 1].t
        return if (span > 0f) (t - keys[index - 1].t) / span else null
    }

    fun withEasing(ref: PropRef, easing: Easing): Layer {
        val element = easingElement(ref) ?: return this
        val index = element.stretchAt(snap)
        if (index < 0) return this
        val text = easing.takeUnless { it.isLinear }?.toString()
        return withElement(ref, element.withKeyframes(element.keyframes.toMutableList().also { it[index] = it[index].copy(e = text) }))
    }

    fun withEasingEverywhere(ref: PropRef, easing: Easing): Layer {
        val element = easingElement(ref) ?: return this
        val text = easing.takeUnless { it.isLinear }?.toString()
        return withElement(ref, element.withKeyframes(element.keyframes.mapIndexed { i, k -> if (i == 0) k else k.copy(e = text) }))
    }

    fun keyframeTimes(scope: KeyScope? = null): List<Int> {
        val out = sortedSetOf<Int>()
        fun walk(n: XmlNode) {
            if (n.name == "speedMap") {
                if (scope?.ref != SpeedRef) return
                val timing = VideoTiming(this)
                n.keyframes.forEach { out.add(startTime + timing.localMs(it.t.toDouble() / 1_000_000).roundToInt()) }
            } else if (n.name == "kf") n["t"]?.finiteFloat()?.let { out.add(timeOf(it)) }
            else if (n.name != "scene") n.children.forEach(::walk)
        }
        val scoped = if (scope == null) node else scopeNode(scope) ?: return emptyList()
        if (scope?.ref == PropRef.Scale && scoped.children.any { it.name == "axis" }) {
            for (axis in 0..(if (uses3D) 2 else 1)) walk(scoped.axisTrack(axis, PropRef.Scale.axisDefaults()))
        } else {
            walk(scoped)
        }
        return out.toList()
    }

    fun otherKeyframeTimes(scope: KeyScope): List<Int> = keyframeTimes() - keyframeTimes(scope).toSet()

    private fun scopeNode(scope: KeyScope): XmlNode? = if (scope.ref != null) element(scope.ref) else effects.getOrNull(scope.effectIndex)

    companion object {
        private val nextId = AtomicLong(Random.nextLong(ID_SPAN))
        private const val ID_SPAN = 89_999_999L

        fun newId(): Long = 10_000_000 + Math.floorMod(nextId.getAndIncrement(), ID_SPAN)
    }
}

internal fun floats(text: String?, defaults: FloatArray): FloatArray {
    val parsed = text?.split(',')?.map { it.trim().finiteFloat() }?.dropLastWhile { it == null } ?: emptyList()
    return FloatArray(maxOf(parsed.size, defaults.size)) { parsed.getOrNull(it) ?: defaults.getOrElse(it) { 0f } }
}

fun formatFloats(values: FloatArray): String = values.joinToString(",") { String.format(Locale.US, "%.6f", if (it.isFinite()) it else 0f) }

fun parseColor(text: String?): Int? = text?.removePrefix("#")?.takeIf { it.length == 8 }?.toLongOrNull(16)?.toInt()

fun formatColor(argb: Int): String = String.format(Locale.US, "#%08x", argb)
