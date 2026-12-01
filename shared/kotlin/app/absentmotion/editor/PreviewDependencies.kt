package app.absentmotion.editor

import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.keyframes
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.effects
import app.absentmotion.model.isMask
import app.absentmotion.model.leansOnBelow

internal fun previewOrder(last: Int, playhead: Int, run: Int = 1, first: Int = 0): List<Int> {
    val end = last.coerceAtLeast(first)
    val at = playhead.coerceIn(first, end)
    val step = run.coerceAtLeast(1)
    return buildList {
        var ahead = at + 1
        var behind = at - 1
        while (ahead <= end || behind >= first) {
            repeat(2 * step) { if (ahead <= end) add(ahead++) }
            if (behind >= first) {
                val from = maxOf(first, behind - step + 1)
                for (frame in from..behind) add(frame)
                behind = from - 1
            }
        }
    }
}

internal fun previewWorkAreaOrder(area: IntRange, playhead: Int): Sequence<Int> {
    if (area.isEmpty()) return sequenceOf(playhead)
    val nearest = playhead.coerceIn(area.first, area.last)
    return sequenceOf(playhead, nearest).distinct() + previewOrder(area.last, nearest, first = area.first).asSequence()
}

private val workAreaAttrs = setOf("workAreaStart", "workAreaEnd", "workAreaStartMs", "workAreaEndMs")

internal fun Scene.samePreviewFrames(other: Scene): Boolean =
    node === other.node || node.name == other.node.name && node.text == other.node.text &&
        node.attrs - workAreaAttrs == other.node.attrs - workAreaAttrs && node.children == other.node.children

private fun XmlNode.visual(): XmlNode {
    val keys = setOf("label", "lock")
    return copy(attrs = attrs - if (name == "scene") keys + workAreaAttrs else keys, children = children.map { it.visual() })
}

private fun sameVisual(a: XmlNode?, b: XmlNode?): Boolean = a === b || a != null && b != null && a.visual() == b.visual()

private fun Scene.visualLayers(): List<Layer> = layers.filter { it.kind != "audio" }

private fun Scene.visualHeader(): XmlNode = node.copy(
    attrs = node.attrs - (setOf("title", "modifiedTime", "totalTime", "createdTime") + workAreaAttrs),
    children = node.children.filter { it.name !in Scene.LAYER_TAGS && it.name != "bookmark" },
)

private fun Layer.drivesEverything(): Boolean = kind == "camera" || kind == "light"

private fun XmlNode.references(): Set<String> = buildSet {
    fun walk(node: XmlNode) {
        for (key in listOf("parent", "pathLayer")) node[key]?.takeIf { it != "0" }?.let(::add)
        if (node.name == "valueLink") node["layer"]?.let(::add)
        node.children.forEach(::walk)
    }
    walk(this@references)
}

private fun XmlNode.innerIds(): List<String> = children.flatMap { c -> listOfNotNull(c["id"]?.takeIf { c.name in Scene.LAYER_TAGS }) + c.innerIds() }

private fun XmlNode.followsBeats(): Boolean = children.any { c ->
    c.name == "effect" && c["hidden"] != "true" && (c["id"] == "absent.particles" || c["id"]?.startsWith("absent.beat") == true) || c.followsBeats()
}

private val Layer.readsBelow: Boolean
    get() = leansOnBelow || effects.any { it["hidden"] != "true" && it["id"] == "absent.displacementmap" }

private fun Scene.addBelowUsers(users: HashMap<String, MutableSet<String>>) {
    val list = layers
    for ((i, layer) in list.withIndex()) {
        if (!layer.readsBelow) continue
        var j = i - 1
        while (j >= 0) {
            users.getOrPut(list[j].id.toString()) { mutableSetOf() } += layer.id.toString()
            if (list[j].kind != "audio" && !list.isMask(j)) break
            j--
        }
    }
}

internal fun previewDirtyRanges(before: Scene, after: Scene): List<IntRange> {
    val whole = listOf(0..maxOf(before.lastFrame, after.lastFrame))
    if (before.visualHeader() != after.visualHeader()) return whole
    if (before.bookmarks != after.bookmarks && (before.node.followsBeats() || after.node.followsBeats())) return whole
    val old = before.visualLayers()
    val next = after.visualLayers()
    if (old.size == next.size && old.indices.all { sameVisual(old[it].node, next[it].node) }) return emptyList()
    val oldIds = old.map { it.id }
    val newIds = next.map { it.id }
    if (oldIds.filter { it in newIds } != newIds.filter { it in oldIds }) return whole
    val previous = old.associateBy { it.id.toString() }
    val current = next.associateBy { it.id.toString() }
    val users = HashMap<String, MutableSet<String>>()
    for (layer in old + next) for (ref in layer.node.references()) users.getOrPut(ref) { mutableSetOf() } += layer.id.toString()
    before.addBelowUsers(users)
    after.addBelowUsers(users)
    val dirty = (previous.keys + current.keys).filter { !sameVisual(previous[it]?.node, current[it]?.node) }.toMutableSet()
    val queue = ArrayDeque(dirty.flatMap { id -> listOf(id) + listOfNotNull(previous[id], current[id]).flatMap { it.node.innerIds() } })
    while (queue.isNotEmpty()) users[queue.removeFirst()]?.forEach { if (dirty.add(it)) queue.addLast(it) }
    if (dirty.any { id -> listOfNotNull(previous[id], current[id]).any { it.drivesEverything() } }) return whole
    val last = maxOf(before.lastFrame, after.lastFrame)
    return dirty.flatMap { id ->
        listOfNotNull(previous[id]?.let { before to it }, current[id]?.let { after to it }).map { (scene, layer) ->
            (scene.frameAt(layer.startTime) - 1).coerceIn(0, last)..(scene.frameAt(layer.endTime) + 1).coerceIn(0, last)
        }
    }
}

internal fun previewFrameAfterEdit(before: Scene, after: Scene): (Int) -> Int? {
    val dirty = previewDirtyRanges(before, after)
    val last = after.lastFrame
    val edit = singlePreviewEdit(before, after)
    val unchanged = edit?.let { (a, b) -> unchangedTransformFrames(a, b, before.fps) }
    val move = edit?.let { (a, b) -> movedPreview(before, after, a, b) }
    return { frame ->
        val moved = move?.invoke(frame)
        when {
            moved != null -> moved
            frame > last -> null
            dirty.none { frame in it } -> frame
            unchanged != null && unchanged(before.frameStart(frame)) -> frame
            else -> null
        }
    }
}

private fun singlePreviewEdit(before: Scene, after: Scene): Pair<Layer, Layer>? {
    if (before.visualHeader() != after.visualHeader()) return null
    val old = before.visualLayers()
    val now = after.visualLayers()
    if (old.map { it.id } != now.map { it.id }) return null
    if (old.any { it.drivesEverything() || it.nested != null || it.motionBlurEnabled || it.readsBelow ||
            it.effects.any { effect -> effect["hidden"] != "true" } || it.node.references().isNotEmpty() }) return null
    val (a, b) = old.zip(now).singleOrNull { !sameVisual(it.first.node, it.second.node) } ?: return null
    if (a.kind !in setOf("shape", "text", "drawing") || a.kind != b.kind || a.uses3D != b.uses3D ||
        a.hidden || b.hidden || b.motionBlurEnabled || b.readsBelow || b.node.references().isNotEmpty() ||
        b.effects.any { it["hidden"] != "true" }) return null
    return a to b
}

private val transformDefaults = mapOf(
    "location" to "0,0,0", "scale" to "1,1", "rotation" to "0", "tilt" to "0,0",
    "pivot" to "0,0,0", "skew" to "0,0", "opacity" to "1",
)

private data class PreviewCurve(val value: String, val keys: List<Keyframe>) {
    fun at(t: Float): Any {
        if (keys.isEmpty()) return value
        if (t <= keys.first().t) return keys.first().v
        if (t >= keys.last().t) return keys.last().v
        val found = keys.binarySearchBy(t) { it.t }
        val next = if (found >= 0) found + 1 else -found - 1
        val a = keys[next - 1]
        val b = keys[next]
        if (a.v == b.v || (found >= 0 && (b.e == null || b.e == "linear"))) return a.v
        return a to b
    }
}

private fun previewCurve(node: XmlNode?, fallback: String): PreviewCurve? {
    if (node == null) return PreviewCurve(fallback, emptyList())
    if (node.attrs.keys.any { it != "value" } || node.children.any { it.name != "kf" || it.children.isNotEmpty() }) return null
    val keys = node.keyframes
    if (keys.size != node.children.size || keys.any { it.extra.isNotEmpty() } ||
        keys.zipWithNext().any { (a, b) -> a.t >= b.t }) return null
    return PreviewCurve(node["value"] ?: fallback, keys)
}

private fun unchangedTransformFrames(before: Layer, after: Layer, fps: Int): ((Int) -> Boolean)? {
    if (!sameVisual(before.node.withChild("transform", null), after.node.withChild("transform", null))) return null
    val old = before.node.child("transform")
    val now = after.node.child("transform")
    if (old?.attrs.orEmpty() != now?.attrs.orEmpty()) return null
    val names = (old?.children.orEmpty() + now?.children.orEmpty()).map { it.name }.toSet()
    val length = before.endTime - before.startTime
    if (length <= 0) return null
    val curves = names.mapNotNull { name ->
        val a = old?.child(name)
        val b = now?.child(name)
        if (a == b) return@mapNotNull null
        val fallback = transformDefaults[name] ?: return null
        val first = previewCurve(a, fallback) ?: return null
        val second = previewCurve(b, fallback) ?: return null
        if (name == "location" && listOf(first, second).any { curve ->
                curve.keys.size > 1 && curve.keys.first().t > 0f && curve.keys.first().t < 1000f / fps / length
            }) return null
        first to second
    }
    return { time ->
        !before.activeAt(time) || curves.all { (a, b) ->
            val t = ((time - before.startTime).toDouble() / length).toFloat()
            a.at(t) == b.at(t)
        }
    }
}

private fun movedPreview(before: Scene, after: Scene, a: Layer, b: Layer): ((Int) -> Int?)? {
    fun content(layer: Layer) = layer.node.with("startTime", null).with("endTime", null)
    if (!sameVisual(content(a), content(b))) return null
    val offset = after.frameAt(b.startTime) - before.frameAt(a.startTime)
    if (offset == 0) return null
    val others = before.visualLayers().filter { it.id != a.id && !it.hidden }
    val last = after.lastFrame
    fun XmlNode.keyed(): Boolean = children.any { it.name == "kf" || it.keyed() }
    val sameAtAnyTime = a.kind == "shape" && a.mediaFill?.video != true && !a.node.keyed()
    val sameDuration = a.endTime - a.startTime == b.endTime - b.startTime
    return { frame ->
        val newFrame = frame + offset
        val from = before.frameStart(frame)
        val to = after.frameStart(newFrame)
        newFrame.takeIf {
            it in 0..last && a.activeAt(from) && b.activeAt(to) &&
                (sameAtAnyTime || (sameDuration && from - a.startTime == to - b.startTime)) &&
                others.none { layer -> layer.activeAt(from) || layer.activeAt(to) }
        }
    }
}
