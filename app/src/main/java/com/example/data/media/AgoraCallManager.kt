package com.example.data.media

import android.content.Context
import android.view.SurfaceView
import io.agora.rtc2.ChannelMediaOptions
import io.agora.rtc2.Constants
import io.agora.rtc2.IRtcEngineEventHandler
import io.agora.rtc2.RtcEngine
import io.agora.rtc2.RtcEngineConfig
import io.agora.rtc2.video.VideoCanvas

// ─────────────────────────────────────────────────────────────────────────
// Agora RTC engine wrapper (SDK 4.x, io.agora.rtc2).
// App ID comes from the backend token response; the token is fetched
// per call from /api/v1/agora/token so the App Certificate never ships
// in the app.
// ─────────────────────────────────────────────────────────────────────────
class AgoraCallManager(
    context: Context,
    private val appId: String,
    private val channel: String,
    private val token: String,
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
        } catch (e: UnsatisfiedLinkError) {
            // Native .so load failure throws an Error, not an Exception — must be
            // caught separately or it crashes the whole process.
            android.util.Log.e("AgoraCallManager", "Native RTC library failed to load", e)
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
        engine?.joinChannel(token, channel, 0, options)
    }

    fun setupLocalVideo(view: SurfaceView) {
        engine?.setupLocalVideo(VideoCanvas(view, VideoCanvas.RENDER_MODE_HIDDEN, 0))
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
        try {
            engine?.stopPreview()
            engine?.leaveChannel()
        } catch (_: Exception) {}
        try {
            RtcEngine.destroy()
        } catch (_: Exception) {}
        engine = null
    }
}
