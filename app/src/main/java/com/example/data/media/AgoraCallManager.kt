package com.example.data.media
import android.content.Context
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
class AgoraCallManager(
    context: Context,
    private val appId: String,
    private val channel: String,
    private val token: String,
    private val uid: Int = 0,
    private val isVideo: Boolean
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
    fun scheduleTokenRenewal(expiresInSeconds: Int) {
        renewalJob?.cancel()
        if (expiresInSeconds <= 0) return
        val waitMs = (expiresInSeconds - 300).coerceAtLeast(60) * 1000L
        renewalJob = renewalScope.launch {
            delay(waitMs)
            renewTokenNow()
            // Re-arm lazily: the handler covers the next expiry if this
            // one-shot ever drifts from the server-side TTL.
        }
    }
    suspend fun renewTokenNow() {
        val refresher = tokenRefresher ?: run {
            android.util.Log.w("AgoraCallManager", "token expiring but no tokenRefresher wired; media will drop at expiry")
            return
        }
        val fresh = try {
            refresher(channel)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("AgoraCallManager", "token refresh fetch failed: ${e.message}")
            return
        }
        if (fresh.isNullOrBlank()) return
        val err = try { engine?.renewToken(fresh) } catch (e: Exception) { -1 }
        if (err != null && err != 0) {
            android.util.Log.w("AgoraCallManager", "renewToken failed err=$err")
        }
    }

    companion object {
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
        active = this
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
        }
        engine?.setEnableSpeakerphone(true)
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
        renewalJob?.cancel()
        renewalJob = null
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
