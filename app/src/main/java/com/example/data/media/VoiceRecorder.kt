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
class VoiceRecorder(
    context: Context,
    // M-18: hard cap enforced by the ticker (a forgotten press-and-hold
    // recording otherwise runs until storage/disk guards stop it).
    private val maxDurationSeconds: Int = 120
) {
    // M-18: never retain an Activity context for the recorder's lifetime
    // (ChatScreen creates this in composition with the activity context).
    private val context: Context = context.applicationContext
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var outputFile: File? = null
    private var tickerScope = kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tickerJob: Job? = null
    // M-18: release() cancels the scope; recreate lazily so a recorder
    // instance reused after release() (or after stopTicker races) does
    // not launch its ticker into a dead scope.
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
                // Live amplitude (was declared but never written — the ticker
                // only updated duration, so `amplitude` was permanently 0).
                _amplitude.value = try { recorder?.maxAmplitude ?: 0 } catch (_: Exception) { 0 }
                // M-18: enforce the cap here — the only periodic hook.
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
    fun startRecording(): File? {
        // M-18: stop any active recording first instead of overwriting
        // `recorder` and leaking the previous MediaRecorder/native sink.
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
            // M-17: separate tries — a throwing reset() must not skip release().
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
                null
            }
        }
    }
    fun stopRecording(): File? {
        stopTicker()
        // M-17: stop() and release() each in their own try — stop() throws
        // for a too-short recording, and the old combined try caught that
        // only via the outer catch (release then ran, but a throwing
        // release inside apply{stop();release()} could mask state). Now
        // release always runs, independently.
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
        // M-17: separate tries — stop() throws when the player is in an
        // error/prepared state, which previously skipped release() and
        // leaked the native player.
        val p = player
        player = null
        if (p != null) {
            try { p.stop() } catch (_: Exception) {}
            try { p.release() } catch (_: Exception) {}
        }
        _isPlaying.value = false
    }
    fun release() {
        // An abandoned recording would otherwise stay in cacheDir forever.
        try { stopRecording()?.delete() } catch (_: Exception) {}
        stopPlaying()
        stopTicker()
        // Cancel the whole scope. M-18: activeTickerScope() recreates it
        // lazily on the next startTicker(), so reuse after release() works.
        tickerScope.cancel()
    }
}
