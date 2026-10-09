package com.example.data.media

import android.content.Context
import android.net.Uri
import android.util.Log
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

object FFmpegEngine {
    private const val TAG = "FFmpegEngine"

    private val encodeSemaphore = kotlinx.coroutines.sync.Semaphore(1)
    private const val ENCODE_THREADS = 2
    private const val MAX_INPUT_BYTES = 256L * 1024L * 1024L

    const val REEL_MAX_SHORT_EDGE = 480
    const val REEL_MAX_LONG_EDGE = 854
    const val REEL_MAX_FPS = 30

    private const val REEL_UPLOAD_SOFT_CEILING = 12L * 1024L * 1024L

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

    private fun fitTier(h: Int) =
        "scale=w='if(gt(iw,ih),-2,min($h,iw))':h='if(gt(iw,ih),$h,-2)',scale=trunc(iw/2)*2:trunc(ih/2)*2"

    private fun safInputPath(context: Context, uri: Uri): String {
        return try {
            FFmpegKitConfig.getSafParameter(context, uri, "r")?.takeIf { it.isNotBlank() } ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun escapePath(path: String?): String {
        if (path.isNullOrBlank()) throw IllegalArgumentException("Invalid media path (SAF null)")
        val sanitized = path.filter { c -> c.code >= 0x20 && c.code != 0x7F }
        return "\"${sanitized.replace("\"", "\\\"")}\""
    }

    private suspend fun executeCancellableFFmpeg(
        command: String,
        outputFile: File? = null,
        durationUs: Long = 0L,
        onProgress: ((Float) -> Unit)? = null
    ): com.arthenica.ffmpegkit.FFmpegSession = suspendCancellableCoroutine { cont ->
        var lastPct = -1
        val session = FFmpegKit.executeAsync(
            command,
            { s ->
                if (cont.isActive) cont.resume(s)
            },
            null,
            if (onProgress != null && durationUs > 0) {
                { stats ->
                    if (stats != null) {
                        val pct = (stats.time / durationUs.toDouble()).toFloat().coerceIn(0f, 1f)
                        val p = (pct * 100).toInt()
                        if (p != lastPct) {
                            lastPct = p
                            onProgress(pct)
                        }
                    }
                }
            } else null
        )

        cont.invokeOnCancellation {
            try {
                FFmpegKit.cancel(session.sessionId)
            } catch (_: Throwable) {
                FFmpegKit.cancel()
            }
            outputFile?.let { if (it.exists()) it.delete() }
        }
    }

    data class VideoProbe(
        val width: Int,
        val height: Int,
        val fps: Double?,
        val durationMs: Long,
        val sizeBytes: Long
    )

    suspend fun probeVideo(context: Context, inputUri: Uri): Result<VideoProbe> = withContext(Dispatchers.IO) {
        try {
            val inputPath = try { FFmpegKitConfig.getSafParameter(context, inputUri, "r") } catch (_: Exception) { null }
            if (inputPath.isNullOrBlank()) return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
            val sizeBytes = try {
                context.contentResolver.openFileDescriptor(inputUri, "r")?.use { it.statSize } ?: 0L
            } catch (_: Exception) { 0L }
            if (sizeBytes <= 0L) return@withContext Result.failure(Exception("Invalid media source"))
            val session = FFprobeKit.getMediaInformation(inputPath)
            val info = session.mediaInformation ?: return@withContext Result.failure(Exception("Cannot probe media"))
            val videoStream = info.streams?.find { it.type == "video" }
                ?: return@withContext Result.failure(Exception("No video stream"))
            val w = videoStream.width?.toInt() ?: 0
            val h = videoStream.height?.toInt() ?: 0
            if (w <= 0 || h <= 0) return@withContext Result.failure(Exception("Invalid video dimensions"))
            val durationMs = ((info.duration?.toDoubleOrNull() ?: 0.0) * 1000).toLong()
            if (durationMs > 180_000L) return@withContext Result.failure(Exception("Video too long (max 3min)"))
            Result.success(VideoProbe(w, h, getVideoFps(context, inputUri), durationMs, sizeBytes))
        } catch (e: Throwable) {
            Log.e(TAG, "probeVideo failed: ${e.message}", e)
            Result.failure(Exception("Probe failed: ${e.message}"))
        }
    }

    suspend fun prepareReelVideo(
        context: Context,
        inputUri: Uri,
        onProgress: ((Float) -> Unit)? = null,
        forceNormalize: Boolean = false
    ): Result<ReelPrepareResult> = withContext(Dispatchers.IO) {
        var outputFile: File? = null
        try {
            val inputPath = try { FFmpegKitConfig.getSafParameter(context, inputUri, "r") } catch (_: Exception) { null }
            if (inputPath.isNullOrBlank()) return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
            val srcFile = context.contentResolver.openFileDescriptor(inputUri, "r")?.use { fd ->
                return@use fd.statSize
            } ?: 0L
            if (srcFile <= 0L) return@withContext Result.failure(Exception("Invalid media source"))

            if (srcFile > MAX_INPUT_BYTES) return@withContext Result.failure(Exception("Video too large (max 256MB)"))

            val session = FFprobeKit.getMediaInformation(inputPath)
            val info = session.mediaInformation
            val videoStream = info?.streams?.find { it.type == "video" }
            val origWidth = videoStream?.width?.toInt() ?: 0
            val origHeight = videoStream?.height?.toInt() ?: 0
            val origFps = getVideoFps(context, inputUri)
            val durationMs = ((info?.duration?.toDoubleOrNull() ?: 0.0) * 1000).toLong()

            if (durationMs > 180_000L) return@withContext Result.failure(Exception("Video too long (max 3min)"))
            try {
                val usable = MediaStorage.getExportsDir(context).usableSpace
                if (usable in 1 until srcFile) {
                    return@withContext Result.failure(Exception("Not enough storage space"))
                }
            } catch (_: Exception) {}

            val withinSpec =
                origHeight <= REEL_MAX_SHORT_EDGE &&
                    origWidth <= REEL_MAX_LONG_EDGE &&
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

            val scaleArg = if (needsDownscale) "-vf \"${fitTier(REEL_MAX_SHORT_EDGE)}\" " else ""
            val fpsArg = if (targetFps > 0 && (origFps == null || origFps > REEL_MAX_FPS)) "-r $targetFps " else ""
            val crf = if (needsDownscale) 28 else 30
            val maxrate = if (needsDownscale) "1200k" else "1500k"
            val bufsize = if (needsDownscale) "2400k" else "3000k"

            val command = "-y -threads $ENCODE_THREADS -i ${escapePath(inputPath)} " +
                    "-c:v libx264 -preset veryfast -crf $crf " +
                    "-maxrate $maxrate -bufsize $bufsize " +
                    "-pix_fmt yuv420p -profile:v high -level 4.0 " +
                    "-tune fastdecode " +
                    "-g 60 -keyint_min 30 " +
                    "-map_metadata -1 " +
                    scaleArg +
                    fpsArg +
                    "-c:a aac -b:a 96k -ac 2 " +
                    "-movflags +faststart " +
                    escapePath(outputFile.absolutePath)

            Log.i(TAG, "Reel re-encode (${origWidth}x$origHeight ${origFps?.let { "%.1f".format(it) } ?: "?"}fps → ${if (needsDownscale) "${REEL_MAX_SHORT_EDGE}p" else "${origWidth}x$origHeight kept"} @ ${targetFps}fps, crf $crf, mode=${if (needsDownscale) "downscale" else "size-only"})")

            val durationUs = durationMs * 1000L
            encodeSemaphore.acquire()
            val done = try {
                executeCancellableFFmpeg(command, outputFile, durationUs, onProgress)
            } finally {
                encodeSemaphore.release()
            }

            if (ReturnCode.isSuccess(done.returnCode) && outputFile.exists() && outputFile.length() > 0L) {
                val sizeAfter = outputFile.length()
                Log.i(TAG, "Reel re-encoded successfully (${formatSize(srcFile)} → ${formatSize(sizeAfter)})")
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
            } else {
                outputFile?.let { if (it.exists()) it.delete() }
                val logs = done.logsAsString?.takeLast(300) ?: "unknown"
                Result.failure(Exception("FFmpeg reel re-encode failed. RC=${done.returnCode}\n$logs"))
            }
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "prepareReelVideo failed: ${e.message}", e)
            Result.failure(Exception("Reel preparation failed: ${e.message}"))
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

    suspend fun getVideoFps(context: Context, inputUri: android.net.Uri): Double? = withContext(Dispatchers.IO) {
        try {
            val inputPath = safInputPath(context, inputUri)
            val session = FFprobeKit.getMediaInformation(inputPath)
            val info = session.mediaInformation ?: return@withContext null
            val streams = info.streams ?: return@withContext null
            val videoStream = streams.find { it.type == "video" } ?: return@withContext null
            val frameRateStr = videoStream.getStringProperty("avg_frame_rate") ?: return@withContext null
            val parts = frameRateStr.split("/")
            if (parts.size == 2) {
                val num = parts[0].toDoubleOrNull() ?: return@withContext null
                val den = parts[1].toDoubleOrNull() ?: return@withContext null
                if (den > 0) num / den else null
            } else {
                frameRateStr.toDoubleOrNull()
            }
        } catch (e: Exception) {
            Log.e(TAG, "getVideoFps failed: ${e.message}", e)
            null
        }
    }

    private fun getTargetFps(originalFps: Double?): Int {
        if (originalFps == null) return 24
        return when {
            originalFps >= 55 -> 30
            originalFps >= 25 -> 24
            else -> originalFps.toInt().coerceIn(1, 24)
        }
    }

    suspend fun compressVideoForReel(
        context: Context,
        inputUri: android.net.Uri,
        targetQuality: String = "720p"
    ): Result<File> = withContext(Dispatchers.IO) {
        var outputFile: File? = null
        try {
            val inputPath = safInputPath(context, inputUri)

            val originalFps = getVideoFps(context, inputUri)
            val targetFps = getTargetFps(originalFps)

            val session = FFprobeKit.getMediaInformation(inputPath)
            val info = session.mediaInformation
            val videoStream = info?.streams?.find { it.type == "video" }
            val origWidth = videoStream?.width?.toInt() ?: 0
            val origHeight = videoStream?.height?.toInt() ?: 0

            val (scaleFilter, crf) = when (targetQuality) {
                "1080p" -> {
                    if (origHeight <= 1080)
                        Pair("scale=trunc(iw/2)*2:trunc(ih/2)*2", 22)
                    else
                        Pair(fitTier(1080), 22)
                }
                "480p" -> {
                    if (origHeight <= 480)
                        Pair("scale=trunc(iw/2)*2:trunc(ih/2)*2", 30)
                    else
                        Pair(fitTier(480), 30)
                }
                else -> {
                    if (origHeight > 0 && origHeight <= 720)
                        Pair("scale=trunc(iw/2)*2:trunc(ih/2)*2", 26)
                    else
                        Pair(fitTier(720), 26)
                }
            }

            outputFile = File(
                MediaStorage.getExportsDir(context),
                "reel_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.mp4"
            )

            val command = "-y -threads $ENCODE_THREADS -i ${escapePath(inputPath)} " +
                    "-c:v libx264 -preset veryfast -crf $crf " +
                    "-vf \"$scaleFilter\" " +
                    "-r $targetFps " +
                    "-c:a aac -b:a 128k " +
                    "-movflags +faststart " +
                    escapePath(outputFile.absolutePath)

            Log.i(TAG, "Reel compress: ${origWidth}x${origHeight} ${originalFps?.toInt()}fps → $targetQuality ${targetFps}fps | cmd: $command")

            val result = executeCancellableFFmpeg(command, outputFile)
            if (ReturnCode.isSuccess(result.returnCode) && (outputFile?.length() ?: 0L) > 0L) {
                Log.i(TAG, "Reel compressed → ${outputFile.absolutePath}")
                Result.success(outputFile)
            } else {
                outputFile?.let { if (it.exists()) it.delete() }
                val logs = result.logsAsString?.takeLast(300) ?: "unknown"
                val error = "FFmpeg reel compress failed. RC=${result.returnCode}\n$logs"
                Log.e(TAG, error)
                Result.failure(Exception(error))
            }
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "compressVideoForReel failed: ${e.message}", e)
            Result.failure(Exception("Reel compression failed: ${e.message}"))
        }
    }

    suspend fun compressVideoSmart(
        context: Context,
        inputUri: android.net.Uri,
        quality: String = "medium"
    ): Result<File> = withContext(Dispatchers.IO) {
        val crf = when (quality) {
            "high"   -> 20
            "low"    -> 36
            else     -> 28
        }
        var outputFile: File? = null
        try {
            val inputPath = safInputPath(context, inputUri)
            val originalFps = getVideoFps(context, inputUri)
            val targetFps = getTargetFps(originalFps)
            val fpsInfo = if (originalFps != null) " (${originalFps.toInt()}fps → ${targetFps}fps)" else ""
            outputFile = File(
                MediaStorage.getExportsDir(context),
                "compressed_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.mp4"
            )
            val command = "-y -threads $ENCODE_THREADS -i ${escapePath(inputPath)} -c:v libx264 -preset veryfast -crf $crf " +
                          "-r $targetFps -c:a aac -b:a 128k ${escapePath(outputFile.absolutePath)}"

            Log.i(TAG, "Compressing$fpsInfo: $command")
            val session = executeCancellableFFmpeg(command, outputFile)
            if (ReturnCode.isSuccess(session.returnCode) && (outputFile?.length() ?: 0L) > 0L) {
                Log.i(TAG, "Video compressed → ${outputFile.absolutePath}$fpsInfo")
                Result.success(outputFile)
            } else {
                outputFile?.let { if (it.exists()) it.delete() }
                val error = "FFmpeg compress failed. RC=${session.returnCode}"
                Log.e(TAG, error)
                Result.failure(Exception(error))
            }
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "compressVideoSmart failed: ${e.message}", e)
            Result.failure(Exception("Video compression failed: ${e.message}"))
        }
    }

    suspend fun compressVideo(
        context: Context,
        inputUri: android.net.Uri,
        quality: String = "medium"
    ): Result<File> = withContext(Dispatchers.IO) {
        val crf = when (quality) {
            "high"   -> 20
            "low"    -> 36
            else     -> 28
        }
        var outputFile: File? = null
        try {
            val inputPath = safInputPath(context, inputUri)
            outputFile = File(
                MediaStorage.getExportsDir(context),
                "compressed_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.mp4"
            )
            val command = "-y -threads $ENCODE_THREADS -i ${escapePath(inputPath)} -c:v libx264 -preset veryfast -crf $crf " +
                          "-c:a aac -b:a 128k ${escapePath(outputFile.absolutePath)}"

            val session = executeCancellableFFmpeg(command, outputFile)
            if (ReturnCode.isSuccess(session.returnCode) && (outputFile?.length() ?: 0L) > 0L) {
                Log.i(TAG, "Video compressed → ${outputFile.absolutePath}")
                Result.success(outputFile)
            } else {
                outputFile?.let { if (it.exists()) it.delete() }
                val error = "FFmpeg compress failed. RC=${session.returnCode}"
                Log.e(TAG, error)
                Result.failure(Exception(error))
            }
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "compressVideo failed: ${e.message}", e)
            Result.failure(Exception("Video compression failed: ${e.message}"))
        }
    }

    suspend fun compressVideoWithScale(
        context: Context,
        inputUri: android.net.Uri,
        qualityLabel: String = "720p"
    ): Result<File> = withContext(Dispatchers.IO) {
        val scaleFilter = when (qualityLabel) {
            "1080p" -> "scale=1920:1080:force_original_aspect_ratio=decrease,pad=1920:1080:(ow-iw)/2:(oh-ih)/2"
            "720p"  -> "scale=1280:720:force_original_aspect_ratio=decrease,pad=1280:720:(ow-iw)/2:(oh-ih)/2"
            "480p"  -> "scale=854:480:force_original_aspect_ratio=decrease,pad=854:480:(ow-iw)/2:(oh-ih)/2"
            else    -> "scale=1280:720:force_original_aspect_ratio=decrease,pad=1280:720:(ow-iw)/2:(oh-ih)/2"
        }
        val crf = when (qualityLabel) {
            "1080p" -> 22
            "720p"  -> 26
            "480p"  -> 30
            else    -> 26
        }
        var outputFile: File? = null
        try {
            val inputPath = safInputPath(context, inputUri)
            outputFile = File(
                MediaStorage.getExportsDir(context),
                "compressed_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.mp4"
            )
            val command = "-y -threads $ENCODE_THREADS -i ${escapePath(inputPath)} -c:v libx264 -preset veryfast -crf $crf -vf \"$scaleFilter\" " +
                          "-c:a aac -b:a 96k ${escapePath(outputFile.absolutePath)}"

            Log.i(TAG, "Compress with scale ($qualityLabel): $command")
            val session = executeCancellableFFmpeg(command, outputFile)
            if (ReturnCode.isSuccess(session.returnCode) && (outputFile?.length() ?: 0L) > 0L) {
                Log.i(TAG, "Video compressed → ${outputFile.absolutePath} ($qualityLabel)")
                Result.success(outputFile)
            } else {
                outputFile?.let { if (it.exists()) it.delete() }
                val error = "FFmpeg compress ($qualityLabel) failed. RC=${session.returnCode}"
                Log.e(TAG, error)
                Result.failure(Exception(error))
            }
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "compressVideoWithScale failed: ${e.message}", e)
            Result.failure(Exception("Video compression failed: ${e.message}"))
        }
    }

    suspend fun extractAudio(
        context: Context,
        inputUri: android.net.Uri
    ): Result<File> = withContext(Dispatchers.IO) {
        var outputFile: File? = null
        try {
            val inputPath = safInputPath(context, inputUri)
            outputFile = File(
                MediaStorage.getExportsDir(context),
                "audio_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.mp3"
            )
            val command = "-y -threads $ENCODE_THREADS -i ${escapePath(inputPath)} -vn -acodec libmp3lame -q:a 2 ${escapePath(outputFile.absolutePath)}"

            val session = executeCancellableFFmpeg(command, outputFile)
            if (ReturnCode.isSuccess(session.returnCode) && (outputFile?.length() ?: 0L) > 0L) {
                Log.i(TAG, "Audio extracted → ${outputFile.absolutePath}")
                Result.success(outputFile)
            } else {
                outputFile?.let { if (it.exists()) it.delete() }
                val error = "FFmpeg audio extract failed. RC=${session.returnCode}"
                Log.e(TAG, error)
                Result.failure(Exception(error))
            }
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "extractAudio failed: ${e.message}", e)
            Result.failure(Exception("Audio extraction failed: ${e.message}"))
        }
    }

    suspend fun generateThumbnail(
        context: Context,
        inputUri: android.net.Uri,
        timeSeconds: Float = 1f
    ): Result<File> = withContext(Dispatchers.IO) {
        var outputFile: File? = null
        try {
            val inputPath = safInputPath(context, inputUri)
            outputFile = File(
                MediaStorage.getThumbnailsDir(context),
                "thumb_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.jpg"
            )
            val command = "-y -threads $ENCODE_THREADS -i ${escapePath(inputPath)} -ss $timeSeconds -vframes 1 -q:v 2 ${escapePath(outputFile.absolutePath)}"

            val session = executeCancellableFFmpeg(command, outputFile)
            if (ReturnCode.isSuccess(session.returnCode) && (outputFile?.length() ?: 0L) > 0L) {
                Log.i(TAG, "Thumbnail generated → ${outputFile.absolutePath}")
                Result.success(outputFile)
            } else {
                outputFile?.let { if (it.exists()) it.delete() }
                val error = "FFmpeg thumbnail failed. RC=${session.returnCode}"
                Log.e(TAG, error)
                Result.failure(Exception(error))
            }
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "generateThumbnail failed: ${e.message}", e)
            Result.failure(Exception("Thumbnail generation failed: ${e.message}"))
        }
    }

    suspend fun generateThumbnailSmall(
        context: Context,
        inputUri: android.net.Uri,
        timeSeconds: Float = 1f
    ): Result<File> = withContext(Dispatchers.IO) {
        var outputFile: File? = null
        try {
            val inputPath = safInputPath(context, inputUri)
            outputFile = File(
                MediaStorage.getThumbnailsDir(context),
                "thumb_s_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.jpg"
            )
            val command = "-y -threads $ENCODE_THREADS -i ${escapePath(inputPath)} " +
                    "-ss $timeSeconds -vframes 1 " +
                    "-vf \"scale='min(480,iw)':-2,scale=trunc(iw/2)*2:trunc(ih/2)*2\" " +
                    "-q:v 5 -map_metadata -1 " +
                    escapePath(outputFile.absolutePath)

            val session = executeCancellableFFmpeg(command, outputFile)
            if (ReturnCode.isSuccess(session.returnCode) && (outputFile?.length() ?: 0L) > 0L) {
                Log.i(TAG, "Small thumbnail generated → ${outputFile.absolutePath} (${outputFile.length()}B)")
                Result.success(outputFile)
            } else {
                outputFile?.let { if (it.exists()) it.delete() }
                val error = "FFmpeg small thumbnail failed. RC=${session.returnCode}"
                Log.e(TAG, error)
                Result.failure(Exception(error))
            }
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "generateThumbnailSmall failed: ${e.message}", e)
            Result.failure(Exception("Small thumbnail failed: ${e.message}"))
        }
    }

    suspend fun prepareReelVideoCompact(
        context: Context,
        inputUri: android.net.Uri,
        onProgress: ((Float) -> Unit)? = null
    ): Result<ReelPrepareResult> = withContext(Dispatchers.IO) {
        var outputFile: File? = null
        try {
            val inputPath = safInputPath(context, inputUri)
            if (inputPath.isBlank()) return@withContext Result.failure(Exception("Cannot access media (permission denied)"))
            val srcSize = try {
                context.contentResolver.openFileDescriptor(inputUri, "r")?.use { it.statSize } ?: 0L
            } catch (_: Exception) { 0L }
            if (srcSize <= 0L) return@withContext Result.failure(Exception("Invalid media source"))

            val session = FFprobeKit.getMediaInformation(inputPath)
            val info = session.mediaInformation
            val videoStream = info?.streams?.find { it.type == "video" }
            val origWidth = videoStream?.width?.toInt() ?: 0
            val origHeight = videoStream?.height?.toInt() ?: 0
            val origFps = getVideoFps(context, inputUri)
            val durationMs = ((info?.duration?.toDoubleOrNull() ?: 0.0) * 1000).toLong()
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
            val command = "-y -threads $ENCODE_THREADS -i ${escapePath(inputPath)} " +
                    "-c:v libx264 -preset veryfast -crf 30 " +
                    "-maxrate 900k -bufsize 1800k " +
                    "-pix_fmt yuv420p -profile:v high -level 3.1 " +
                    "-tune fastdecode " +
                    "-g 48 -keyint_min 24 " +
                    "-map_metadata -1 " +
                    "-vf \"${fitTier(480)}\" " +
                    "-r $targetFps " +
                    "-c:a aac -b:a 64k -ac 1 " +
                    "-movflags +faststart " +
                    escapePath(outputFile.absolutePath)

            Log.i(TAG, "Reel COMPACT re-encode (${origWidth}x$origHeight → 480p/CRF30/mono): $command")
            val durationUs = durationMs * 1000L
            encodeSemaphore.acquire()
            val done = try {
                executeCancellableFFmpeg(command, outputFile, durationUs, onProgress)
            } finally {
                encodeSemaphore.release()
            }
            if (ReturnCode.isSuccess(done.returnCode) && outputFile.exists() && outputFile.length() > 0L) {
                val sizeAfter = outputFile.length()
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
            } else {
                outputFile?.let { if (it.exists()) it.delete() }
                val logs = done.logsAsString?.takeLast(300) ?: "unknown"
                Result.failure(Exception("FFmpeg compact re-encode failed. RC=${done.returnCode}\n$logs"))
            }
        } catch (e: Throwable) {
            outputFile?.let { if (it.exists()) it.delete() }
            Log.e(TAG, "prepareReelVideoCompact failed: ${e.message}", e)
            Result.failure(Exception("Compact compression failed: ${e.message}"))
        }
    }

    suspend fun getMediaInfo(
        context: Context,
        inputUri: android.net.Uri
    ): MediaInfo? = withContext(Dispatchers.IO) {
        try {
            val inputPath = safInputPath(context, inputUri)
            val session = FFprobeKit.getMediaInformation(inputPath)
            val info = session.mediaInformation ?: return@withContext null
            MediaInfo(
                durationMs = ((info.duration?.toDoubleOrNull() ?: 0.0) * 1000).toLong(),
                bitrate = info.bitrate?.toLongOrNull() ?: 0L,
                format = info.format ?: "unknown"
            )
        } catch (e: Exception) {
            Log.e(TAG, "getMediaInfo exception: ${e.message}", e)
            null
        }
    }

    data class MediaInfo(
        val durationMs: Long,
        val bitrate: Long,
        val format: String
    )
}
