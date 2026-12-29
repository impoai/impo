@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package ai.impo.data

import ai.impo.R
import ai.impo.appString
import ai.impo.client.AttachmentVideo
import ai.impo.client.EncodedImage
import ai.impo.client.ImageUploadRules
import ai.impo.client.VideoSendRules
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.container.Mp4OrientationData
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File

internal data class VideoFacts(val durationMs: Long, val width: Int, val height: Int, val videoBitrate: Long?)

internal class PreparedVideo(val file: File, val video: AttachmentVideo, val poster: EncodedImage?)

internal open class VideoUnusable(message: String = appString(R.string.video_couldnt_use)) : IllegalArgumentException(message)

internal class VideoTooLarge(bytes: Long, expected: Boolean) : VideoUnusable(appString(if (expected) R.string.video_would_be_too_large else R.string.video_too_large,
    java.text.NumberFormat.getInstance().apply { maximumFractionDigits = 1 }.format(VideoSendRules.megabytes(bytes))))

internal object VideoPreparer {
    private const val FOLDER = "video-send"
    private const val STALE_MS = 24L * 60 * 60 * 1000

    fun isVideo(context: Context, uri: Uri): Boolean = context.contentResolver.getType(uri)?.let(VideoSendRules::isVideo) == true

    fun folder(context: Context): File = File(context.cacheDir, FOLDER)

    fun output(context: Context, id: String): File = File(folder(context), "$id.mp4")

    fun sweep(context: Context, keep: Set<File> = emptySet()) {
        val now = System.currentTimeMillis()
        folder(context).listFiles().orEmpty().filter { it !in keep && now - it.lastModified() > STALE_MS }.forEach { it.delete() }
    }

    fun describe(context: Context, uri: Uri): VideoFacts {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") throw VideoUnusable()
            val duration = retriever.number(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: throw VideoUnusable()
            val width = retriever.number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: throw VideoUnusable()
            val height = retriever.number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: throw VideoUnusable()
            val rotation = retriever.number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            val (shownWidth, shownHeight) = VideoSendRules.upright(width, height, rotation)
            val bitrate = trackBitrate(context, uri) ?: retriever.number(MediaMetadataRetriever.METADATA_KEY_BITRATE)
            return VideoFacts(duration, shownWidth, shownHeight, bitrate)
        } catch (unusable: VideoUnusable) { throw unusable }
        catch (_: Exception) { throw VideoUnusable() }
        finally { runCatching { retriever.release() } }
    }

    private fun trackBitrate(context: Context, uri: Uri): Long? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            (0 until extractor.trackCount).map(extractor::getTrackFormat)
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.takeIf { it.containsKey(MediaFormat.KEY_BIT_RATE) }?.getInteger(MediaFormat.KEY_BIT_RATE)?.toLong()
        } catch (_: Exception) { null }
        finally { extractor.release() }
    }

    private fun MediaMetadataRetriever.number(key: Int): Long? = extractMetadata(key)?.trim()?.toLongOrNull()?.takeIf { it > 0 }

    suspend fun prepare(context: Context, source: Uri, facts: VideoFacts, output: File, progress: (Float) -> Unit): PreparedVideo {
        withContext(Dispatchers.IO) { sweep(context, setOf(output)); output.parentFile?.mkdirs(); output.delete() }
        try {
            transcode(context.applicationContext, source, facts, output, progress)
            return withContext(Dispatchers.IO) { finished(output) }
        } catch (failure: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { output.delete() }
            throw failure
        }
    }

    private suspend fun transcode(context: Context, source: Uri, facts: VideoFacts, output: File, progress: (Float) -> Unit) = withContext(Dispatchers.Main) {
        val (width, height) = VideoSendRules.target(facts.width, facts.height)
        val done = CompletableDeferred<Unit>()
        val encoders = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(VideoSendRules.videoBitrate(facts.videoBitrate)).build())
            .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(VideoSendRules.AUDIO_BITRATE).build())
            .setEnableFallback(true).build()
        val muxer = InAppMp4Muxer.Factory(InAppMp4Muxer.MetadataProvider { entries -> entries.retainAll { it is Mp4OrientationData } })
            .setAttemptStreamableOutputEnabled(true)
            .setFreeSpaceAfterFileTypeBoxBytes(moovReserve(facts.durationMs))
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoders).setMuxerFactory(muxer)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { done.complete(Unit) }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    done.completeExceptionally(VideoUnusable())
                }
            }).build()
        val edited = EditedMediaItem.Builder(MediaItem.fromUri(source))
            .setEffects(Effects(audioProcessors(), listOf(
                Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT),
                FrameDropEffect.createDefaultFrameDropEffect(VideoSendRules.MAX_FRAME_RATE.toFloat()))))
            .build()
        val composition = Composition.Builder(EditedMediaItemSequence.Builder(edited).build())
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build()
        val holder = ProgressHolder()
        try {
            transformer.start(composition, output.absolutePath)
            progress(0f)
            while (withTimeoutOrNull(250) { done.await() } == null) {
                val share = if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) holder.progress.coerceIn(0, 100) / 100f else null
                share?.let(progress)
                val written = output.length()
                if (written > VideoSendRules.MAX_FILE_BYTES) throw VideoTooLarge(VideoSendRules.expectedBytes(written, share ?: 0f), expected = true)
            }
        } catch (failure: Throwable) {
            transformer.cancel()
            throw failure
        }
    }

    private fun moovReserve(durationMs: Long): Int = ((durationMs / 1000 + 1) * 2048).coerceIn(128L * 1024, 4096L * 1024).toInt()

    private fun audioProcessors(): List<AudioProcessor> {
        val mixer = ChannelMixingAudioProcessor()
        (1..8).forEach { channels -> runCatching { ChannelMixingMatrix.createForConstantGain(channels, VideoSendRules.AUDIO_CHANNELS) }.getOrNull()?.let(mixer::putChannelMixingMatrix) }
        val rate = SonicAudioProcessor().apply { setOutputSampleRateHz(VideoSendRules.AUDIO_SAMPLE_RATE) }
        return listOf(mixer, rate)
    }

    private fun finished(output: File): PreparedVideo {
        val size = output.length()
        if (size <= 0) throw VideoUnusable()
        if (size > VideoSendRules.MAX_FILE_BYTES) throw VideoTooLarge(size, expected = false)
        val facts = describeFile(output) ?: throw VideoUnusable()
        val video = AttachmentVideo.of(facts.durationMs, facts.width, facts.height) ?: throw VideoUnusable()
        return PreparedVideo(output, video, poster(output))
    }

    private fun describeFile(file: File): VideoFacts? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.number(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: return null
            val width = retriever.number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: return null
            val height = retriever.number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: return null
            val rotation = retriever.number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            val (shownWidth, shownHeight) = VideoSendRules.upright(width, height, rotation)
            VideoFacts(duration, shownWidth, shownHeight, null)
        } catch (_: Exception) { null }
        finally { runCatching { retriever.release() } }
    }

    fun description(file: File): AttachmentVideo? = describeFile(file)?.let { AttachmentVideo.of(it.durationMs, it.width, it.height) }

    fun poster(file: File): EncodedImage? = frame { it.setDataSource(file.absolutePath) }?.let(::posterImage)

    fun posterFrame(context: Context, uri: Uri): Bitmap? = frame { it.setDataSource(context, uri) }

    fun streamFrame(url: String): Bitmap? = frame { it.setDataSource(url, emptyMap<String, String>()) }

    private fun frame(open: (MediaMetadataRetriever) -> Unit): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            open(retriever)
            val side = ImageUploadRules.PREVIEW_PIXELS
            retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side)
                ?: retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) { null }
        finally { runCatching { retriever.release() } }
    }

    fun posterImage(frame: Bitmap, pixels: Int = ImageUploadRules.PREVIEW_PIXELS): EncodedImage? {
        val (width, height) = ImageUploadRules.fitted(frame.width, frame.height, pixels)
        val scaled = if (width == frame.width && height == frame.height) frame else Bitmap.createScaledBitmap(frame, width, height, true)
        try {
            val bytes = ImageUploadRules.firstFitting(ImageUploadRules.PREVIEW_QUALITIES, ImageUploadRules.PREVIEW_BYTES) { quality ->
                ByteArrayOutputStream().let { out -> if (scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null }
            } ?: return null
            return EncodedImage(bytes, scaled.width, scaled.height)
        } finally {
            if (scaled !== frame) scaled.recycle()
            frame.recycle()
        }
    }
}
