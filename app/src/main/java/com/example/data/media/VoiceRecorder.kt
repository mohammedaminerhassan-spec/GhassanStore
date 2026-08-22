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
        if (_isRecording.value) return outputFile
        outputFile = File(context.cacheDir, "voice_${System.currentTimeMillis()}.mp3")
        var newRecorder: MediaRecorder? = null
        return try {
            newRecorder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            newRecorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setOutputFile(outputFile!!.absolutePath)
                prepare()
                start()
            }
            recorder = newRecorder
            _isRecording.value = true
            outputFile
        } catch (e: Exception) {
            Log.e("VoiceRecorder", "Start recording failed: ${e.message}")
            // Never leak a half-initialised recorder.
            try { newRecorder?.release() } catch (_: Exception) {}
            recorder = null
            null
        }
    }

    fun stopRecording(): File? {
        val current = recorder
        recorder = null
        if (current != null) {
            try {
                current.stop()
            } catch (e: Exception) {
                // Recording shorter than the minimum duration throws — still release.
                Log.e("VoiceRecorder", "Stop recording failed: ${e.message}")
                outputFile?.delete()
                outputFile = null
            } finally {
                try { current.release() } catch (_: Exception) {}
            }
        }
        _isRecording.value = false
        return outputFile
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
                    onComplete()
                }
                setOnErrorListener { _, _, _ -> _isPlaying.value = false; true }
                prepareAsync()
            }
        } catch (e: Exception) {
            Log.e("VoiceRecorder", "Play failed: ${e.message}")
            try { player?.release() } catch (_: Exception) {}
            player = null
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
                    onComplete()
                }
                setOnErrorListener { _, _, _ -> _isPlaying.value = false; true }
                prepareAsync()
            }
        } catch (e: Exception) {
            Log.e("VoiceRecorder", "Play URI failed: ${e.message}")
            try { player?.release() } catch (_: Exception) {}
            player = null
        }
    }

    fun stopPlaying() {
        val current = player
        player = null
        try {
            current?.stop()
        } catch (_: Exception) {}
        try {
            current?.release()
        } catch (_: Exception) {}
        _isPlaying.value = false
    }

    fun release() {
        stopRecording()
        stopPlaying()
    }
}
