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
import android.os.Build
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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume
object ReelVideoTranscoder {
    private const val TAG = "ReelVideoTranscoder"
    private val encodeSemaphore = kotlinx.coroutines.sync.Semaphore(2)
    private const val MAX_INPUT_BYTES = 256L * 1024L * 1024L
    const val REEL_MAX_SHORT_EDGE = 480
    const val REEL_MAX_LONG_EDGE = 854
    const val REEL_MAX_FPS = 30
    // M-10: hard pixel ceiling (3840x2160). Above this the retriever/encoder
    // path risks multi-hundred-MB frame buffers; reject instead of OOM.
    private const val REEL_MAX_PIXELS = 3840L * 2160L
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
            // M-13: duplicate dim check deleted (was pasted twice).
            if (dw <= 0 || dh <= 0) return@withContext Result.failure(Exception("Invalid video dimensions"))
            // M-10: reject >4K sources before any decode/encode attempt.
            if (dw.toLong() * dh.toLong() > REEL_MAX_PIXELS) {
                return@withContext Result.failure(Exception("Video resolution too large (max 4K)"))
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (durationMs > 180_000L) return@withContext Result.failure(Exception("Video too long (max 3min)"))
            // M-11 profile-once: read fps from the already-open retriever
            // instead of reopening it via getVideoFps().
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
    // Presentation.createForShortSide was removed in media3 1.7; this computes
    // the same capped size (short edge <= 480, long edge <= 854, aspect kept,
    // never upscaled) and expresses it with createForWidthAndHeight.
    private fun scaledReelSize(sourceWidth: Int, sourceHeight: Int): Pair<Int, Int> {
        if (sourceWidth <= 0 || sourceHeight <= 0) return Pair(sourceWidth, sourceHeight)
        val shortEdge = minOf(sourceWidth, sourceHeight).toFloat()
        val longEdge = maxOf(sourceWidth, sourceHeight).toFloat()
        val scale = minOf(REEL_MAX_SHORT_EDGE / shortEdge, REEL_MAX_LONG_EDGE / longEdge, 1f)
        fun even(v: Float): Int {
            val r = (v + 0.5f).toInt()
            return (if (r % 2 == 0) r else r + 1).coerceAtLeast(2)
        }
        return Pair(even(sourceWidth * scale), even(sourceHeight * scale))
    }

    private fun presentationForReel(sourceWidth: Int, sourceHeight: Int): Presentation? {
        if (sourceWidth <= 0 || sourceHeight <= 0) return null
        val (w, h) = scaledReelSize(sourceWidth, sourceHeight)
        return Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT)
    }

    // M-11: size-aware bitrate, profiled once from the already-probed
    // source. The old fixed 1.4 Mbps both overshot small clips (wasted
    // upload) and produced ~30 MB files for 3-min reels that stall on
    // mobile links (the second "compact" pass existed to fix that).
    // Now: min(pixel-based @0.12bpp, duration-based fit to the soft
    // ceiling, 1.4 Mbps cap), floored at 350 kbps so long reels stay
    // watchable instead of blocky.
    private fun reelBitrateBps(outWidth: Int, outHeight: Int, targetFps: Int, durationMs: Long): Int {
        val byPixels = (outWidth.toLong() * outHeight.toLong() * targetFps * 12L / 100L).toInt()
        val byDuration = if (durationMs > 0L) {
            ((REEL_UPLOAD_SOFT_CEILING * 8L * 85L / 100L) / (durationMs / 1000L).coerceAtLeast(1L)).toInt()
        } else Int.MAX_VALUE
        return minOf(byPixels, byDuration, 1_400_000).coerceAtLeast(350_000)
    }

    // M-9: bounded transcode. 3x the source duration (encoder slower
    // than realtime on low-end hardware), never below 60s.
    private fun transformTimeoutMs(durationMs: Long): Long =
        maxOf(60_000L, durationMs.coerceAtLeast(0L) * 3L)
    private suspend fun runTransformer(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        targetFps: Int,
        onProgress: ((Float) -> Unit)?,
        sourceWidth: Int = 0,
        sourceHeight: Int = 0,
        durationMs: Long = 0L,
        targetBitrateBps: Int = 1_400_000
    ): Result<Unit> {
        var transformer: Transformer? = null
        return try {
            encodeSemaphore.acquire()
            try {
                val mainLooper = Looper.getMainLooper()
                val mainHandler = Handler(mainLooper)
                // M-9: bound the await. On timeout withTimeoutOrNull cancels
                // the coroutine, invokeOnCancellation below cancels the
                // Transformer and deletes the partial output; we then
                // surface a timeout failure instead of hanging a semaphore
                // slot (of 2) forever.
                val timedResult = withTimeoutOrNull(transformTimeoutMs(durationMs)) {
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
                            // M-11: caller-profiled size-aware bitrate (was a
                            // fixed ~1.4 Mbps that overshot small clips and
                            // produced ~30MB 3-minute files). 2s GOP keeps
                            // mid-file joins/seeks cheap for range streaming.
                            .setEncoderFactory(
                                DefaultEncoderFactory.Builder(appContext)
                                    .setRequestedVideoEncoderSettings(
                                        VideoEncoderSettings.Builder()
                                            .setBitrate(targetBitrateBps)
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
                }
                if (timedResult == null) {
                    runCatching { if (outputFile.exists()) outputFile.delete() }
                    return Result.failure(Exception("Transform timed out"))
                }
                timedResult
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
            // M-11 profile-once: fps from this same retriever pass (was a
            // second open via getVideoFps()).
            val origFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()
            try {
                retriever.release()
            } catch (_: Exception) {
            }
            retriever = null
            if (origWidth <= 0 || origHeight <= 0) {
                return@withContext Result.failure(Exception("Invalid video dimensions"))
            }
            // M-10: reject >4K sources before passthrough/transcode.
            if (origWidth.toLong() * origHeight.toLong() > REEL_MAX_PIXELS) {
                return@withContext Result.failure(Exception("Video resolution too large (max 4K)"))
            }
            if (durationMs > 180_000L) return@withContext Result.failure(Exception("Video too long (max 3min)"))
            val shortEdge = minOf(origWidth, origHeight)
            val longEdge = maxOf(origWidth, origHeight)
            val withinSpec =
                shortEdge <= REEL_MAX_SHORT_EDGE &&
                    longEdge <= REEL_MAX_LONG_EDGE &&
                    // M-13: unknown fps is NOT within spec — a null
                    // CAPTURE_FRAMERATE used to passthrough unverified
                    // sources. Null now forces a normalized re-encode.
                    (origFps != null && origFps <= REEL_MAX_FPS)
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
            // M-11 (storage, fail-closed): usableSpace==0 means "unknown /
            // query failed" (File.usableSpace returns 0 on error) and the
            // old `usable in 1 until srcFile` check let it sail through to
            // a transcode that then failed mid-encode. Passthrough above
            // needs no space and is unaffected.
            val usable = try { MediaStorage.getExportsDir(context).usableSpace } catch (_: Exception) { 0L }
            if (usable <= 0L || usable < srcFile) {
                return@withContext Result.failure(Exception("Not enough storage space"))
            }
            outputFile = File(
                MediaStorage.getExportsDir(context),
                "reel_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.mp4"
            )
            val (outWidth, outHeight) = scaledReelSize(origWidth, origHeight)
            val bitrateBps = reelBitrateBps(outWidth, outHeight, targetFps, durationMs)
            Log.i(TAG, "Reel transcode (${origWidth}x$origHeight ${origFps?.let { "%.1f".format(it) } ?: "?"}fps -> ${outWidth}x$outHeight @ ${targetFps}fps, ${bitrateBps}bps, H264/AAC, mode=${if (needsDownscale) "downscale" else "size-only"})")
            val transformResult = runTransformer(context, inputUri, outputFile, targetFps, onProgress, origWidth, origHeight, durationMs, bitrateBps)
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
        var scaled: Bitmap? = null
        try {
            scaled = if (maxOf(frame.width, frame.height) > maxEdge) {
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
            val toEncode: Bitmap = scaled ?: frame
            outputFile = File(
                MediaStorage.getThumbnailsDir(context),
                "${prefix}_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.jpg"
            )
            val encoded = outputFile.outputStream().use { out ->
                toEncode.compress(Bitmap.CompressFormat.JPEG, quality, out)
            }
            if (!encoded) {
                // M-12: delete the partial/empty thumbnail (the old code
                // returned failure leaving the corrupt .jpg in place).
                runCatching { outputFile.delete() }
                return Result.failure(Exception("Thumbnail encode failed"))
            }
            return if (outputFile.length() > 0L) {
                Log.i(TAG, "Thumbnail generated → ${outputFile.absolutePath}")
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
            // M-14: recycle our scaled copy on every path (success,
            // encode-false, exception). When scaled === frame the caller
            // owns recycling, so it is left untouched here.
            val s = scaled
            if (s != null && s !== frame) {
                try { s.recycle() } catch (_: Exception) {}
            }
        }
    }

    // M-14: on API 30+ decode at thumbnail size instead of full-frame
    // then scaling in saveFrame (a 4K source frame is ~33 MB transiently).
    // Falls back to getFrameAtTime pre-API30 or when scaling yields null;
    // saveFrame still caps anything larger that slips through.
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
            val frame = scaledFrameAtTime(
                retriever,
                (timeSeconds * 1_000_000L).toLong(),
                480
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
            // M-11 profile-once (same retriever pass, no second open).
            val origFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()
            try {
                retriever.release()
            } catch (_: Exception) {
            }
            retriever = null
            if (origWidth <= 0 || origHeight <= 0) {
                return@withContext Result.failure(Exception("Invalid video dimensions"))
            }
            // M-10: same 4K ceiling as prepareReelVideo/probeVideo.
            if (origWidth.toLong() * origHeight.toLong() > REEL_MAX_PIXELS) {
                return@withContext Result.failure(Exception("Video resolution too large (max 4K)"))
            }
            if (durationMs > 180_000L) return@withContext Result.failure(Exception("Video too long (max 3min)"))
            // M-11 storage fail-closed for the compact path (usable==0 is
            // File.usableSpace's error sentinel and must not pass).
            val usable = try { MediaStorage.getExportsDir(context).usableSpace } catch (_: Exception) { 0L }
            if (usable <= 0L || usable < srcSize) {
                return@withContext Result.failure(Exception("Not enough storage space"))
            }
            val targetFps = when {
                origFps == null -> 24
                origFps > 30 -> 24
                else -> origFps.toInt().coerceIn(1, 24)
            }
            outputFile = File(
                MediaStorage.getExportsDir(context),
                "reel480_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.mp4"
            )
            val (outWidth, outHeight) = scaledReelSize(origWidth, origHeight)
            val bitrateBps = reelBitrateBps(outWidth, outHeight, targetFps, durationMs)
            Log.i(TAG, "Reel COMPACT transcode (${origWidth}x$origHeight → ${outWidth}x$outHeight @${targetFps}fps ${bitrateBps}bps/H264): hardware encode")
            val transformResult = runTransformer(context, inputUri, outputFile, targetFps, onProgress, origWidth, origHeight, durationMs, bitrateBps)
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
