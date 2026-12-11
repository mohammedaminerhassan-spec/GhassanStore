package com.example.data.media
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.view.SurfaceView
import io.agora.rtc2.ChannelMediaOptions
import io.agora.rtc2.Constants
import io.agora.rtc2.IRtcEngineEventHandler
import io.agora.rtc2.RtcEngine
import io.agora.rtc2.RtcEngineConfig
import io.agora.rtc2.video.VideoCanvas
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
class AgoraCallManager(
    context: Context,
    private val appId: String,
    private val channel: String,
    private val token: String,
    private val uid: Int = 0,
    private val isVideo: Boolean,
    // M-5: speakerphone is now a caller decision instead of unconditional
    // true (which blasted voice calls through the loudspeaker). Default
    // preserves the old video-call behaviour; J screens can pass false
    // for voice. Trailing defaulted param: existing constructions compile.
    private val speakerphoneEnabled: Boolean = isVideo
) {
    interface Listener {
        fun onJoined()
        fun onRemoteUserJoined(uid: Int)
        fun onRemoteUserOffline(uid: Int)
        fun onError(code: Int)
    }
    private val appContext = context.applicationContext
    private var engine: RtcEngine? = null
    var listener: Listener? = null
    // M8: token renewal. The backend token lives 3600s; without renewal a
    // call past 1h silently loses media. The call screen wires this to
    // CallRepository.fetchAgoraToken(channel)?.token (UI shard one-liner)
    // and may call scheduleTokenRenewal(expires_in) right after join().
    // The onTokenPrivilegeWillExpire handler below is the safety net when
    // no proactive schedule was armed.
    var tokenRefresher: (suspend (String) -> String?)? = null
    private val renewalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var renewalJob: Job? = null
    private val renewInProgress = java.util.concurrent.atomic.AtomicBoolean(false)
    private val audioManager: AudioManager? =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        android.util.Log.i("AgoraCallManager", "audio focus change=$change")
    }
    fun scheduleTokenRenewal(expiresInSeconds: Int) {
        renewalJob?.cancel()
        if (expiresInSeconds <= 0) return
        val waitMs = (expiresInSeconds - 300).coerceAtLeast(60) * 1000L
        renewalJob = renewalScope.launch {
            delay(waitMs)
            // renewTokenNow re-arms scheduleTokenRenewal on success (M-6);
            // the SDK handler remains the safety net if it ever drifts.
            renewTokenNow()
        }
    }
    suspend fun renewTokenNow() {
        // M-6: single-flight (proactive schedule and the SDK handler can
        // fire together), 3 attempts with 1s/2s backoff, and re-arm the
        // proactive schedule after a successful renewal so the *next*
        // expiry is covered proactively instead of depending solely on
        // onTokenPrivilegeWillExpire. J screens wire tokenRefresher to
        // CallRepository.fetchAgoraToken(channel)?.token (unchanged).
        if (!renewInProgress.compareAndSet(false, true)) return
        try {
            val refresher = tokenRefresher ?: run {
                android.util.Log.w("AgoraCallManager", "token expiring but no tokenRefresher wired; media will drop at expiry")
                return
            }
            var fresh: String? = null
            for (attempt in 0 until 3) {
                fresh = try {
                    refresher(channel)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("AgoraCallManager", "token refresh attempt=$attempt failed: ${e.message}")
                    null
                }
                if (!fresh.isNullOrBlank()) break
                if (attempt < 2) delay((1L shl attempt) * 1000L)
            }
            if (fresh.isNullOrBlank()) {
                android.util.Log.w("AgoraCallManager", "token refresh exhausted retries; media may drop at expiry")
                return
            }
            val err = try { engine?.renewToken(fresh) } catch (e: Exception) { -1 }
            if (err == null || err == 0) {
                // Re-arm for the next backend TTL (3600s per backend token).
                scheduleTokenRenewal(TOKEN_TTL_SECONDS)
            } else {
                android.util.Log.w("AgoraCallManager", "renewToken failed err=$err")
            }
        } finally {
            renewInProgress.set(false)
        }
    }

    // M-6: call audio focus. MODE_IN_COMMUNICATION is set by Agora itself;
    // we additionally claim transient focus so notifications/other audio
    // duck out of the call instead of talking over it. Best-effort: a
    // denied request still joins (logged), it must not block the call.
    private fun requestCallAudioFocus() {
        val manager = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(audioFocusChangeListener)
                    .build()
                audioFocusRequest = request
                val result = manager.requestAudioFocus(request)
                android.util.Log.i("AgoraCallManager", "requestAudioFocus result=$result")
            } else {
                @Suppress("DEPRECATION")
                val result = manager.requestAudioFocus(
                    audioFocusChangeListener,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                )
                android.util.Log.i("AgoraCallManager", "requestAudioFocus(legacy) result=$result")
            }
        } catch (e: Exception) {
            android.util.Log.w("AgoraCallManager", "requestAudioFocus failed: ${e.message}")
        }
    }

    private fun abandonCallAudioFocus() {
        val manager = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { manager.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(audioFocusChangeListener)
            }
        } catch (e: Exception) {
            android.util.Log.w("AgoraCallManager", "abandonAudioFocus failed: ${e.message}")
        }
    }

    companion object {
        const val TOKEN_TTL_SECONDS = 3600
        // RtcEngine.create() is a process-wide singleton: the FIRST config's
        // event handler wins and later handlers are ignored. Register ONE
        // stable handler that always dispatches to the currently active
        // call's listener instead of a fresh handler per manager that the
        // engine silently discards (later calls' callbacks used to go to the
        // first, already-disposed screen).
        @Volatile private var active: AgoraCallManager? = null
        private val sharedHandler = object : IRtcEngineEventHandler() {
            override fun onJoinChannelSuccess(channel: String, uid: Int, elapsed: Int) {
                active?.listener?.onJoined()
            }
            override fun onUserJoined(uid: Int, elapsed: Int) {
                active?.listener?.onRemoteUserJoined(uid)
            }
            override fun onUserOffline(uid: Int, reason: Int) {
                active?.listener?.onRemoteUserOffline(uid)
            }
            override fun onError(err: Int) {
                active?.listener?.onError(err)
            }
            override fun onTokenPrivilegeWillExpire(token: String) {
                val mgr = active ?: return
                mgr.renewalScope.launch {
                    try { mgr.renewTokenNow() } catch (_: CancellationException) { } catch (_: Exception) { }
                }
            }
        }
    }

    fun join() {
        if (appId.isBlank()) {
            listener?.onError(Constants.ERR_INVALID_APP_ID)
            return
        }
        engine = try {
            val config = RtcEngineConfig().apply {
                mContext = appContext
                mAppId = appId
                mEventHandler = sharedHandler
            }
            RtcEngine.create(config)
        } catch (e: Exception) {
            listener?.onError(Constants.ERR_INVALID_APP_ID)
            null
        } ?: return
        // M-5: only become the shared-handler's active manager once engine
        // creation actually succeeded; a failed create must not steal
        // callbacks from a still-live previous call.
        active = this
        requestCallAudioFocus()
        engine?.enableAudio()
        if (isVideo) {
            engine?.enableVideo()
            engine?.setVideoEncoderConfiguration(
                io.agora.rtc2.video.VideoEncoderConfiguration(
                    640, 360,
                    io.agora.rtc2.video.VideoEncoderConfiguration.FRAME_RATE.FRAME_RATE_FPS_15,
                    800,
                    io.agora.rtc2.video.VideoEncoderConfiguration.ORIENTATION_MODE.ORIENTATION_MODE_ADAPTIVE
                )
            )
        } else {
            // M-5: explicit disable so a voice call reusing the process
            // singleton after a video call doesn't keep publishing camera.
            engine?.disableVideo()
        }
        engine?.setEnableSpeakerphone(speakerphoneEnabled)
        engine?.setClientRole(Constants.CLIENT_ROLE_BROADCASTER)
        val options = ChannelMediaOptions().apply {
            clientRoleType = Constants.CLIENT_ROLE_BROADCASTER
            channelProfile = Constants.CHANNEL_PROFILE_COMMUNICATION
            publishMicrophoneTrack = true
            publishCameraTrack = isVideo
            autoSubscribeAudio = true
            autoSubscribeVideo = true
        }
        engine?.joinChannel(token, channel, uid, options)
    }
    fun setupLocalVideo(view: SurfaceView) {
        engine?.setupLocalVideo(VideoCanvas(view, VideoCanvas.RENDER_MODE_HIDDEN, uid))
        engine?.startPreview()
    }
    fun setupRemoteVideo(uid: Int, view: SurfaceView) {
        engine?.setupRemoteVideo(VideoCanvas(view, VideoCanvas.RENDER_MODE_FIT, uid))
    }
    fun setMuted(muted: Boolean) {
        engine?.muteLocalAudioStream(muted)
    }
    fun setCameraEnabled(enabled: Boolean) {
        engine?.muteLocalVideoStream(!enabled)
    }
    fun setSpeakerphone(enabled: Boolean) {
        engine?.setEnableSpeakerphone(enabled)
    }
    fun flipCamera() {
        engine?.switchCamera()
    }
    fun leave() {
        // M-4: cancel the whole renewal scope (not just the current job —
        // a job cancelled mid-delay could still be re-armed by the SDK
        // handler) and detach listener/refresher first so late engine
        // callbacks cannot dispatch into the dead screen.
        renewalJob?.cancel()
        renewalJob = null
        renewalScope.cancel()
        renewInProgress.set(false)
        listener = null
        tokenRefresher = null
        abandonCallAudioFocus()
        if (active === this) active = null
        val eng = engine
        engine = null
        if (eng == null) return
        try {
            eng.stopPreview()
            eng.leaveChannel()
        } catch (_: Exception) {
        }
        // Do NOT call RtcEngine.destroy() here. It is a process-wide singleton
        // and, during a voice<->video handoff, the new screen may already have
        // joined: destroying it killed the new call. The engine is created once
        // and reused for the lifetime of the process (the Agora-recommended
        // pattern); leaving the channel is what stops media.
    }
}
