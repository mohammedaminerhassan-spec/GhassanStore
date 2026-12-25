package com.ghassanstore.app.data.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.media3.common.Effects
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import androidx.core.graphics.scale

object ReelVideoTranscoder {
    private const val TAG = "ReelVideoTranscoder"
    private const val MAX_INPUT_BYTES = 256L * 1024L * 1024L
    private const val REEL_MAX_PIXELS = 3840L * 2160L
    const val REEL_UPLOAD_MAX_BYTES = 64L * 1024L * 1024L

    data class ReelPrepareResult(
        val outputUri: Uri,
        val wasReencoded: Boolean,
        val originalWidth: Int,
        val originalHeight: Int,
        val originalFps: Double?,
        val targetFps: Int,
        val durationMs: Long,
        val sizeBefore: Long,
        val sizeAfter: Long
    ) {
        val compressionRatio: Float
            get() = if (sizeBefore > 0) (1f - sizeAfter.toFloat() / sizeBefore.toFloat()) * 100f else 0f
    }

    data class VideoProbe(
        val width: Int,
        val height: Int,
        val fps: Double?,
        val durationMs: Long,
        val sizeBytes: Long
    )

    private fun openRetriever(context: Context, uri: Uri): MediaMetadataRetriever? {
        return try {
            MediaMetadataRetriever().apply { setDataSource(context, uri) }
        } catch (_: Exception) {
            null
        }
    }

    private fun sourceSizeBytes(context: Context, uri: Uri): Long {
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun displaySize(width: Int, height: Int, rotation: Int): Pair<Int, Int> {
        return if (rotation == 90 || rotation == 270) Pair(height, width) else Pair(width, height)
    }

    suspend fun probeVideo(context: Context, inputUri: Uri): Result<VideoProbe> = withContext(Dispatchers.IO) {
        var retriever: MediaMetadataRetriever? = null
        try {
            val sizeBytes = sourceSizeBytes(context, inputUri)
            if (sizeBytes <= 0L) return@withContext Result.failure(Exception("Invalid media source"))
            if (sizeBytes > REEL_UPLOAD_MAX_BYTES) {
                return@withContext Result.failure(Exception("Video too large (max 64MB)"))
            }
            retriever = openRetriever(context, inputUri)
                ?: return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (dw, dh) = displaySize(w, h, rotation)
            if (dw <= 0 || dh <= 0) return@withContext Result.failure(Exception("Invalid video dimensions"))
            if (dw.toLong() * dh.toLong() > REEL_MAX_PIXELS) {
                return@withContext Result.failure(Exception("Video resolution too large (max 4K)"))
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (durationMs > 180_000L) return@withContext Result.failure(Exception("Video too long (max 3min)"))
            val fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()
            Result.success(VideoProbe(dw, dh, fps, durationMs, sizeBytes))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "probeVideo failed: ${e.message}", e)
            Result.failure(Exception("Probe failed: ${e.message}"))
        } finally {
            try {
                retriever?.release()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun getVideoFps(context: Context, inputUri: android.net.Uri): Double? = withContext(Dispatchers.IO) {
        var retriever: MediaMetadataRetriever? = null
        try {
            retriever = openRetriever(context, inputUri) ?: return@withContext null
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "getVideoFps failed: ${e.message}", e)
            null
        } finally {
            try {
                retriever?.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun scaledFrameAtTime(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        maxEdge: Int
    ): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (dw, dh) = displaySize(w, h, rotation)
            if (dw > 0 && dh > 0) {
                val scale = minOf(maxEdge.toFloat() / maxOf(dw, dh).toFloat(), 1f)
                val tw = (dw * scale).toInt().coerceAtLeast(2)
                val th = (dh * scale).toInt().coerceAtLeast(2)
                retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th)?.let { return it }
            }
        }
        return retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    }

    private fun saveFrame(context: Context, frame: Bitmap, prefix: String, maxDim: Int, quality: Int): Result<File> {
        var scaled: Bitmap? = null
        var outputFile: File? = null
        try {
            val longest = maxOf(frame.width, frame.height)
            val toEncode: Bitmap = if (longest > maxDim) {
                val scale = maxDim.toFloat() / longest.toFloat()
                scaled = frame.scale((frame.width * scale).toInt().coerceAtLeast(2), (frame.height * scale).toInt().coerceAtLeast(2))
                scaled
            } else {
                frame
            }
            outputFile = File(
                MediaStorage.getThumbnailsDir(context),
                "${prefix}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.jpg"
            )
            val encoded = outputFile.outputStream().use { out ->
                toEncode.compress(Bitmap.CompressFormat.JPEG, quality, out)
            }
            if (!encoded) {
                runCatching { outputFile.delete() }
                return Result.failure(Exception("Thumbnail encode failed"))
            }
            return if (outputFile.length() > 0L) {
                Result.success(outputFile)
            } else {
                runCatching { outputFile.delete() }
                Result.failure(Exception("Thumbnail generation failed"))
            }
        } catch (e: Throwable) {
            outputFile?.let { runCatching { it.delete() } }
            Log.e(TAG, "saveFrame failed: ${e.message}", e)
            return Result.failure(Exception("Thumbnail generation failed: ${e.message}"))
        } finally {
            val s = scaled
            if (s != null && s !== frame) {
                try { s.recycle() } catch (_: Exception) {}
            }
        }
    }

    suspend fun generateThumbnail(
        context: Context,
        inputUri: android.net.Uri,
        timeSeconds: Float = 1f
    ): Result<File> = withContext(Dispatchers.IO) {
        var retriever: MediaMetadataRetriever? = null
        try {
            retriever = openRetriever(context, inputUri)
                ?: return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
            val frame = scaledFrameAtTime(
                retriever,
                (timeSeconds * 1_000_000L).toLong(),
                960
            ) ?: return@withContext Result.failure(Exception("Thumbnail generation failed"))
            try {
                saveFrame(context, frame, "thumb", 960, 85)
            } finally {
                try {
                    if (!frame.isRecycled) frame.recycle()
                } catch (_: Exception) {
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "generateThumbnail failed: ${e.message}", e)
            Result.failure(Exception("Thumbnail generation failed: ${e.message}"))
        } finally {
            try {
                retriever?.release()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun generateThumbnailSmall(
        context: Context,
        inputUri: android.net.Uri,
        timeSeconds: Float = 1f
    ): Result<File> = withContext(Dispatchers.IO) {
        var retriever: MediaMetadataRetriever? = null
        try {
            retriever = openRetriever(context, inputUri)
                ?: return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
            val frame = scaledFrameAtTime(
                retriever,
                (timeSeconds * 1_000_000L).toLong(),
                480
            ) ?: return@withContext Result.failure(Exception("Small thumbnail failed"))
            try {
                saveFrame(context, frame, "thumb_s", 480, 70)
            } finally {
                try {
                    if (!frame.isRecycled) frame.recycle()
                } catch (_: Exception) {
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "generateThumbnailSmall failed: ${e.message}", e)
            Result.failure(Exception("Small thumbnail failed: ${e.message}"))
        } finally {
            try {
                retriever?.release()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun copyThrough(
        context: Context,
        inputUri: Uri,
        onProgress: ((Float) -> Unit)?
    ): Result<ReelPrepareResult> = withContext(Dispatchers.IO) {
        var retriever: MediaMetadataRetriever? = null
        try {
            val srcSize = sourceSizeBytes(context, inputUri)
            if (srcSize <= 0L) return@withContext Result.failure(Exception("Invalid media source"))
            if (srcSize > MAX_INPUT_BYTES) return@withContext Result.failure(Exception("Video too large (max 256MB)"))
            retriever = openRetriever(context, inputUri)
                ?: return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (origWidth, origHeight) = displaySize(w, h, rotation)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val origFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()
            try {
                retriever.release()
            } catch (_: Exception) {
            }
            retriever = null
            if (origWidth <= 0 || origHeight <= 0) {
                return@withContext Result.failure(Exception("Invalid video dimensions"))
            }
            if (origWidth.toLong() * origHeight.toLong() > REEL_MAX_PIXELS) {
                return@withContext Result.failure(Exception("Video resolution too large (max 4K)"))
            }
            if (durationMs > 180_000L) return@withContext Result.failure(Exception("Video too long (max 3min)"))

            onProgress?.invoke(0.25f)
            val existingFile = if (inputUri.scheme == "file") inputUri.path?.let { File(it) } else null
            val outputFile: File = if (existingFile != null && existingFile.isFile && existingFile.length() > 0L) {
                existingFile
            } else {
                val exportsDir = MediaStorage.getExportsDir(context)
                val dest = File(exportsDir, "reel_${UUID.randomUUID()}.mp4")
                val tmp = File(exportsDir, "${dest.name}.tmp")
                val input = context.contentResolver.openInputStream(inputUri)
                    ?: return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
                try {
                    input.use { ins ->
                        tmp.outputStream().use { out -> ins.copyTo(out) }
                    }
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                } catch (e: Exception) {
                    tmp.delete()
                    throw e
                }
                dest
            }
            onProgress?.invoke(1f)
            val targetFps = origFps?.toInt() ?: 24
            Result.success(
                ReelPrepareResult(
                    outputUri = Uri.fromFile(outputFile),
                    wasReencoded = false,
                    originalWidth = origWidth,
                    originalHeight = origHeight,
                    originalFps = origFps,
                    targetFps = targetFps,
                    durationMs = durationMs,
                    sizeBefore = srcSize,
                    sizeAfter = outputFile.length()
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "prepareReelVideo failed: ${e.message}", e)
            Result.failure(Exception("Reel preparation failed: ${e.message}"))
        } finally {
            try {
                retriever?.release()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Real preparation: videos already at/below 720p are copied through;
     * anything larger is genuinely re-encoded with Media3 Transformer to
     * 720p H.264/AAC. [onProgress] reports 0..1 for the compression stage.
     */
    suspend fun prepareReelVideo(
        context: Context,
        inputUri: Uri,
        onProgress: ((Float) -> Unit)? = null,
        forceNormalize: Boolean = false
    ): Result<ReelPrepareResult> {
        val probe = probeVideo(context, inputUri).getOrElse { return Result.failure(it) }
        val needsTranscode = forceNormalize || probe.height > 720
        return if (needsTranscode) {
            transcodeTo720(context, inputUri, probe, onProgress)
        } else {
            copyThrough(context, inputUri, onProgress)
        }
    }

    /** Kept for compatibility: always re-encodes to 720p. */
    suspend fun prepareReelVideoCompact(
        context: Context,
        inputUri: android.net.Uri,
        onProgress: ((Float) -> Unit)? = null
    ): Result<ReelPrepareResult> = prepareReelVideo(context, inputUri, onProgress, forceNormalize = true)

    private suspend fun transcodeTo720(
        context: Context,
        inputUri: Uri,
        probe: VideoProbe,
        onProgress: ((Float) -> Unit)?
    ): Result<ReelPrepareResult> = withContext(Dispatchers.Main) {
        val deferred = CompletableDeferred<File>()
        val outputFile = File(MediaStorage.getExportsDir(context), "reel_720_${UUID.randomUUID()}.mp4")
        try {
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (outputFile.exists() && outputFile.length() > 0L) {
                            deferred.complete(outputFile)
                        } else {
                            deferred.completeExceptionally(IllegalStateException("Transcode produced no file"))
                        }
                    }

                    override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                        deferred.completeExceptionally(
                            IllegalStateException("Transcode failed: ${exception.message}", exception)
                        )
                    }
                })
                .build()
            val effects = Effects.Builder()
                .setVideoEffects(listOf(Presentation.createForHeight(720)))
                .build()
            val edited = EditedMediaItem.Builder(MediaItem.fromUri(inputUri))
                .setEffects(effects)
                .build()
            val composition = Composition.Builder(edited).build()
            transformer.start(composition, outputFile.absolutePath)
            val pollJob = launch {
                while (!deferred.isCompleted) {
                    val holder = ProgressHolder()
                    val state = transformer.getProgress(holder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress?.invoke((holder.progress / 100f).coerceIn(0f, 1f))
                    }
                    delay(200)
                }
            }
            try {
                val done = deferred.await()
                pollJob.cancel()
                onProgress?.invoke(1f)
                Result.success(
                    ReelPrepareResult(
                        outputUri = Uri.fromFile(done),
                        wasReencoded = true,
                        originalWidth = probe.width,
                        originalHeight = probe.height,
                        originalFps = probe.fps,
                        targetFps = probe.fps?.toInt() ?: 24,
                        durationMs = probe.durationMs,
                        sizeBefore = probe.sizeBytes,
                        sizeAfter = done.length()
                    )
                )
            } catch (e: CancellationException) {
                transformer.cancel()
                throw e
            } catch (e: Throwable) {
                pollJob.cancel()
                runCatching { outputFile.delete() }
                Result.failure(e)
            }
        } catch (e: CancellationException) {
            runCatching { outputFile.delete() }
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "transcodeTo720 failed: ${e.message}", e)
            runCatching { outputFile.delete() }
            Result.failure(IllegalStateException("Transcode failed: ${e.message}", e))
        }
    }
}
