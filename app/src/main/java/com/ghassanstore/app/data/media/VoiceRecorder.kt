package com.ghassanstore.app.data.media
import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
class VoiceRecorder(
    context: Context,
    private val maxDurationSeconds: Int = 120
) {
    private val context: Context = context.applicationContext
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var outputFile: File? = null
    private var tickerScope = kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tickerJob: Job? = null
    private fun activeTickerScope(): kotlinx.coroutines.CoroutineScope {
        val job = tickerScope.coroutineContext[Job]
        if (job == null || job.isCancelled || !job.isActive) {
            tickerScope = kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.Default)
        }
        return tickerScope
    }
    private fun startTicker() {
        tickerJob?.cancel()
        _duration.value = 0
        tickerJob = activeTickerScope().launch {
            val startedAt = System.currentTimeMillis()
            while (isActive) {
                delay(250)
                val elapsedSec = ((System.currentTimeMillis() - startedAt) / 1000L).toInt()
                _duration.value = elapsedSec
                _amplitude.value = try { recorder?.maxAmplitude ?: 0 } catch (_: Exception) { 0 }
                if (elapsedSec >= maxDurationSeconds) {
                    Log.w("VoiceRecorder", "max duration ${maxDurationSeconds}s reached, stopping")
                    stopRecording()
                    break
                }
            }
        }
    }
    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()
    private val _amplitude = MutableStateFlow(0)
    val amplitude: StateFlow<Int> = _amplitude.asStateFlow()
    private val _duration = MutableStateFlow(0)
    val duration: StateFlow<Int> = _duration.asStateFlow()
    private fun newRecorder(): MediaRecorder {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
    }
    @Synchronized fun startRecording(): File? {
        if (_isRecording.value) {
            try { stopRecording()?.delete() } catch (_: Exception) {}
        }
        stopPlaying()
        val destFile = File(context.cacheDir, "voice_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.m4a")
        outputFile = destFile
        val destPath = destFile.absolutePath
        return try {
            recorder = newRecorder().apply {
                setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(128000)
                setAudioChannels(1)
                setOutputFile(destPath)
                prepare()
                start()
            }
            _isRecording.value = true
            startTicker()
            outputFile
        } catch (e: Exception) {
            Log.e("VoiceRecorder", "Start recording failed: ${e.message}")
            try { recorder?.reset() } catch (_: Exception) {}
            try { recorder?.release() } catch (_: Exception) {}
            recorder = null
            try {
                recorder = newRecorder().apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(44100)
                    setAudioEncodingBitRate(96000)
                    setOutputFile(destPath)
                    prepare()
                    start()
                }
                _isRecording.value = true
                startTicker()
                outputFile
            } catch (_: Exception) {
                try { recorder?.reset() } catch (_: Exception) {}
                try { recorder?.release() } catch (_: Exception) {}
                recorder = null
                try { outputFile?.delete() } catch (_: Exception) {}
                outputFile = null
                null
            }
        }
    }
    @Synchronized fun stopRecording(): File? {
        stopTicker()
        val rec = recorder
        recorder = null
        var stoppedOk = true
        if (rec != null) {
            try { rec.stop() } catch (e: Exception) {
                stoppedOk = false
                Log.e("VoiceRecorder", "Stop failed: ${e.message}")
            }
            try { rec.release() } catch (_: Exception) {}
        }
        _isRecording.value = false
        return if (stoppedOk) {
            outputFile?.also { outputFile = null }
        } else {
            try { outputFile?.delete() } catch (_: Exception) {}
            outputFile = null
            null
        }
    }
    @Synchronized fun startPlaying(filePath: String, onComplete: () -> Unit = {}) {
        stopPlaying()
        var created: MediaPlayer? = null
        try {
            created = MediaPlayer().apply {
                setDataSource(filePath)
                setOnPreparedListener {
                    start()
                    _isPlaying.value = true
                    _duration.value = duration / 1000
                }
                setOnCompletionListener {
                    _isPlaying.value = false
                    try { release() } catch (_: Exception) {}
                    player = null
                    onComplete()
                }
                setOnErrorListener { _, _, _ ->
                    _isPlaying.value = false
                    try { release() } catch (_: Exception) {}
                    player = null
                    true
                }
                prepareAsync()
            }
            player = created
        } catch (e: Exception) {
            try { created?.release() } catch (_: Exception) {}
            player = null
            Log.e("VoiceRecorder", "Play failed: ${e.message}")
        }
    }
    @Synchronized fun startPlayingUri(uri: Uri, onComplete: () -> Unit = {}) {
        stopPlaying()
        var created: MediaPlayer? = null
        try {
            created = MediaPlayer().apply {
                setDataSource(context, uri)
                setOnPreparedListener {
                    start()
                    _isPlaying.value = true
                    _duration.value = duration / 1000
                }
                setOnCompletionListener {
                    _isPlaying.value = false
                    try { release() } catch (_: Exception) {}
                    player = null
                    onComplete()
                }
                setOnErrorListener { _, _, _ ->
                    _isPlaying.value = false
                    try { release() } catch (_: Exception) {}
                    player = null
                    true
                }
                prepareAsync()
            }
            player = created
        } catch (e: Exception) {
            try { created?.release() } catch (_: Exception) {}
            player = null
            Log.e("VoiceRecorder", "Play URI failed: ${e.message}")
        }
    }
    @Synchronized fun stopPlaying() {
        val p = player
        player = null
        if (p != null) {
            try { p.stop() } catch (_: Exception) {}
            try { p.release() } catch (_: Exception) {}
        }
        _isPlaying.value = false
    }
    @Synchronized fun release() {
        try { stopRecording()?.delete() } catch (_: Exception) {}
        stopPlaying()
        stopTicker()
        tickerScope.cancel()
    }
}
