package app.absentmotion.editor

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.absentmotion.platform.rawFrameImage
import app.absentmotion.platform.releaseFrameImage
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.R
import app.absentmotion.ai.FrameEncoder
import app.absentmotion.platform.previewVideoCacheAvailable
import app.absentmotion.platform.previewVideoComplete
import app.absentmotion.Tier
import app.absentmotion.engine.EngineThread
import app.absentmotion.engine.DisplayedPreviewFrame
import app.absentmotion.export.Smoothing
import app.absentmotion.model.Scene
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

private const val MIB = 1L shl 20
private const val MAX_BUDGET = 256 * MIB
private const val MAX_DISK_BUDGET = 1024 * MIB
private const val DISK_RESERVE = 1024 * MIB
private const val CACHE_PREFIX = "preview-cache-"
private const val MAX_SIDE = 1920
private const val ESTIMATE_PER_MILLE = 150L
private const val AHEAD = 2
private const val POOL = AHEAD + 3
private const val TAG = "AMCache"

fun previewCacheBudget(memoryClassMb: Int, lowRam: Boolean, compatible: Boolean): Long {
    val percent = when { lowRam -> 8; compatible -> 12; else -> 15 }
    return minOf(MAX_BUDGET, memoryClassMb.coerceAtLeast(16) * MIB * percent / 100)
}

fun storeBudget(budget: Long, width: Int, height: Int): Long = maxOf(budget / 4, budget - POOL * 4L * width * height)

fun cacheFrameSize(sceneWidth: Int, sceneHeight: Int, fit: Float, divisor: Int): Pair<Int, Int> {
    val longest = maxOf(sceneWidth, sceneHeight, 1)
    val cap = minOf(1f, MAX_SIDE.toFloat() / longest)
    val scale = if (fit > 0f) minOf(fit / divisor.coerceAtLeast(1), cap) else cap / divisor.coerceAtLeast(1)
    return maxOf(1, (sceneWidth * scale).roundToInt()) to maxOf(1, (sceneHeight * scale).roundToInt())
}

fun framesThatFit(budget: Long, width: Int, height: Int): Int =
    (budget / maxOf(1L, width.toLong() * height * ESTIMATE_PER_MILLE / 1000)).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

fun renderRange(lastFrame: Int, playhead: Int, maxFrames: Int): IntRange {
    val total = lastFrame.coerceAtLeast(0) + 1
    if (maxFrames >= total) return 0 until total
    val count = maxFrames.coerceAtLeast(1)
    val start = playhead.coerceIn(0, total - count)
    return start until start + count
}

fun previewRange(lastFrame: Int, playhead: Int, budget: Long, width: Int, height: Int): IntRange =
    renderRange(lastFrame, playhead, framesThatFit(budget, width, height))

fun flattenOnChecker(rgba: ByteArray, width: Int, height: Int, cell: Float): Boolean {
    val size = cell.coerceAtLeast(1f)
    var translucent = false
    var i = 3
    for (y in 0 until height) {
        val row = ((height - y - 0.5f) / size).toInt()
        for (x in 0 until width) {
            val a = rgba[i].toInt() and 0xff
            if (a != 0xff) {
                translucent = true
                val base = if ((((x + 0.5f) / size).toInt() + row) and 1 == 1) 0xcc else 0xe5
                for (c in 1..3) rgba[i - c] = (((rgba[i - c].toInt() and 0xff) * a + base * (255 - a) + 127) / 255).toByte()
                rgba[i] = -1
            }
            i += 4
        }
    }
    return translucent
}

internal data class CachedPreviewSample(val file: File, val index: Int, val fps: Int, val length: Int, val frame: Int) {
    val timeUs: Long get() = index * 1_000_000L / fps
}

class FrameStore(
    private val start: Int,
    val budget: Long,
    private val file: java.io.File? = null,
    val raw: Boolean = false,
    private val spill: java.io.File? = null,
    private val memoryBudget: Long = budget,
    private val stagingBudget: Long = 0L,
) : java.io.Closeable {
    internal data class FrameBytes(val bytes: ByteArray, val raw: Boolean)
    internal data class StagedFrame(val index: Int, val pixels: ByteArray)
    private data class Record(
        val data: ByteArray?, val offset: Long, val size: Int, val saved: java.io.File? = null, val staged: Boolean = false,
        val video: VideoSegment? = null,
    )
    private class VideoSegment(val file: File, val size: Long, val fps: Int, val length: Int) {
        var remaining = length
    }
    private val records = java.util.TreeMap<Int, Record>()
    private val staged = LinkedHashSet<Int>()
    private var stagedBytes = 0L
    private val disk = file?.let { java.io.RandomAccessFile(it, "rw").apply { setLength(0) } }
    private var end = 0L
    private var spillId = 0L
    private var memoryBytes = 0L
    private var diskBytes = 0L
    private var pendingDiskBytes = 0L
    private var closed = false
    @Volatile var bytes = 0L
        private set
    @Volatile var count = 0
        private set
    val first: Int get() = synchronized(this) { if (records.isEmpty()) start else records.firstKey() }
    val last: Int get() = synchronized(this) { records.lastKeyOrNull() ?: start - 1 }
    val onDisk: Boolean get() = disk != null
    val hasSpill: Boolean get() = spill != null

    @Synchronized fun add(frame: ByteArray): Boolean = put(last + 1, frame)

    @Synchronized fun countIn(range: IntRange): Int =
        if (range.isEmpty()) 0 else records.subMap(range.first, true, range.last, true).size

    @Synchronized internal fun stage(index: Int, pixels: ByteArray): Boolean {
        if (closed || index < 0 || index in records || stagedBytes + pixels.size > stagingBudget ||
            memoryBytes + pixels.size > memoryBudget || bytes + pixels.size > budget) return false
        records[index] = Record(pixels, 0L, pixels.size, staged = true)
        staged.add(index)
        stagedBytes += pixels.size
        memoryBytes += pixels.size
        bytes += pixels.size
        count = records.size
        return true
    }

    @Synchronized internal fun nextStagedFrame(): StagedFrame? =
        staged.firstOrNull()?.let { index -> records[index]?.data?.let { StagedFrame(index, it) } }

    internal fun archive(frame: StagedFrame, encoded: ByteArray): Boolean {
        val path = synchronized(this) {
            val current = records[frame.index] ?: return false
            if (!current.staged || current.data !== frame.pixels || !fits(current, encoded.size)) return false
            if (spill == null || fitsInMemory(current, encoded.size)) return put(frame.index, encoded)
            if (!fitsOnDisk(encoded.size)) return false
            pendingDiskBytes += encoded.size
            java.io.File(spill, (spillId++).toString() + ".frame")
        }
        var saved = false
        try {
            path.writeBytes(encoded)
            synchronized(this) {
                val current = records[frame.index]
                if (current == null || !current.staged || current.data !== frame.pixels || !fits(current, encoded.size)) return false
                diskBytes += encoded.size
                replace(frame.index, Record(null, 0L, encoded.size, path))
                saved = true
            }
            return true
        } catch (_: java.io.IOException) {
            return false
        } finally {
            val leftover = if (!saved && !path.delete()) path.length() else 0L
            synchronized(this) {
                diskBytes += leftover
                pendingDiskBytes -= encoded.size
                if (closed && pendingDiskBytes == 0L) spill?.delete()
            }
        }
    }

    private fun fits(previous: Record?, size: Int) =
        !closed && bytes - (previous?.size ?: 0) + size <= budget

    private fun fitsInMemory(previous: Record?, size: Int): Boolean {
        val previousStaged = previous?.takeIf { it.staged }?.size ?: 0
        val reserve = (stagingBudget - stagedBytes + previousStaged).coerceAtLeast(0L)
        return memoryBytes - (previous?.data?.size ?: 0) + size <= memoryBudget - reserve
    }

    private fun fitsOnDisk(size: Int) = diskBytes + pendingDiskBytes + size <= budget - memoryBudget

    private fun replace(index: Int, record: Record) {
        records.put(index, record)?.let(::release)
        staged.remove(index)
        if (record.data != null) memoryBytes += record.size
        bytes += record.size
        count = records.size
    }

    @Synchronized fun put(index: Int, frame: ByteArray): Boolean {
        val previous = records[index]
        if (index < 0 || !fits(previous, frame.size)) return false
        val target = disk
        val offset = end
        val keepInMemory = target == null && (spill == null || fitsInMemory(previous, frame.size))
        val saved = if (target == null && !keepInMemory) {
            if (!fitsOnDisk(frame.size)) return false
            val path = java.io.File(spill, "${spillId++}.frame")
            try { path.writeBytes(frame) } catch (_: java.io.IOException) {
                if (!path.delete()) diskBytes += path.length()
                return false
            }
            diskBytes += frame.size
            path
        } else null
        if (target != null) {
            try { target.seek(offset); target.write(frame) }
            catch (_: java.io.IOException) { return false }
            end += frame.size
        }
        replace(index, Record(frame.takeIf { keepInMemory }, offset, frame.size, saved))
        return true
    }

    @Synchronized internal fun newVideoFile(): File? =
        spill?.takeUnless { closed }?.let { File(it, (spillId++).toString() + ".mp4") }

    @Synchronized internal fun keepVideo(file: File, frames: IntRange, fps: Int): Boolean {
        val size = file.length()
        if (closed || size <= 0L || frames.isEmpty() || frames.first < 0 || fps <= 0 ||
            size > Int.MAX_VALUE || !fits(null, size.toInt()) || !fitsOnDisk(size.toInt()) ||
            frames.any { records[it]?.video != null }) return false
        val video = VideoSegment(file, size, fps, frames.last - frames.first + 1)
        for (frame in frames) replace(frame, Record(null, (frame - frames.first).toLong(), 0, video = video))
        diskBytes += size
        bytes += size
        count = records.size
        return true
    }

    @Synchronized internal fun video(frame: Int): CachedPreviewSample? {
        val record = records[frame] ?: return null
        val video = record.video ?: return null
        return CachedPreviewSample(video.file, record.offset.toInt(), video.fps, video.length, frame)
    }

    @Synchronized internal fun removeVideo(file: File) {
        val entries = records.values.iterator()
        while (entries.hasNext()) {
            val record = entries.next()
            if (record.video?.file == file) {
                release(record)
                entries.remove()
            }
        }
        count = records.size
    }

    private fun release(record: Record) {
        val video = record.video
        if (video != null && --video.remaining == 0) {
            bytes -= video.size
            if (video.file.delete() || !video.file.exists()) diskBytes -= video.size
        }
        bytes -= record.size
        if (record.data != null) memoryBytes -= record.size
        if (record.staged) stagedBytes -= record.size
        record.saved?.let { saved -> if (saved.delete() || !saved.exists()) diskBytes -= record.size }
    }

    @Synchronized fun remove(frame: Int): Boolean {
        val record = records.remove(frame) ?: return false
        staged.remove(frame)
        release(record)
        count = records.size
        return true
    }

    @Synchronized fun removeWhere(remove: (Int) -> Boolean) {
        val iterator = records.entries.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next()
            if (remove(record.key)) {
                staged.remove(record.key)
                release(record.value)
                iterator.remove()
            }
        }
        count = records.size
    }

    @Synchronized fun remap(destination: (Int) -> Int?) {
        val reused = java.util.TreeMap<Int, Record>()
        for ((frame, record) in records) {
            val index = destination(frame)
            if (index == null) release(record)
            else reused.put(index, record)?.let(::release)
        }
        records.clear()
        records.putAll(reused)
        staged.clear()
        for ((index, record) in records) if (record.staged) staged.add(index)
        count = records.size
    }

    @Synchronized fun evictFarther(at: Int, frame: Int): Boolean {
        if (records.isEmpty()) return false
        fun distance(f: Int) = if (f >= at) (f - at).toLong() else 2L * (at - f)
        val victim = if (distance(records.firstKey()) >= distance(records.lastKey())) records.firstKey() else records.lastKey()
        if (distance(victim) <= distance(frame)) return false
        return remove(victim)
    }

    @Synchronized fun runs(onDisk: Boolean? = null): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = -1
        var end = -2
        for ((k, record) in records) {
            if (onDisk != null && (record.data == null) != onDisk) continue
            if (k != end + 1) { if (start >= 0) out += start..end; start = k }
            end = k
        }
        if (start >= 0) out += start..end
        return out
    }

    @Synchronized operator fun contains(frame: Int): Boolean = !closed && records.containsKey(frame)

    @Synchronized fun inMemory(frame: Int): Boolean = records[frame]?.data != null

    operator fun get(frame: Int): ByteArray? = read(frame)?.bytes

    @Synchronized internal fun read(frame: Int): FrameBytes? {
        if (closed) return null
        val record = records[frame]?.takeIf { it.video == null } ?: return null
        val pixels = record.data ?: try {
            record.saved?.readBytes() ?: ByteArray(record.size).also { disk!!.seek(record.offset); disk.readFully(it) }
        } catch (_: java.io.IOException) { return null }
        return FrameBytes(pixels, raw || record.staged)
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        runCatching { disk?.close() }
        records.values.forEach(::release)
        records.clear()
        staged.clear()
        bytes = 0L
        count = 0
        file?.delete()
        spill?.delete()
    }

    private fun <K, V> java.util.TreeMap<K, V>.lastKeyOrNull(): K? = if (isEmpty()) null else lastKey()
}

fun diskBudget(free: Long): Long = minOf(MAX_DISK_BUDGET, (free - DISK_RESERVE) / 4).coerceAtLeast(0L)

data class CacheKey(val projectId: String, val scene: Scene, val divisor: Int, val androidEmoji: Boolean, val resources: Long = 0, val accurateBlur: Boolean = true, val group: List<Long> = emptyList(), val camera: Boolean = true)

internal fun CacheKey.matchesFrames(other: CacheKey): Boolean =
    copy(scene = other.scene) == other && scene.samePreviewFrames(other.scene)

internal fun cacheBarShows(cached: CacheKey, now: CacheKey, catchingUp: Boolean): Boolean =
    cached.projectId == now.projectId && cached.camera == now.camera && (cached.scene.samePreviewFrames(now.scene) || catchingUp && cached.copy(scene = now.scene) == now)

private fun IntRange.inside(area: IntRange): IntRange = maxOf(first, area.first)..minOf(last, area.last)
private val IntRange.frameCount: Int get() = if (isEmpty()) 0 else last - first + 1

class FramePlayer internal constructor(private val store: FrameStore, val width: Int, val height: Int, private val onLostFrame: () -> Unit) {
    class Shown(val frame: Int, val image: ImageBitmap, val at: Long)
    private class Decoded(val bitmap: Bitmap?, val image: ImageBitmap)

    var shown by mutableStateOf<Shown?>(null)
        private set
    @Volatile var shows = 0L
        private set
    private val thread = HandlerThread("am-cache-decode").apply { start() }
    private val handler = Handler(thread.looper)
    private val decoded = HashMap<Int, Decoded>()
    private val recent = ArrayDeque<Int>()
    @Volatile private var wanted = -1
    @Volatile private var ahead = 0
    @Volatile private var bothDirections = false
    @Volatile private var closed = false
    private val epoch = java.util.concurrent.atomic.AtomicLong()
    private val work = Runnable { decodeWanted() }

    fun want(frame: Int, direction: Int, around: Boolean) {
        val ready = synchronized(this) {
            if (closed) return
            val ready = decoded[frame]
            if (wanted == frame && ahead == direction && bothDirections == around && ready != null) return
            wanted = frame
            ahead = direction
            bothDirections = around
            ready?.also { show(frame, it.image, epoch.get()) }
        }
        if (ready == null || direction != 0) {
            handler.removeCallbacks(work)
            handler.post(work)
        }
    }

    internal fun retain(frame: Int, bitmap: Bitmap): Boolean = synchronized(this) {
        if (closed || frame in decoded) return false
        victim()
        if (decoded.size >= POOL) return false
        val image = bitmap.asImageBitmap()
        decoded[frame] = Decoded(bitmap, image)
        if (wanted == frame) show(frame, image, epoch.get())
        true
    }

    private fun show(frame: Int, image: ImageBitmap, version: Long) {
        synchronized(this) {
            if (closed || wanted != frame || epoch.get() != version) return
            val previous = shown
            if (previous?.frame == frame && previous.image === image) return
            if (recent.lastOrNull() != frame) { recent.addLast(frame); shows++ }
            while (recent.size > 2) recent.removeFirst()
            shown = Shown(frame, image, System.nanoTime())
        }
    }

    private fun decodeWanted() {
        val version = epoch.get()
        val target = wanted
        if (target < 0 || closed) return
        decode(target, version)?.let { if (wanted == target) show(target, it.image, version) }
        val direction = ahead
        if (direction == 0) return
        for (k in 1..AHEAD) {
            if (wanted != target || closed || epoch.get() != version) return
            val offset = if (bothDirections && k == 2) -direction else direction * k
            decode(target + offset, version)
        }
    }

    private fun decode(frame: Int, version: Long): Decoded? {
        synchronized(this) { decoded[frame] }?.let { return it }
        if (frame !in store) return null
        val entry = store.read(frame) ?: return if (store.video(frame) != null) null else lost(frame)
        val reuse = synchronized(this) { victim() }
        val made = if (entry.raw && !store.raw) {
            val bitmap = try {
                (reuse ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)).apply {
                    copyPixelsFromBuffer(ByteBuffer.wrap(entry.bytes))
                }
            } catch (_: OutOfMemoryError) { return null }
            Decoded(bitmap, bitmap.asImageBitmap())
        } else if (entry.raw) {
            Decoded(null, (try { rawFrameImage(entry.bytes, width, height) } catch (_: OutOfMemoryError) { null }) ?: return lost(frame))
        } else {
            val bitmap = decodeEncoded(entry.bytes, reuse) ?: return lost(frame)
            Decoded(bitmap, bitmap.asImageBitmap())
        }
        synchronized(this) {
            if (closed || version != epoch.get()) return null
            decoded[frame] = made
        }
        return made
    }

    private fun lost(frame: Int): Decoded? {
        if (store.remove(frame)) onLostFrame()
        return null
    }

    private fun decodeEncoded(bytes: ByteArray, reuse: Bitmap?): Bitmap? {
        val options = BitmapFactory.Options().apply { inMutable = true; inBitmap = reuse }
        val bitmap = try {
            try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
            catch (_: IllegalArgumentException) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inMutable = true })
            }
        } catch (_: OutOfMemoryError) { null }
        return bitmap
    }

    private fun victim(): Bitmap? {
        if (decoded.size < POOL) return null
        val target = wanted
        val end = target + ahead * AHEAD
        fun upcoming(frame: Int): Boolean =
            if (bothDirections) frame == target || frame == target - ahead || frame == target + ahead
            else frame in minOf(target, end)..maxOf(target, end)
        val frame = decoded.keys.filter { it !in recent && !upcoming(it) }.maxByOrNull { abs(it - target) } ?: return null
        val removed = decoded.remove(frame) ?: return null
        if (removed.bitmap == null) releaseFrameImage(removed.image)
        return removed.bitmap
    }

    internal fun drop() {
        synchronized(this) {
            epoch.incrementAndGet()
            decoded.clear()
            recent.clear()
            shown = null
        }
    }

    internal fun close() {
        closed = true
        handler.removeCallbacks(work)
        thread.quitSafely()
        drop()
    }
}

object PreviewCache {
    enum class Phase { Empty, Rendering, Ready }
    enum class PreRender { None, Rendering, Ready, Outdated }
    private enum class Outcome { Done, Full, Stopped, Failed, NoMemory }

    var phase by mutableStateOf(Phase.Empty)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var key by mutableStateOf<CacheKey?>(null)
        private set
    var player by mutableStateOf<FramePlayer?>(null)
        private set
    private var rendered by mutableStateOf<CacheKey?>(null)
    var paused by mutableStateOf(false)
        private set
    private var storeSize = 0 to 0
    @Volatile private var store: FrameStore? = null
    @Volatile private var stopRequested = false
    @Volatile private var memoryStopped = false
    @Volatile private var building: FrameStore? = null
    private var job: Job? = null
    private var generation = 0
    var revision by mutableLongStateOf(0L)
        private set
    private var revisedNs = 0L
    private var revisionPending = false
    private val publishRevision = Runnable {
        revisionPending = false
        revisedNs = System.nanoTime()
        revision++
    }

    private fun revise(force: Boolean = false) {
        val remaining = 50_000_000L - (System.nanoTime() - revisedNs)
        if (force || remaining <= 0) {
            if (revisionPending) main.removeCallbacks(publishRevision)
            publishRevision.run()
        } else if (!revisionPending) {
            revisionPending = true
            main.postDelayed(publishRevision, (remaining + 999_999L) / 1_000_000L)
        }
    }
    fun runsFor(state: EditorState, onDisk: Boolean): List<IntRange> =
        if (!paused && phase == Phase.Ready && key?.matchesFrames(keyOf(state)) == true) {
            val area = state.scene.workArea
            store?.runs(onDisk).orEmpty().map { it.inside(area) }.filterNot { it.isEmpty() }
        } else emptyList()
    var checkerCell by mutableFloatStateOf(25f)
    private var preparedCell = 0f
    private var cleanedCache = false
    private val cleanup = CoroutineScope(Dispatchers.IO)
    private val archiveScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var archiveJob: Job? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }

    val first: Int get() = store?.first ?: 0
    val last: Int get() = store?.last ?: -1

    fun covers(frame: Int): Boolean {
        revision
        return store?.contains(frame) == true
    }

    internal fun video(frame: Int): CachedPreviewSample? {
        revision
        return store?.video(frame)
    }

    internal fun discardVideo(sample: CachedPreviewSample) {
        val target = store ?: return
        if (target.video(sample.frame) != sample) return
        target.removeVideo(sample.file)
        revise(force = true)
    }

    private fun createPlayer(built: FrameStore, width: Int, height: Int): FramePlayer =
        FramePlayer(built, width, height) {
            main.post {
                if (store === built) {
                    revise(force = true)
                }
            }
        }

    fun preRender(state: EditorState, resources: Long = state.engine.mediaRevision.value): PreRender {
        revision
        if (phase == Phase.Rendering) return PreRender.Rendering
        if (paused) return PreRender.None
        if (phase == Phase.Ready && key?.matchesFrames(keyOf(state, resources)) == true) {
            val area = state.scene.workArea
            val built = store ?: return PreRender.None
            val canUpgrade = rendered?.matchesFrames(keyOf(state, resources)) != true &&
                built.hasSpill && area.frameCount > 1 && previewVideoCacheAvailable(storeSize.first, storeSize.second)
            return if (built.countIn(area) == area.frameCount && !canUpgrade) PreRender.Ready else PreRender.None
        }
        return if (rendered?.projectId == state.projectId) PreRender.Outdated else PreRender.None
    }

    fun keyOf(state: EditorState, resources: Long = state.engine.mediaRevision.value) =
        CacheKey(state.projectId, state.scene, state.previewDivisor(), state.settings.androidEmoji,
            resources, state.settings.fullMotionBlur, state.groupPath, state.cameraMode)

    private fun openStore(context: Context, first: Int, width: Int, height: Int): FrameStore {
        val app = context.applicationContext
        val manager = app.getSystemService(ActivityManager::class.java)
        val memory = storeBudget(previewCacheBudget(manager?.memoryClass ?: 128, manager?.isLowRamDevice == true, Tier.compatible), width, height)
        val folder = app.cacheDir
        if (!cleanedCache) {
            cleanedCache = true
            val previous = folder.listFiles { entry -> entry.name.startsWith(CACHE_PREFIX) }
            cleanup.launch { previous?.forEach { it.deleteRecursively() } }
        }
        val disk = diskBudget(folder.usableSpace)
        val spill = if (disk > 0L) java.io.File(folder, CACHE_PREFIX + System.nanoTime()).takeIf { it.mkdir() } else null
        val frameBytes = width.toLong() * height * 4L
        val staging = minOf(memory, maxOf(frameBytes, memory * 3 / 4), 24 * MIB, frameBytes * 6)
        return FrameStore(first, memory + (if (spill != null) disk else 0L), spill = spill, memoryBudget = memory, stagingBudget = staging)
    }

    private suspend fun ensureStore(
        context: Context, next: CacheKey, at: Int, cell: Float, width: Int, height: Int, wanted: () -> Boolean,
    ): FrameStore? {
        val size = width to height
        val before = key
        if (before != null && before.copy(scene = next.scene) == next && storeSize == size && preparedCell == cell) {
            if (!before.matchesFrames(next)) {
                val reuse = withContext(Dispatchers.Default) { previewFrameAfterEdit(before.scene, next.scene) }
                if (!wanted() || key !== before) return null
                store?.remap(reuse)
                player?.drop()
                revise(force = true)
            }
        } else {
            clear()
            val mine = generation
            val built = openStore(context, at, width, height)
            if (!wanted() || mine != generation) {
                built.close()
                return null
            }
            store = built
            storeSize = size
            preparedCell = cell
            player = createPlayer(built, width, height)
        }
        key = next
        phase = Phase.Ready
        return store
    }

    private fun canCacheDisplay(state: EditorState) =
        state.settings.backgroundPreview && !state.exportOpen && !paused && phase != Phase.Rendering &&
            state.previewChange == null && state.editorCamera == null && state.drawing == null &&
            state.soloMode == 0 && !state.pixelMode && state.scene.layers.isNotEmpty()

    internal fun shouldCacheDisplay(state: EditorState): Boolean =
        canCacheDisplay(state) && (state.cameraMode || state.scene.layers.none { it.kind == "camera" })

    internal fun containsDisplayedFrame(state: EditorState, frame: Int): Boolean =
        key?.matchesFrames(keyOf(state)) == true && covers(frame)

    internal fun wantsDisplayedFrame(state: EditorState, frame: Int): Boolean {
        if (!shouldCacheDisplay(state)) return false
        val next = keyOf(state)
        val width = (next.scene.width / next.divisor).coerceAtLeast(1)
        val height = (next.scene.height / next.divisor).coerceAtLeast(1)
        return !(key?.matchesFrames(next) == true && covers(frame)) && heapRoom(width.toLong() * height * 12)
    }

    internal suspend fun rememberDisplayedFrame(state: EditorState, context: Context, captured: DisplayedPreviewFrame) {
        val next = keyOf(state)
        val rendered = next.copy(scene = captured.scene, resources = captured.resources, divisor = captured.view.divisor,
            accurateBlur = captured.view.accurateBlur, camera = captured.view.camera)
        val frame = next.scene.frameAt(captured.view.timeMs)
        val cell = checkerCell
        fun wanted() = canCacheDisplay(state) && next.matchesFrames(rendered) &&
            next.matchesFrames(keyOf(state)) && checkerCell == cell && frame in 0..next.scene.lastFrame
        if (!wanted()) return
        val width = (next.scene.width / next.divisor).coerceAtLeast(1)
        val height = (next.scene.height / next.divisor).coerceAtLeast(1)
        val frameBytes = width.toLong() * height * 4
        val pixels = captured.pixels
        if (pixels.size.toLong() != frameBytes || !heapRoom(frameBytes * 3)) return
        val target = ensureStore(context, next, frame, cell, width, height, ::wanted) ?: return
        if (frame in target) return
        withContext(Dispatchers.Default) { flattenOnChecker(pixels, width, height, cell) }
        if (target !== store || !wanted()) return
        if (target.stage(frame, pixels)) {
            revise()
            archiveDisplayedFrames(target, width, height)
            return
        }
        val encoder = try { Encoder(width, height) } catch (_: OutOfMemoryError) { return }
        var held = false
        try {
            val bytes = withContext(Dispatchers.Default) { encoder.encodeOpaque(pixels) } ?: return
            if (target !== store || !wanted()) return
            val at = state.frame
            val stored = withContext(Dispatchers.IO) {
                synchronized(target) {
                    if (target !== store || !wanted()) return@synchronized false
                    while (!target.put(frame, bytes)) {
                        if (!target.evictFarther(at, frame)) return@synchronized false
                    }
                    true
                }
            }
            if (stored && target === store && wanted()) {
                held = player?.retain(frame, encoder.bitmap) == true
                revise()
            }
        } catch (_: OutOfMemoryError) {
            Log.w(TAG, "Not enough memory to retain a preview frame")
        } finally {
            if (!held) encoder.bitmap.recycle()
        }
    }

    internal suspend fun capturePlaybackFrame(state: EditorState, context: Context) {
        val frame = state.frame
        val next = keyOf(state)
        val view = state.previewView?.takeIf { it.timeMs == state.timeMs } ?: return
        val width = (next.scene.width / next.divisor).coerceAtLeast(1)
        val height = (next.scene.height / next.divisor).coerceAtLeast(1)
        if (!heapRoom(width.toLong() * height * 12)) return

        fun accept() = state.playing && state.frameAccuratePlayback && state.frame == frame &&
            shouldCacheDisplay(state) && next.matchesFrames(keyOf(state))

        try {
            val pixels = state.engine.capturePreviewFrame(next.scene, view.timeMs, width, height, next.accurateBlur, next.camera,
                allowPlaying = true, decodeVideo = true, accept = ::accept) ?: return
            if (accept()) rememberDisplayedFrame(state, context, DisplayedPreviewFrame(next.scene, view, next.resources, pixels, null))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Cannot copy preview frame " + frame, e)
        } catch (_: OutOfMemoryError) {
            Log.w(TAG, "Not enough memory to copy a preview frame")
        }
    }

    private fun archiveDisplayedFrames(target: FrameStore, width: Int, height: Int) {
        if (archiveJob?.isActive == true || target.nextStagedFrame() == null) return
        archiveJob = archiveScope.launch {
            val encoder = try { withContext(Dispatchers.Default) { Encoder(width, height) } }
            catch (_: OutOfMemoryError) { return@launch }
            try {
                while (target === store && phase == Phase.Ready && !paused) {
                    val frame = target.nextStagedFrame() ?: break
                    val encoded = withContext(Dispatchers.Default) { encoder.encodeOpaque(frame.pixels) } ?: break
                    if (target !== store || phase != Phase.Ready || paused) break
                    val stored = withContext(Dispatchers.IO) { target.archive(frame, encoded) }
                    if (stored && target === store) revise()
                    else {
                        val pending = target.nextStagedFrame()
                        if (pending != null && pending.index == frame.index && pending.pixels === frame.pixels) break
                    }
                }
            } catch (_: OutOfMemoryError) {
                Log.w(TAG, "Not enough memory to compress a preview frame")
            } finally {
                encoder.bitmap.recycle()
            }
        }
    }

    suspend fun prepareAround(state: EditorState, context: Context, next: CacheKey, at: Int, cell: Float) {
        fun wanted() = state.settings.backgroundPreview && !state.playing && !state.timelineScrubbing && !state.exportOpen &&
            !paused && phase != Phase.Rendering && state.previewChange == null && state.editorCamera == null &&
            state.frame == at && next.matchesFrames(keyOf(state)) && next.scene.workArea == state.scene.workArea &&
            checkerCell == cell
        if (!wanted() || !next.camera && next.scene.layers.any { it.kind == "camera" } || at !in 0..next.scene.lastFrame) return
        val width = (next.scene.width / next.divisor).coerceAtLeast(1)
        val height = (next.scene.height / next.divisor).coerceAtLeast(1)
        val needed = width.toLong() * height * 12
        if (width <= 0 || height <= 0 || !heapRoom(needed)) return
        val target = ensureStore(context, next, at, cell, width, height, ::wanted) ?: return
        fun accept() = target === store && wanted()
        val order = previewWorkAreaOrder(next.scene.workArea, at)
        val encoder = try { Encoder(width, height) } catch (_: OutOfMemoryError) { return }
        try {
            for (frame in order) {
                if (!accept() || !heapRoom(needed)) break
                if (frame in target) continue
                val ms = next.scene.frameStart(frame)
                val pixels = try {
                    state.engine.capturePreviewFrame(next.scene, ms, width, height, next.accurateBlur, next.camera,
                        decodeVideo = true, accept = ::accept)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot prepare frame $frame", e)
                    null
                }
                if (pixels != null && accept()) {
                    val encoded = withContext(Dispatchers.Default) { encoder.encode(pixels, cell) }
                    if (encoded == null || !accept()) break
                    withContext(Dispatchers.IO) {
                        while (!target.put(frame, encoded)) {
                            if (!target.evictFarther(at, frame)) return@withContext false
                        }
                        true
                    }.let { if (!it) return }
                    revise()
                }
                delay(24)
            }
        } catch (_: OutOfMemoryError) {
            Log.w(TAG, "Not enough memory to prepare nearby frames")
        } finally {
            encoder.bitmap.recycle()
            if (target === store) revise(force = true)
        }
    }

    fun render(state: EditorState, context: Context, scope: CoroutineScope) {
        if (phase == Phase.Rendering || state.editorCamera != null) return
        val app = context.applicationContext
        val next = keyOf(state)
        val scene = next.scene
        val width = (scene.width / next.divisor).coerceAtLeast(1)
        val height = (scene.height / next.divisor).coerceAtLeast(1)
        val range = scene.workArea
        val cell = checkerCell
        val before = key
        val kept = store?.takeIf {
            phase == Phase.Ready && before?.copy(scene = next.scene) == next &&
                storeSize == (width to height) && preparedCell == cell
        }
        val covered = if (before?.matchesFrames(next) == true) kept?.countIn(range) ?: 0 else 0
        val video = range.frameCount > 1 && previewVideoCacheAvailable(width, height)
        val upgrade = video && kept?.hasSpill == true && rendered?.matchesFrames(next) != true
        if (kept != null && covered == range.frameCount && !upgrade) {
            paused = false
            key = next
            rendered = next
            revise(force = true)
            toast(app, app.getString(R.string.preview_cache_ready_range, timecode(range.first, scene.fps), timecode(range.last + 1, scene.fps)))
            return
        }
        if (kept == null) clear() else {
            paused = false
            stopRequested = false
            memoryStopped = false
            player?.close()
            player = null
            progress = (covered.toFloat() / range.frameCount).coerceAtMost(0.99f)
        }
        preparedCell = cell
        state.playing = false
        val mine = generation
        phase = Phase.Rendering
        job = scope.launch {
            var made: FrameStore? = null
            try {
                val started = System.nanoTime()
                val built = kept ?: openStore(app, range.first, width, height)
                made = built
                building = built
                var resources = next.resources
                val outcome = try {
                    withContext(Dispatchers.Default) {
                        if (kept != null && before != null && !before.matchesFrames(next)) {
                            built.remap(previewFrameAfterEdit(before.scene, scene))
                        }
                        val valid = built.countIn(range)
                        progress = (valid.toFloat() / range.frameCount).coerceAtMost(0.99f)
                        if (valid == range.frameCount && !upgrade) Outcome.Done
                        else renderFrames(app, state.engine, scene, range, next.resources, width, height, cell,
                            next.accurateBlur, next.camera, built, video) { resources = it }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    Outcome.NoMemory
                } catch (e: Exception) {
                    Log.w(TAG, "preview render failed", e)
                    Outcome.Failed
                }
                if (mine != generation) return@launch
                val ms = (System.nanoTime() - started) / 1e6
                val per = built.count.coerceAtLeast(1)
                Log.i(TAG, "render %s frames=%d of %d size=%dx%d bytes=%d avg=%d budget=%d ms=%.0f perFrame=%.1f still=%.1f encode=%.1f".format(
                    outcome, built.countIn(range), range.frameCount, width, height, built.bytes, built.bytes / per, built.budget, ms, ms / per, stillNs / 1e6 / per, encodeNs / 1e6 / per))
                finish(app, next.copy(resources = resources), built, width, height, outcome, range, scene.fps, state.scene.workArea != range)
            } finally {
                if (building === made) building = null
                made?.let { if (store !== it) it.close() }
                if (mine == generation && phase == Phase.Rendering) phase = Phase.Empty
            }
        }
    }

    private class Encoder(private val width: Int, private val height: Int) {
        val bitmap: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        private val out = ByteArrayOutputStream(width * height / 4)

        fun encode(pixels: ByteArray, cell: Float): ByteArray? {
            flattenOnChecker(pixels, width, height, cell)
            return encodeOpaque(pixels)
        }

        fun encodeOpaque(pixels: ByteArray): ByteArray? {
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
            out.reset()
            return if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else null
        }
    }

    @Volatile private var stillNs = 0L
    @Volatile private var encodeNs = 0L

    private suspend fun renderFrames(context: Context, engine: EngineThread, scene: Scene, range: IntRange, previousResources: Long, width: Int, height: Int, cell: Float, accurateBlur: Boolean, camera: Boolean, built: FrameStore, video: Boolean,
                                     ready: (Long) -> Unit): Outcome =
        engine.exportSession(scene.toXml(), Smoothing(), scene.fps) {
            val resources = engine.mediaRevision.value
            if (resources != previousResources) built.removeWhere { true }
            ready(resources)
            stillNs = 0L
            encodeNs = 0L
            if (built.hasSpill && video) {
                renderVideoSegments(context, scene, range, width, height, cell, built) { frame ->
                    previewStill(scene.frameStart(frame), width, height, accurateBlur, camera)
                }
                if (stopRequested) return@exportSession Outcome.Stopped
                if (built.countIn(range) == range.frameCount) return@exportSession Outcome.Done
            }
            val encoders = arrayOf(Encoder(width, height), Encoder(width, height))
            try {
                coroutineScope {
                    var pending: Pair<Int, Deferred<ByteArray?>>? = null
                    var filled = built.countIn(range)
                    progress = (filled.toFloat() / range.frameCount).coerceAtMost(0.99f)
                    var missing = false
                    suspend fun keep(): Outcome? {
                        val (frame, previous) = pending ?: return null
                        pending = null
                        val bytes = previous.await()
                        if (bytes == null) {
                            missing = true
                            return null
                        }
                        if (!built.put(frame, bytes)) {
                            built.removeWhere { it !in range }
                            if (!built.put(frame, bytes)) return Outcome.Full
                        }
                        filled++
                        progress = (filled.toFloat() / range.frameCount).coerceAtMost(0.99f)
                        return null
                    }
                    suspend fun read(frame: Int): ByteArray? = try {
                        previewStill(scene.frameStart(frame), width, height, accurateBlur, camera)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Cannot render work-area frame " + frame, e)
                        null
                    }

                    var index = 0
                    for (frame in range) {
                        if (stopRequested) return@coroutineScope keep() ?: Outcome.Stopped
                        if (frame in built) continue
                        if (!heapRoom(width.toLong() * height * 12)) return@coroutineScope keep() ?: Outcome.Full
                        val started = System.nanoTime()
                        val pixels = read(frame) ?: if (stopRequested) null else read(frame)
                        stillNs += System.nanoTime() - started
                        keep()?.let { return@coroutineScope it }
                        if (pixels == null) {
                            missing = true
                            continue
                        }
                        val encoder = encoders[index++ and 1]
                        pending = frame to async(Dispatchers.Default) {
                            val began = System.nanoTime()
                            encoder.encode(pixels, cell).also { encodeNs += System.nanoTime() - began }
                        }
                    }
                    keep() ?: if (missing) Outcome.Failed else Outcome.Done
                }
            } finally {
                encoders.forEach { it.bitmap.recycle() }
            }
        }

    private suspend fun renderVideoSegments(
        context: Context, scene: Scene, range: IntRange, width: Int, height: Int, cell: Float,
        built: FrameStore, render: suspend (Int) -> ByteArray?,
    ) {
        val argb = IntArray(width * height)
        var start = range.first
        while (start <= range.last && !stopRequested) {
            if (built.video(start) != null) {
                start++
                continue
            }
            var end = start
            val limit = minOf(start + scene.fps - 1, range.last)
            while (end < limit && built.video(end + 1) == null) end++
            if (end == start) {
                start++
                continue
            }
            val file = built.newVideoFile() ?: return
            var kept = false
            try {
                FrameEncoder.open(context, file, width, height, scene.fps.toFloat(), 0, null,
                    listOf(android.media.MediaFormat.MIMETYPE_VIDEO_AVC)).use { encoder ->
                    for (frame in start..end) {
                        coroutineContext.ensureActive()
                        if (stopRequested || !heapRoom(width.toLong() * height * 12)) return
                        val started = System.nanoTime()
                        val saved = built.read(frame)
                        val bitmap = saved?.takeUnless { it.raw }?.let { BitmapFactory.decodeByteArray(it.bytes, 0, it.bytes.size) }
                        if (bitmap != null) {
                            try {
                                if (bitmap.width != width || bitmap.height != height) return
                                bitmap.getPixels(argb, 0, width, 0, 0, width, height)
                            } finally {
                                bitmap.recycle()
                            }
                        } else {
                            val raw = saved?.takeIf { it.raw }?.bytes
                            val rgba = raw ?: (render(frame) ?: return).also { flattenOnChecker(it, width, height, cell) }
                            for (i in argb.indices) {
                                val at = 4 * i
                                argb[i] = (0xff shl 24) or ((rgba[at].toInt() and 255) shl 16) or
                                    ((rgba[at + 1].toInt() and 255) shl 8) or (rgba[at + 2].toInt() and 255)
                            }
                        }
                        stillNs += System.nanoTime() - started
                        val writing = System.nanoTime()
                        encoder.write((frame - start) * 1_000_000L / scene.fps, argb)
                        encodeNs += System.nanoTime() - writing
                    }
                    encoder.finish((end - start + 1) * 1_000_000L / scene.fps)
                }
                kept = previewVideoComplete(file, end - start + 1, scene.fps) &&
                    built.keepVideo(file, start..end, scene.fps)
                if (!kept) return
                progress = (built.countIn(range).toFloat() / range.frameCount).coerceAtMost(0.99f)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot store a preview video segment", e)
                return
            } finally {
                if (!kept) file.delete()
            }
            start = end + 1
        }
    }

    private fun heapRoom(needed: Long): Boolean {
        val runtime = Runtime.getRuntime()
        return runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory()) > needed + 24 * MIB
    }

    private fun finish(
        context: Context, next: CacheKey, built: FrameStore, width: Int, height: Int,
        outcome: Outcome, area: IntRange, fps: Int, areaChanged: Boolean,
    ) {
        if (outcome == Outcome.NoMemory && built.count == 0) {
            clear()
            toast(context, context.getString(R.string.preview_cache_no_memory))
            return
        }
        if (built.count == 0) {
            phase = Phase.Empty
            if (outcome == Outcome.Failed) toast(context, context.getString(R.string.preview_cache_failed))
            else if (outcome == Outcome.Full) toast(context, context.getString(R.string.preview_cache_no_memory))
            return
        }
        store = built
        key = next
        paused = outcome == Outcome.Stopped && !memoryStopped && !areaChanged
        rendered = if (paused) null else next
        storeSize = width to height
        player = createPlayer(built, width, height)
        phase = Phase.Ready
        progress = 1f
        if (!paused) archiveDisplayedFrames(built, width, height)
        if (outcome == Outcome.Failed) {
            toast(context, context.getString(R.string.preview_cache_failed))
        } else if ((outcome != Outcome.Stopped || memoryStopped) && built.countIn(area) < area.frameCount) {
            val covered = built.runs().map { it.inside(area) }.filterNot { it.isEmpty() }.maxByOrNull { it.frameCount }
            if (covered == null) toast(context, context.getString(R.string.preview_cache_no_memory))
            else toast(context, context.getString(R.string.preview_cache_partial, timecode(covered.first, fps), timecode(covered.last + 1, fps)))
        }
    }

    private fun timecode(frame: Int, fps: Int): String = app.absentmotion.ui.editor.TimelineMath.timecode(frame, fps)

    fun cancel() {
        if (phase == Phase.Rendering) stopRequested = true
    }

    fun pause() {
        if (phase != Phase.Ready) return
        paused = true
        rendered = null
        revise(force = true)
    }

    fun remove() {
        clear()
        rendered = null
    }

    fun clear() {
        generation++
        stopRequested = false
        memoryStopped = false
        job?.cancel()
        job = null
        archiveJob?.cancel()
        archiveJob = null
        val previousStore = store
        store = null
        if (previousStore?.hasSpill == true) cleanup.launch { previousStore.close() } else previousStore?.close()
        key = null
        paused = false
        player?.close()
        player = null
        phase = Phase.Empty
        progress = 0f
        revise(force = true)
    }

    fun trim(level: Int) {
        if (level == RUNNING_LOW || level == RUNNING_CRITICAL) {
            if (phase == Phase.Rendering && building?.hasSpill != true) {
                memoryStopped = true
                cancel()
                Log.i(TAG, "rendering stopped early at trim level $level")
            }
            return
        }
        if (level < BACKGROUND) {
            if (level >= UI_HIDDEN) player?.drop()
            return
        }
        if (phase == Phase.Empty) return
        remove()
        Log.i(TAG, "cache freed at trim level $level")
    }

    private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    private const val RUNNING_LOW = 10
    private const val RUNNING_CRITICAL = 15
    private const val UI_HIDDEN = 20
    private const val BACKGROUND = 40
}
