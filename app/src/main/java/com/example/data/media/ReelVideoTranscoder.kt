package com.example.data.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Lightweight reel media helpers based only on the Android framework
 * (MediaMetadataRetriever). No transcoding: videos are copied as-is and
 * uploaded in their original form, which keeps the app small and fast.
 * Publishing is immediate (no moderation gate on the client).
 */
object ReelVideoTranscoder {
    private const val TAG = "ReelVideoTranscoder"
    private const val MAX_INPUT_BYTES = 256L * 1024L * 1024L
    private const val REEL_MAX_PIXELS = 3840L * 2160L
    // Match backend MAX_UPLOAD_BYTES (16 MB) so oversized reels fail fast locally.
    const val REEL_UPLOAD_MAX_BYTES = 16L * 1024L * 1024L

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
            // Fail fast: oversized reels currently pass prepare, then die late
            // at upload time (backend rejects >16MB, presign unimplemented).
            if (sizeBytes > REEL_UPLOAD_MAX_BYTES) {
                return@withContext Result.failure(Exception("Video too large (max 16MB)"))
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
                scaled = Bitmap.createScaledBitmap(
                    frame,
                    (frame.width * scale).toInt().coerceAtLeast(2),
                    (frame.height * scale).toInt().coerceAtLeast(2),
                    true
                )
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

    suspend fun prepareReelVideo(
        context: Context,
        inputUri: Uri,
        onProgress: ((Float) -> Unit)? = null,
        forceNormalize: Boolean = false
    ): Result<ReelPrepareResult> = copyThrough(context, inputUri, onProgress)

    suspend fun prepareReelVideoCompact(
        context: Context,
        inputUri: android.net.Uri,
        onProgress: ((Float) -> Unit)? = null
    ): Result<ReelPrepareResult> = copyThrough(context, inputUri, onProgress)
}
