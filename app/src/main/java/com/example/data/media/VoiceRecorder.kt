package com.example.data.media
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
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var outputFile: File? = null
    private val tickerScope = kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tickerJob: Job? = null
    private fun startTicker() {
        tickerJob?.cancel()
        _duration.value = 0
        tickerJob = tickerScope.launch {
            val startedAt = System.currentTimeMillis()
            while (isActive) {
                delay(250)
                _duration.value = ((System.currentTimeMillis() - startedAt) / 1000L).toInt()
                // Live amplitude (was declared but never written — the ticker
                // only updated duration, so `amplitude` was permanently 0).
                _amplitude.value = try { recorder?.maxAmplitude ?: 0 } catch (_: Exception) { 0 }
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
    fun startRecording(): File? {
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
            try { recorder?.reset(); recorder?.release() } catch (_: Exception) {}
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
                try { recorder?.reset(); recorder?.release() } catch (_: Exception) {}
                recorder = null
                null
            }
        }
    }
    fun stopRecording(): File? {
        stopTicker()
        return try {
            recorder?.apply {
                stop()
                release()
            }
            recorder = null
            _isRecording.value = false
            outputFile?.also { outputFile = null }
        } catch (e: Exception) {
            Log.e("VoiceRecorder", "Stop recording failed: ${e.message}")
            try { recorder?.release() } catch (_: Exception) {}
            recorder = null
            try { outputFile?.delete() } catch (_: Exception) {}
            outputFile = null
            _isRecording.value = false
            null
        }
    }
    fun startPlaying(filePath: String, onComplete: () -> Unit = {}) {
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
    fun startPlayingUri(uri: Uri, onComplete: () -> Unit = {}) {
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
    fun stopPlaying() {
        try {
            player?.stop()
            player?.release()
        } catch (_: Exception) {}
        player = null
        _isPlaying.value = false
    }
    fun release() {
        // An abandoned recording would otherwise stay in cacheDir forever.
        try { stopRecording()?.delete() } catch (_: Exception) {}
        stopPlaying()
        stopTicker()
        // Cancel the whole scope: a cancelled child job alone left the scope
        // alive and every later startTicker() ran in a cancelled scope.
        tickerScope.cancel()
    }
}
