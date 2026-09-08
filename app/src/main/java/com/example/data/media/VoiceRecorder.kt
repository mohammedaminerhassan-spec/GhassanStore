package com.example.data.media

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var outputFile: File? = null

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _amplitude = MutableStateFlow(0)
    val amplitude: StateFlow<Int> = _amplitude.asStateFlow()

    private val _duration = MutableStateFlow(0)
    val duration: StateFlow<Int> = _duration.asStateFlow()

    fun startRecording(): File? {
        val destFile = File(context.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
        outputFile = destFile
        val destPath = destFile.absolutePath
        return try {
            recorder = MediaRecorder().apply {
                // VOICE_RECOGNITION → khafd dagig + noise suppression s7i7, b7al WhatsApp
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
            outputFile
        } catch (e: Exception) {
            Log.e("VoiceRecorder", "Start recording failed: ${e.message}")
            // fallback l MIC 3adi
            try {
                recorder = MediaRecorder().apply {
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
                outputFile
            } catch (_: Exception) { null }
        }
    }

    fun stopRecording(): File? {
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
            // Root-cause fix: a failed stop() (e.g. too-short recording) left
            // _isRecording=true forever and leaked the recorder. Always reset.
            try { recorder?.release() } catch (_: Exception) {}
            recorder = null
            outputFile = null
            _isRecording.value = false
            null
        }
    }

    fun startPlaying(filePath: String, onComplete: () -> Unit = {}) {
        stopPlaying()
        try {
            player = MediaPlayer().apply {
                setDataSource(filePath)
                setOnPreparedListener {
                    start()
                    _isPlaying.value = true
                    _duration.value = duration / 1000
                }
                setOnCompletionListener {
                    _isPlaying.value = false
                    // Root-cause fix: MediaPlayer was never released on natural
                    // completion — every played message leaked a player.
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
        } catch (e: Exception) {
            Log.e("VoiceRecorder", "Play failed: ${e.message}")
        }
    }

    fun startPlayingUri(uri: Uri, onComplete: () -> Unit = {}) {
        stopPlaying()
        try {
            player = MediaPlayer().apply {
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
        } catch (e: Exception) {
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
        stopRecording()
        stopPlaying()
    }
}
