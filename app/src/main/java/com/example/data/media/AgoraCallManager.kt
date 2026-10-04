package com.example.data.media

import android.content.Context
import android.view.SurfaceView
import io.agora.rtc2.ChannelMediaOptions
import io.agora.rtc2.Constants
import io.agora.rtc2.IRtcEngineEventHandler
import io.agora.rtc2.RtcEngine
import io.agora.rtc2.RtcEngineConfig
import io.agora.rtc2.video.VideoCanvas
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

    fun join() {
        if (appId.isBlank()) {
            listener?.onError(Constants.ERR_INVALID_APP_ID)
            return
        }
        val handler = object : IRtcEngineEventHandler() {
            override fun onJoinChannelSuccess(channel: String, uid: Int, elapsed: Int) {
                listener?.onJoined()
            }

            override fun onUserJoined(uid: Int, elapsed: Int) {
                listener?.onRemoteUserJoined(uid)
            }

            override fun onUserOffline(uid: Int, reason: Int) {
                listener?.onRemoteUserOffline(uid)
            }

            override fun onError(err: Int) {
                listener?.onError(err)
            }
        }

        engine = try {
            val config = RtcEngineConfig().apply {
                mContext = appContext
                mAppId = appId
                mEventHandler = handler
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
        // P0 FIX: RtcEngine.destroy() is static synchronous — never block UI.
        // Capture engine ref, destroy on IO thread.
        val eng = engine
        engine = null
        try {
            eng?.stopPreview()
            eng?.leaveChannel()
        } catch (_: Exception) {}
        try {
            CoroutineScope(Dispatchers.IO).launch {
                try { RtcEngine.destroy() } catch (_: Exception) {}
            }
        } catch (_: Exception) {
            try { RtcEngine.destroy() } catch (_: Exception) {}
        }
    }
}
