// media3's UnstableApi is an AndroidX @Experimental marker, not a Kotlin
// @RequiresOptIn annotation, so @OptIn has no effect on it and the compiler
// warns about it. Annotating the file with the marker itself is the form
// media3 documents.
@file:androidx.media3.common.util.UnstableApi
package com.example.data.media
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
object FFmpegEngine {
    private const val TAG = "FFmpegEngine"
    private val encodeSemaphore = kotlinx.coroutines.sync.Semaphore(2)
    private const val MAX_INPUT_BYTES = 256L * 1024L * 1024L
    const val REEL_MAX_SHORT_EDGE = 480
    const val REEL_MAX_LONG_EDGE = 854
    const val REEL_MAX_FPS = 30
    private const val REEL_UPLOAD_SOFT_CEILING = 6L * 1024L * 1024L
    // The ceiling of the direct upload path. The backend signs the upload
    // with the same limit, so a reel that passes here is accepted by the
    // object store. The fallback path (the bytes through the backend) is
    // still limited to 16 MB by the server.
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
            retriever = openRetriever(context, inputUri)
                ?: return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (dw, dh) = displaySize(w, h, rotation)
            if (dw <= 0 || dh <= 0) return@withContext Result.failure(Exception("No video stream"))
            if (dw <= 0 || dh <= 0) return@withContext Result.failure(Exception("Invalid video dimensions"))
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (durationMs > 180_000L) return@withContext Result.failure(Exception("Video too long (max 3min)"))
            Result.success(VideoProbe(dw, dh, getVideoFps(context, inputUri), durationMs, sizeBytes))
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
    // Presentation.createForShortSide was removed in media3 1.7; this computes
    // the same capped size (short edge <= 480, long edge <= 854, aspect kept,
    // never upscaled) and expresses it with createForWidthAndHeight.
    private fun presentationForReel(sourceWidth: Int, sourceHeight: Int): Presentation? {
        if (sourceWidth <= 0 || sourceHeight <= 0) return null
        val shortEdge = minOf(sourceWidth, sourceHeight).toFloat()
        val longEdge = maxOf(sourceWidth, sourceHeight).toFloat()
        val scale = minOf(REEL_MAX_SHORT_EDGE / shortEdge, REEL_MAX_LONG_EDGE / longEdge, 1f)
        fun even(v: Float): Int {
            val r = (v + 0.5f).toInt()
            return (if (r % 2 == 0) r else r + 1).coerceAtLeast(2)
        }
        return Presentation.createForWidthAndHeight(
            even(sourceWidth * scale),
            even(sourceHeight * scale),
            Presentation.LAYOUT_SCALE_TO_FIT
        )
    }
    private suspend fun runTransformer(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        targetFps: Int,
        onProgress: ((Float) -> Unit)?,
        sourceWidth: Int = 0,
        sourceHeight: Int = 0
    ): Result<Unit> {
        var transformer: Transformer? = null
        return try {
            encodeSemaphore.acquire()
            try {
                val mainLooper = Looper.getMainLooper()
                val mainHandler = Handler(mainLooper)
                suspendCancellableCoroutine { cont ->
                    val appContext = context.applicationContext
                    val pollScope = CoroutineScope(cont.context + SupervisorJob())
                    var progressJob: kotlinx.coroutines.Job? = null
                    val listener = object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            // Listener callbacks run on the Transformer thread:
                            // nothing may escape them, or the process dies at
                            // 100% with no completion handling at all.
                            try {
                                progressJob?.cancel()
                                pollScope.cancel()
                                if (outputFile.exists() && outputFile.length() > 0L) {
                                    // Isolated: a throwing progress callback must
                                    // never skip the resume below (that hang
                                    // would hold one of only 2 semaphore slots
                                    // forever and brick all transcoding).
                                    try { onProgress?.invoke(1f) } catch (_: Throwable) {}
                                    if (cont.isActive) cont.resume(Result.success(Unit))
                                } else {
                                    runCatching { if (outputFile.exists()) outputFile.delete() }
                                    if (cont.isActive) cont.resume(Result.failure(Exception("Transform produced empty output")))
                                }
                            } catch (_: Throwable) {
                            }
                        }
                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            try {
                                progressJob?.cancel()
                                pollScope.cancel()
                                runCatching { if (outputFile.exists()) outputFile.delete() }
                                if (cont.isActive) cont.resume(
                                    Result.failure(Exception("Transform failed: ${exportException.message ?: "unknown"}"))
                                )
                            } catch (_: Throwable) {
                            }
                        }
                    }
                    val built: Transformer = try {
                        Transformer.Builder(appContext)
                            .setVideoMimeType(MimeTypes.VIDEO_H264)
                            .setAudioMimeType(MimeTypes.AUDIO_AAC)
                            // Fixed ~1.4 Mbps at <=854x480@30 (~0.135 bits/pixel):
                            // the encoder default targets gives oversized files
                            // that stall on mobile links (live complaint:
                            // reels play-stop-play). 2s GOP keeps mid-file
                            // joins/seeks cheap for range streaming.
                            .setEncoderFactory(
                                DefaultEncoderFactory.Builder(appContext)
                                    .setRequestedVideoEncoderSettings(
                                        VideoEncoderSettings.Builder()
                                            .setBitrate(1_400_000)
                                            .setiFrameIntervalSeconds(2f)
                                            .build()
                                    )
                                    .build()
                            )
                            .setPortraitEncodingEnabled(true)
                            .setLooper(mainLooper)
                            .addListener(listener)
                            .build()
                    } catch (e: Throwable) {
                        progressJob?.cancel()
                        pollScope.cancel()
                        if (cont.isActive) cont.resume(Result.failure(e as? Exception ?: Exception("$e")))
                        return@suspendCancellableCoroutine
                    }
                    transformer = built
                    val presentation = presentationForReel(sourceWidth, sourceHeight)
                    val edited = EditedMediaItem.Builder(MediaItem.fromUri(inputUri))
                        .setEffects(
                            Effects(
                                emptyList<AudioProcessor>(),
                                listOfNotNull(presentation)
                            )
                        )
                        .setFrameRate(targetFps)
                        .build()
                    progressJob = pollScope.launch {
                        val holder = ProgressHolder()
                        while (isActive) {
                            try {
                                mainHandler.post {
                                    try {
                                        val state = built.getProgress(holder)
                                        if (state != Transformer.PROGRESS_STATE_NOT_STARTED) {
                                            val f = (holder.progress / 100f).coerceIn(0f, 1f)
                                            onProgress?.invoke(f)
                                        }
                                    } catch (_: Exception) {}
                                }
                            } catch (_: Exception) {
                            }
                            delay(200)
                        }
                    }
                    mainHandler.post {
                        try {
                            built.start(edited, outputFile.absolutePath)
                        } catch (e: Throwable) {
                            progressJob?.cancel()
                            pollScope.cancel()
                            if (outputFile.exists()) outputFile.delete()
                            if (cont.isActive) cont.resume(Result.failure(e as? Exception ?: Exception("$e")))
                        }
                    }
                    cont.invokeOnCancellation {
                        pollScope.cancel()
                        progressJob?.cancel()
                        mainHandler.post { runCatching { built.cancel() } }
                        if (outputFile.exists()) outputFile.delete()
                    }
                }
            } finally {
                encodeSemaphore.release()
            }
        } catch (e: CancellationException) {
            if (outputFile.exists()) outputFile.delete()
            throw e
        } catch (e: Throwable) {
            if (outputFile.exists()) outputFile.delete()
            Log.e(TAG, "runTransformer failed: ${e.message}", e)
            Result.failure(Exception("Reel preparation failed: ${e.message}"))
        }
    }
    suspend fun prepareReelVideo(
        context: Context,
        inputUri: Uri,
        onProgress: ((Float) -> Unit)? = null,
        forceNormalize: Boolean = false
    ): Result<ReelPrepareResult> = withContext(Dispatchers.IO) {
        var outputFile: File? = null
        var retriever: MediaMetadataRetriever? = null
        try {
            val srcFile = sourceSizeBytes(context, inputUri)
            if (srcFile <= 0L) return@withContext Result.failure(Exception("Invalid media source"))
            if (srcFile > MAX_INPUT_BYTES) return@withContext Result.failure(Exception("Video too large (max 256MB)"))
            retriever = openRetriever(context, inputUri)
                ?: return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (origWidth, origHeight) = displaySize(w, h, rotation)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            try {
                retriever.release()
            } catch (_: Exception) {
            }
            retriever = null
            val origFps = getVideoFps(context, inputUri)
            if (durationMs > 180_000L) return@withContext Result.failure(Exception("Video too long (max 3min)"))
            try {
                val usable = MediaStorage.getExportsDir(context).usableSpace
                if (usable in 1 until srcFile) {
                    return@withContext Result.failure(Exception("Not enough storage space"))
                }
            } catch (_: Exception) {}
            val shortEdge = minOf(origWidth, origHeight)
            val longEdge = maxOf(origWidth, origHeight)
            val withinSpec =
                shortEdge <= REEL_MAX_SHORT_EDGE &&
                    longEdge <= REEL_MAX_LONG_EDGE &&
                    (origFps == null || origFps <= REEL_MAX_FPS)
            val needsDownscale = !withinSpec
            val needsSizeReduction = withinSpec && srcFile > REEL_UPLOAD_SOFT_CEILING
            val needsCompression = forceNormalize || needsDownscale || needsSizeReduction
            if (!needsCompression) {
                Log.i(TAG, "Reel passthrough (${origWidth}x$origHeight ${origFps?.let { "%.1f".format(it) } ?: "?"}fps — already ≤${REEL_MAX_SHORT_EDGE}p/${REEL_MAX_FPS}fps & ≤${REEL_UPLOAD_SOFT_CEILING / 1024 / 1024}MB): original kept")
                if (onProgress != null) onProgress(1f)
                return@withContext Result.success(
                    ReelPrepareResult(
                        outputUri = inputUri,
                        wasReencoded = false,
                        originalWidth = origWidth,
                        originalHeight = origHeight,
                        originalFps = origFps,
                        targetFps = origFps?.toInt()?.coerceAtLeast(1) ?: 30,
                        durationMs = durationMs,
                        sizeBefore = srcFile,
                        sizeAfter = srcFile
                    )
                )
            }
            val targetFps = if (origFps != null && origFps > REEL_MAX_FPS) REEL_MAX_FPS else origFps?.toInt()?.coerceAtLeast(1) ?: REEL_MAX_FPS
            outputFile = File(
                MediaStorage.getExportsDir(context),
                "reel_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.mp4"
            )
            Log.i(TAG, "Reel transcode (${origWidth}x$origHeight ${origFps?.let { "%.1f".format(it) } ?: "?"}fps -> ${REEL_MAX_SHORT_EDGE}p @ ${targetFps}fps, H264/AAC, mode=${if (needsDownscale) "downscale" else "size-only"})")
            val transformResult = runTransformer(context, inputUri, outputFile, targetFps, onProgress, origWidth, origHeight)
            if (transformResult.isFailure) {
                outputFile.let { if (it.exists()) it.delete() }
                return@withContext Result.failure(transformResult.exceptionOrNull() ?: Exception("Transform failed"))
            }
            val sizeAfter = outputFile.length()
            if (sizeAfter > REEL_UPLOAD_MAX_BYTES) {
                outputFile.let { if (it.exists()) it.delete() }
                return@withContext Result.failure(
                    Exception("Transcoded video exceeds the upload limit (${REEL_UPLOAD_MAX_BYTES / (1024 * 1024)}MB max)")
                )
            }
            Log.i(TAG, "Reel transcoded successfully (${formatSize(srcFile)} → ${formatSize(sizeAfter)})")
            if (onProgress != null) onProgress(1f)
            Result.success(
                ReelPrepareResult(
                    outputUri = Uri.fromFile(outputFile),
                    wasReencoded = true,
                    originalWidth = origWidth,
                    originalHeight = origHeight,
                    originalFps = origFps,
                    targetFps = targetFps,
                    durationMs = durationMs,
                    sizeBefore = srcFile,
                    sizeAfter = sizeAfter
                )
            )
        } catch (e: CancellationException) {
            outputFile?.let { if (it.exists()) it.delete() }
            throw e
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "prepareReelVideo failed: ${e.message}", e)
            Result.failure(Exception("Reel preparation failed: ${e.message}"))
        } finally {
            try {
                retriever?.release()
            } catch (_: Exception) {
            }
        }
    }
    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < units.size - 1) {
            v /= 1024
            i++
        }
        return "%.1f %s".format(v, units[i])
    }
    private fun saveFrame(
        context: Context,
        frame: Bitmap,
        prefix: String,
        maxEdge: Int,
        quality: Int
    ): Result<File> {
        var outputFile: File? = null
        try {
            val scaled = if (maxOf(frame.width, frame.height) > maxEdge) {
                val scale = maxEdge.toFloat() / maxOf(frame.width, frame.height).toFloat()
                Bitmap.createScaledBitmap(
                    frame,
                    (frame.width * scale).toInt().coerceAtLeast(2),
                    (frame.height * scale).toInt().coerceAtLeast(2),
                    true
                )
            } else {
                frame
            }
            outputFile = File(
                MediaStorage.getThumbnailsDir(context),
                "${prefix}_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.jpg"
            )
            outputFile.outputStream().use { out ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                    return Result.failure(Exception("Thumbnail encode failed"))
                }
            }
            if (scaled !== frame) {
                try {
                    scaled.recycle()
                } catch (_: Exception) {
                }
            }
            return if (outputFile.length() > 0L) {
                Log.i(TAG, "Thumbnail generated → ${outputFile.absolutePath}")
                Result.success(outputFile)
            } else {
                outputFile.delete()
                Result.failure(Exception("Thumbnail generation failed"))
            }
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "saveFrame failed: ${e.message}", e)
            return Result.failure(Exception("Thumbnail generation failed: ${e.message}"))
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
            val frame = retriever.getFrameAtTime(
                (timeSeconds * 1_000_000L).toLong(),
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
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
    /**
     * Extract three lightweight frames from different parts of a reel for server-side
     * policy review. Every frame must succeed: publishing with a partial sample is unsafe.
     */
    suspend fun generateModerationFrames(
        context: Context,
        inputUri: Uri,
        durationSeconds: Float
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        if (!durationSeconds.isFinite() || durationSeconds < 0.5f) {
            return@withContext Result.failure(Exception("Reel is too short to sample for moderation"))
        }
        val last = (durationSeconds - 0.1f).coerceAtLeast(0f)
        val times = listOf(0.05f, 0.5f, 0.9f).map { fraction ->
            (durationSeconds * fraction).coerceIn(0f, last)
        }.distinct()
        if (times.size != 3) {
            return@withContext Result.failure(Exception("Could not select three distinct moderation frames"))
        }
        val frames = mutableListOf<File>()
        try {
            for (time in times) {
                val result = generateThumbnailSmall(context, inputUri, time)
                if (result.isFailure) {
                    frames.forEach { runCatching { it.delete() } }
                    return@withContext Result.failure(
                        result.exceptionOrNull() ?: Exception("Moderation frame extraction failed")
                    )
                }
                val frame = result.getOrThrow()
                if (!frame.isFile || frame.length() <= 0L) {
                    frames.forEach { runCatching { it.delete() } }
                    runCatching { frame.delete() }
                    return@withContext Result.failure(Exception("Empty moderation frame"))
                }
                frames += frame
            }
            Result.success(frames)
        } catch (e: kotlinx.coroutines.CancellationException) {
            frames.forEach { runCatching { it.delete() } }
            throw e
        } catch (t: Throwable) {
            frames.forEach { runCatching { it.delete() } }
            Result.failure(Exception("Moderation frame extraction failed", t))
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
            val frame = retriever.getFrameAtTime(
                (timeSeconds * 1_000_000L).toLong(),
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: return@withContext Result.failure(Exception("Small thumbnail failed"))
            try {
                val result = saveFrame(context, frame, "thumb_s", 480, 70)
                if (result.isSuccess) {
                    val f = result.getOrThrow()
                    Log.i(TAG, "Small thumbnail generated → ${f.absolutePath} (${f.length()}B)")
                }
                result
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
    suspend fun prepareReelVideoCompact(
        context: Context,
        inputUri: android.net.Uri,
        onProgress: ((Float) -> Unit)? = null
    ): Result<ReelPrepareResult> = withContext(Dispatchers.IO) {
        var outputFile: File? = null
        var retriever: MediaMetadataRetriever? = null
        try {
            val srcSize = sourceSizeBytes(context, inputUri)
            if (srcSize <= 0L) return@withContext Result.failure(Exception("Invalid media source"))
            // Parity with prepareReelVideo: never start a transcode that the
            // main path would have refused outright.
            if (srcSize > MAX_INPUT_BYTES) return@withContext Result.failure(Exception("Video too large (max 256MB)"))
            retriever = openRetriever(context, inputUri)
                ?: return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (origWidth, origHeight) = displaySize(w, h, rotation)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            try {
                retriever.release()
            } catch (_: Exception) {
            }
            retriever = null
            val origFps = getVideoFps(context, inputUri)
            if (durationMs > 180_000L) return@withContext Result.failure(Exception("Video too long (max 3min)"))
            val targetFps = when {
                origFps == null -> 24
                origFps > 30 -> 24
                else -> origFps.toInt().coerceIn(1, 24)
            }
            outputFile = File(
                MediaStorage.getExportsDir(context),
                "reel480_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.mp4"
            )
            Log.i(TAG, "Reel COMPACT transcode (${origWidth}x$origHeight → 480p/24fps/H264): hardware encode")
            val transformResult = runTransformer(context, inputUri, outputFile, targetFps, onProgress, origWidth, origHeight)
            if (transformResult.isFailure) {
                outputFile.let { if (it.exists()) it.delete() }
                return@withContext Result.failure(transformResult.exceptionOrNull() ?: Exception("Compact compression failed"))
            }
            val sizeAfter = outputFile.length()
            if (sizeAfter > REEL_UPLOAD_MAX_BYTES) {
                outputFile.let { if (it.exists()) it.delete() }
                return@withContext Result.failure(
                    Exception("Transcoded video exceeds the upload limit (${REEL_UPLOAD_MAX_BYTES / (1024 * 1024)}MB max)")
                )
            }
            Log.i(TAG, "Reel compact OK (${formatSize(srcSize)} → ${formatSize(sizeAfter)})")
            if (onProgress != null) onProgress(1f)
            Result.success(
                ReelPrepareResult(
                    outputUri = Uri.fromFile(outputFile),
                    wasReencoded = true,
                    originalWidth = origWidth,
                    originalHeight = origHeight,
                    originalFps = origFps,
                    targetFps = targetFps,
                    durationMs = durationMs,
                    sizeBefore = srcSize,
                    sizeAfter = sizeAfter
                )
            )
        } catch (e: CancellationException) {
            outputFile?.let { if (it.exists()) it.delete() }
            throw e
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "prepareReelVideoCompact failed: ${e.message}", e)
            Result.failure(Exception("Compact compression failed: ${e.message}"))
        } finally {
            try {
                retriever?.release()
            } catch (_: Exception) {
            }
        }
    }
}
