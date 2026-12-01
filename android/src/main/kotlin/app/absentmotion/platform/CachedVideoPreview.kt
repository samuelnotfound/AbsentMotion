package app.absentmotion.platform

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import app.absentmotion.editor.CachedPreviewSample
import app.absentmotion.media.configureFitting
import app.absentmotion.media.decoderNames
import java.io.Closeable
import java.io.File
import kotlin.math.abs

private val videoCacheSupport = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Boolean>()

internal fun previewVideoCacheAvailable(width: Int, height: Int): Boolean = videoCacheSupport.getOrPut(width to height) {
    if (Build.VERSION.SDK_INT < 29 || width < 2 || height < 2 || width % 2 != 0 || height % 2 != 0) return@getOrPut false
    val mime = MediaFormat.MIMETYPE_VIDEO_AVC
    val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
        !info.isAlias && info.isHardwareAccelerated && mime in info.supportedTypes &&
            runCatching { info.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(width, height) == true }.getOrDefault(false)
    }
    codecs.any { it.isEncoder } && codecs.any { !it.isEncoder }
}

internal fun previewVideoComplete(file: File, count: Int, fps: Int): Boolean {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(file.path)
        extractor.selectTrack(0)
        if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC == 0) return false
        val times = ArrayList<Long>(count)
        while (extractor.sampleTime >= 0 && times.size <= count) {
            times += extractor.sampleTime
            extractor.advance()
        }
        times.size == count && times.sorted().withIndex().all { (index, time) -> abs(time - index * 1_000_000L / fps) <= 1000L }
    } finally {
        extractor.release()
    }
}

@Composable
internal fun CachedVideoPreview(
    sample: CachedPreviewSample, modifier: Modifier,
    onShown: (CachedPreviewSample?) -> Unit, onFailed: (CachedPreviewSample) -> Unit,
) {
    val shown by rememberUpdatedState(onShown)
    val failed by rememberUpdatedState(onFailed)
    val player = remember { SegmentPlayer { failed(it) } }
    DisposableEffect(player) {
        onDispose {
            player.close()
            shown(null)
        }
    }
    AndroidView(modifier = modifier, factory = { context ->
        TextureView(context).apply {
            isOpaque = false
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                    player.attach(Surface(texture))
                }

                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}

                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    player.attach(null)
                    shown(null)
                    return true
                }

                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
                    player.lastFrame(texture.timestamp)?.let(shown)
                }
            }
        }
    }, update = { player.want(sample) })
}

private class SegmentPlayer(private val onFailed: (CachedPreviewSample) -> Unit) : Closeable {
    private data class Presented(val stamp: Long, val sample: CachedPreviewSample)

    private val thread = HandlerThread("am-preview-video").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var wanted: CachedPreviewSample? = null
    @Volatile private var target: Surface? = null
    @Volatile private var submitted: Presented? = null
    @Volatile private var acknowledged = Long.MIN_VALUE
    @Volatile private var closed = false
    private var reader: SegmentDecoder? = null
    private val render = Runnable { renderWanted() }

    fun attach(surface: Surface?) {
        if (closed) { surface?.release(); return }
        val before = target
        target = surface
        submitted = null
        handler.post {
            reader?.close()
            reader = null
            before?.release()
        }
        schedule()
    }

    fun want(sample: CachedPreviewSample) {
        if (wanted == sample || closed) return
        wanted = sample
        schedule()
    }

    private fun schedule() {
        handler.removeCallbacks(render)
        handler.post(render)
    }

    fun lastFrame(stamp: Long): CachedPreviewSample? =
        submitted?.takeIf { !closed && it.stamp == stamp }?.also { acknowledged = stamp }?.sample

    private fun renderWanted() {
        val sample = wanted ?: return
        val output = target ?: return
        fun current() = !closed && target === output && wanted == sample
        if (!current() || submitted?.sample == sample) return
        try {
            val decoder = reader?.takeIf { it.file == sample.file } ?: run {
                val previous = reader
                if (previous != null && previous.switchTo(sample.file)) previous
                else {
                    previous?.close()
                    reader = null
                    SegmentDecoder(sample.file, output).also { reader = it }
                }
            }
            val at = decoder.find(sample.timeUs, ::current)
            if (!current()) return
            check(at) { "Cached video frame is missing" }
            val stamp = System.nanoTime()
            submitted = Presented(stamp, sample)
            decoder.show(stamp)
            main.postDelayed({
                if (current() && submitted?.stamp == stamp && acknowledged != stamp) onFailed(sample)
            }, 500L)
            if (sample.index + 1 < sample.length && current()) {
                decoder.find((sample.index + 1) * 1_000_000L / sample.fps, ::current)
            }
        } catch (e: Exception) {
            reader?.close()
            reader = null
            if (current()) {
                Log.w("AMCache", "Cannot play a preview video segment", e)
                main.post { if (current()) onFailed(sample) }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        val surface = target
        target = null
        submitted = null
        handler.removeCallbacks(render)
        handler.post {
            reader?.close()
            reader = null
            surface?.release()
            thread.quitSafely()
        }
    }
}

private class SegmentDecoder(file: File, surface: Surface) : Closeable {
    private class Source(val file: File) : Closeable {
        val extractor = MediaExtractor()
        val format: MediaFormat

        init {
            try {
                extractor.setDataSource(file.path)
                extractor.selectTrack(0)
                format = extractor.getTrackFormat(0)
            } catch (e: Exception) {
                extractor.release()
                throw e
            }
        }

        override fun close() = extractor.release()
    }

    private var source = Source(file)
    val file: File get() = source.file
    private val extractor: MediaExtractor get() = source.extractor
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var held = -1
    private var heldPts = -1L
    private var decodedTo = -1L
    private var inputEnded = false
    private var outputEnded = false

    init {
        try {
            val format = source.format
            val names = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
                !it.isEncoder && it.hardware
            }.mapTo(HashSet()) { it.name }
            val name = decoderNames(format).firstOrNull { it in names } ?: error("No hardware preview decoder")
            codec = MediaCodec.createByCodecName(name)
            try {
                codec.configureFitting(format, surface)
                codec.start()
            } catch (e: Exception) {
                codec.release()
                throw e
            }
        } catch (e: Exception) {
            source.close()
            throw e
        }
    }

    fun switchTo(file: File): Boolean {
        val next = Source(file)
        var kept = false
        try {
            val before = source.format
            val after = next.format
            val sizeFields = listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT,
                MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_RANGE, MediaFormat.KEY_COLOR_TRANSFER)
            if (before.getString(MediaFormat.KEY_MIME) != after.getString(MediaFormat.KEY_MIME) ||
                sizeFields.any { before.intOr(it, 0) != after.intOr(it, 0) } ||
                listOf("csd-0", "csd-1").any { before.getByteBuffer(it) != after.getByteBuffer(it) }) return false
            codec.flush()
            source.close()
            source = next
            kept = true
            held = -1
            decodedTo = -1L
            inputEnded = false
            outputEnded = false
            return true
        } finally {
            if (!kept) next.close()
        }
    }

    fun find(wanted: Long, active: () -> Boolean): Boolean {
        if (held >= 0 && abs(heldPts - wanted) <= 1000L) return true
        if (held >= 0) {
            codec.releaseOutputBuffer(held, false)
            held = -1
        }
        if (wanted <= decodedTo || outputEnded) {
            codec.flush()
            extractor.seekTo(wanted, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            decodedTo = -1L
            inputEnded = false
            outputEnded = false
        }
        val deadline = System.nanoTime() + 1_000_000_000L
        while (active() && !outputEnded && System.nanoTime() < deadline) {
            val input = if (inputEnded) -1 else codec.dequeueInputBuffer(0)
            if (input >= 0) {
                val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(input)), 0)
                if (size < 0) {
                    codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputEnded = true
                } else {
                    codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
            val output = codec.dequeueOutputBuffer(info, 5_000)
            if (output < 0) continue
            outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size > 0) {
                decodedTo = info.presentationTimeUs
                if (abs(decodedTo - wanted) <= 1000L) {
                    held = output
                    heldPts = decodedTo
                    return true
                }
            }
            codec.releaseOutputBuffer(output, false)
            if (decodedTo > wanted) return false
        }
        return false
    }

    fun show(stamp: Long) {
        codec.releaseOutputBuffer(held, stamp)
        held = -1
    }

    override fun close() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        source.close()
    }
}
