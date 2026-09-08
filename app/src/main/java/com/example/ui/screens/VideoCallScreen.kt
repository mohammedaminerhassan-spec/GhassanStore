package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.view.SurfaceView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.core.localization.AppLanguage
import com.example.data.calls.CallRepository
import com.example.data.calls.CallSessionManager
import com.example.data.calls.CallSessionManager.CallSignalEvent
import com.example.data.media.AgoraCallManager
import com.example.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

import androidx.lifecycle.compose.collectAsStateWithLifecycle
// ═══════════════════════════════════════════════════════════════
//  VIDEO CALL SCREEN — Premium Glass UI + Agora RTC
// ═══════════════════════════════════════════════════════════════

@Composable
fun VideoCallScreen(
    callerName: String,
    callerInitial: String,
    userId: String,
    lang: AppLanguage,
    onEndCall: () -> Unit,
    onBack: () -> Unit,
    onSwitchToVoice: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isMuted by remember { mutableStateOf(false) }
    var isCameraOn by remember { mutableStateOf(true) }
    var isSpeakerOn by remember { mutableStateOf(true) }
    var callDuration by remember { mutableIntStateOf(0) }
    var isCallConnected by remember { mutableStateOf(false) }
    var showControls by remember { mutableStateOf(true) }
    var finished by remember { mutableStateOf(false) }
    var permissionReady by remember { mutableStateOf(false) }
    var agoraManager by remember { mutableStateOf<AgoraCallManager?>(null) }
    var remoteUid by remember { mutableStateOf<Int?>(null) }
    var localSurface by remember { mutableStateOf<SurfaceView?>(null) }

    val session by CallSessionManager.session.collectAsStateWithLifecycle()

    fun endCallLocally(notifyBackend: Boolean, showToast: String? = null) {
        if (finished) return
        finished = true
        if (showToast != null) {
            Toast.makeText(context, showToast, Toast.LENGTH_SHORT).show()
        }
        val callId = session?.callId
        if (notifyBackend && callId != null && callId > 0) {
            scope.launch { CallRepository.endCall(callId) }
        }
        agoraManager?.leave()
        CallSessionManager.clear()
        dismissCallNotification(context, callId)
        onEndCall()
    }

    fun startJoin() {
        val s = session ?: return
        scope.launch {
            val tokenInfo = CallRepository.fetchAgoraToken(s.channel)
            if (tokenInfo == null || tokenInfo.token.isBlank() || tokenInfo.app_id.isBlank()) {
                endCallLocally(true, "تعذر الاتصال بخادم المكالمات")
                return@launch
            }
            val manager = AgoraCallManager(context, tokenInfo.app_id, s.channel, tokenInfo.token, tokenInfo.uid.toInt(), isVideo = true)
            manager.listener = object : AgoraCallManager.Listener {
                override fun onJoined() {
                    isCallConnected = true
                    CallSessionManager.markConnected()
                }

                override fun onRemoteUserJoined(uid: Int) {
                    isCallConnected = true
                    CallSessionManager.markConnected()
                    remoteUid = uid
                }

                override fun onRemoteUserOffline(uid: Int) {
                    if (remoteUid == uid) remoteUid = null
                    endCallLocally(false, "انتهت المكالمة")
                }

                override fun onError(code: Int) {
                    endCallLocally(true, "خطأ في المكالمة ($code)")
                }
            }
            agoraManager = manager
            manager.join()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val ok = perms[Manifest.permission.RECORD_AUDIO] == true && perms[Manifest.permission.CAMERA] == true
        permissionReady = ok
        if (ok) {
            val s = CallSessionManager.session.value
            if (s != null && !s.isOutgoing) startJoin()
        } else {
            endCallLocally(false, "مطلوب إذن الميكروفون والكاميرا للمكالمة")
        }
    }

    fun ensurePermissions() {
        val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (hasAudio && hasCamera) {
            permissionReady = true
            val s = CallSessionManager.session.value
            if (s != null && !s.isOutgoing) startJoin()
        } else {
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
        }
    }

    // ── Lifecycle: create (outgoing) or join (incoming) ─────────────────
    LaunchedEffect(Unit) {
        // P0 FIX: guard createCall("") — blank callee would 400/500 server-side.
        if (userId.isBlank() && CallSessionManager.session.value == null) {
            Toast.makeText(context, "تعذر بدء المكالمة: معرف المستخدم فارغ", Toast.LENGTH_SHORT).show()
            onEndCall()
            return@LaunchedEffect
        }
        val existing = CallSessionManager.session.value
        if (existing != null) {
            ensurePermissions()
        } else {
            // Outgoing: userId is String (email / UUID), pass directly.
            val call = CallRepository.createCall(userId, "video")
            if (call == null || call.channel.isBlank()) {
                Toast.makeText(context, "تعذر بدء المكالمة", Toast.LENGTH_SHORT).show()
                onEndCall()
                return@LaunchedEffect
            }
            CallSessionManager.startOutgoing(
                CallSessionManager.Session(
                    callId = call.id,
                    channel = call.channel,
                    callType = "video",
                    peerId = userId,
                    peerName = callerName,
                    peerInitial = callerInitial,
                    isOutgoing = true
                )
            )
            ensurePermissions()
        }
    }

    // ── Agora RTC cleanup on screen leave (memory-leak guard) ────────────
    // P0 FIX: was DisposableEffect(Unit) capturing null manager (leak). Key on the
    // actual instance so dispose leaves the real engine.
    val latestVideoManager by rememberUpdatedState(agoraManager)
    DisposableEffect(agoraManager) {
        val managerToLeave = agoraManager
        onDispose {
            try { managerToLeave?.leave() } catch (_: Exception) {}
            if (managerToLeave != null) {
                try { CallSessionManager.clear() } catch (_: Exception) {}
            }
            @Suppress("UNUSED_EXPRESSION") latestVideoManager
        }
    }

    // ── Signaling events ─────────────────────────────────────────────────
    LaunchedEffect(Unit) {
        CallSessionManager.events.collect { event ->
            when (event) {
                is CallSignalEvent.PeerAccepted -> {
                    if (event.callId == CallSessionManager.session.value?.callId) {
                        isCallConnected = true
                        CallSessionManager.markConnected()
                        if (permissionReady) startJoin()
                        else permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
                    }
                }
                is CallSignalEvent.PeerDeclined -> {
                    if (event.callId == CallSessionManager.session.value?.callId) {
                        endCallLocally(true, "رفض الطرف الآخر المكالمة")
                    }
                }
                is CallSignalEvent.PeerEnded -> {
                    if (event.callId == CallSessionManager.session.value?.callId) {
                        endCallLocally(false, "انتهت المكالمة")
                    }
                }
                is CallSignalEvent.CallFailed -> {
                    endCallLocally(true, "فشلت المكالمة")
                }
                else -> {}
            }
        }
    }

    // ── Ringing timeout (outgoing) ───────────────────────────────────────
    LaunchedEffect(session) {
        val s = session
        if (s != null && s.isOutgoing && !isCallConnected) {
            delay(60_000)
            if (!finished && !isCallConnected) {
                endCallLocally(true, "لا يوجد رد")
            }
        }
    }

    // ── Timer ────────────────────────────────────────────────────────────
    LaunchedEffect(isCallConnected) {
        while (isCallConnected) {
            delay(1000)
            callDuration++
        }
    }

    // ── Auto-hide controls after 4s ──────────────────────────────────────
    LaunchedEffect(showControls) {
        if (showControls) {
            delay(4000)
            showControls = false
        }
    }

    // ── Local preview once the engine exists ─────────────────────────────
    LaunchedEffect(agoraManager) {
        agoraManager?.let { mgr ->
            localSurface?.let { mgr.setupLocalVideo(it) }
        }
    }

    val minutes = callDuration / 60
    val seconds = callDuration % 60
    val durationText = "%02d:%02d".format(minutes, seconds)

    // Connecting pulse animation
    val infiniteTransition = rememberInfiniteTransition(label = "connecting_pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "avatar_pulse"
    )
    val ripple1 by infiniteTransition.animateFloat(
        initialValue = 0.7f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(animation = tween(1500), repeatMode = RepeatMode.Restart),
        label = "ripple1"
    )
    val rippleAlpha1 by infiniteTransition.animateFloat(
        initialValue = 0.5f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(animation = tween(1500), repeatMode = RepeatMode.Restart),
        label = "ripple_alpha1"
    )
    val ripple2 by infiniteTransition.animateFloat(
        initialValue = 0.7f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(animation = tween(1500, delayMillis = 500), repeatMode = RepeatMode.Restart),
        label = "ripple2"
    )
    val rippleAlpha2 by infiniteTransition.animateFloat(
        initialValue = 0.5f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(animation = tween(1500, delayMillis = 500), repeatMode = RepeatMode.Restart),
        label = "ripple_alpha2"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF050510))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { showControls = !showControls }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF1B0040),
                            Color(0xFF0D0020),
                            Color(0xFF050510)
                        ),
                        radius = 1600f
                    )
                )
        )

        Box(
            modifier = Modifier
                .size(320.dp)
                .align(Alignment.TopEnd)
                .offset(x = 80.dp, y = (-80).dp)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0xFF7C3AED).copy(alpha = 0.18f), Color.Transparent)
                    ), CircleShape
                )
        )
        Box(
            modifier = Modifier
                .size(260.dp)
                .align(Alignment.BottomStart)
                .offset(x = (-60).dp, y = 60.dp)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0xFF6366F1).copy(alpha = 0.12f), Color.Transparent)
                    ), CircleShape
                )
        )

        // ── Remote video (full screen) ────────────────────────────────
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (isCallConnected && remoteUid != null) {
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).also { view ->
                            agoraManager?.setupRemoteVideo(remoteUid ?: 0, view)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else if (!isCallConnected) {
                // Connecting state: pulsing avatar & ripples
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(200.dp)
                            .scale(ripple1)
                            .alpha(rippleAlpha1)
                            .background(BrandLight.copy(alpha = 0.15f), CircleShape)
                    )
                    Box(
                        modifier = Modifier
                            .size(200.dp)
                            .scale(ripple2)
                            .alpha(rippleAlpha2)
                            .background(BrandLight.copy(alpha = 0.1f), CircleShape)
                    )
                    Box(
                        modifier = Modifier
                            .scale(pulse)
                            .size(130.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(GradientBrandExtended)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = callerInitial,
                            color = Color.White,
                            fontSize = 52.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = callerName,
                        color = Color.White,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "جاري الاتصال...",
                        color = BrandLight.copy(alpha = 0.8f),
                        fontSize = 15.sp
                    )
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = callerInitial,
                        color = Color.White.copy(alpha = 0.08f),
                        fontSize = 180.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }

        // ── Local camera preview (PiP, top-right) ────────────────────
        AnimatedVisibility(
            visible = isCameraOn,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 80.dp, end = 16.dp),
            enter = fadeIn() + slideInVertically(),
            exit = fadeOut() + slideOutVertically()
        ) {
            Box(
                modifier = Modifier
                    .size(width = 100.dp, height = 140.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF12121E))
            ) {
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).also { view ->
                            localSurface = view
                            agoraManager?.setupLocalVideo(view)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.5f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { agoraManager?.flipCamera() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.FlipCameraAndroid,
                        contentDescription = "Flip",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // ── Top info bar ─────────────────────────────────────────────
        AnimatedVisibility(
            visible = showControls,
            modifier = Modifier.align(Alignment.TopStart),
            enter = fadeIn() + slideInVertically(),
            exit = fadeOut() + slideOutVertically()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)
                        )
                    )
                    .padding(horizontal = 20.dp, vertical = 16.dp)
                    .statusBarsPadding()
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { endCallLocally(true) }
                        .align(Alignment.CenterStart),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = callerName,
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (isCallConnected) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = durationText,
                            color = Success.copy(alpha = 0.9f),
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }

        // ── Bottom control bar (Glass) ───────────────────────────────
        AnimatedVisibility(
            visible = showControls,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it })
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))
                        )
                    )
                    .navigationBarsPadding()
                    .padding(bottom = 32.dp, top = 40.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        VideoCallControlButton(
                            icon = if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                            label = if (isMuted) "تشغيل" else "كتم",
                            isActive = isMuted,
                            activeColor = Error,
                            onClick = {
                                isMuted = !isMuted
                                agoraManager?.setMuted(isMuted)
                            }
                        )
                        VideoCallControlButton(
                            icon = if (isCameraOn) Icons.Default.Videocam else Icons.Default.VideocamOff,
                            label = if (isCameraOn) "كاميرا" else "كاميرا",
                            isActive = !isCameraOn,
                            activeColor = Error,
                            onClick = {
                                isCameraOn = !isCameraOn
                                agoraManager?.setCameraEnabled(isCameraOn)
                                // WhatsApp-like: if closing camera → switch to voice (no screen transition, just hide video)
                                if (!isCameraOn && onSwitchToVoice != null) {
                                    // keep in same screen but video off = voice mode; optionally navigate
                                    // no animation, just camera off
                                }
                            }
                        )
                        // Switch to voice (mic-only) — like WhatsApp
                        VideoCallControlButton(
                            icon = Icons.Default.Call,
                            label = "صوت فقط",
                            isActive = false,
                            activeColor = BrandLight,
                            onClick = {
                                isCameraOn = false
                                agoraManager?.setCameraEnabled(false)
                                if (onSwitchToVoice != null) onSwitchToVoice()
                            }
                        )
                        VideoCallControlButton(
                            icon = if (isSpeakerOn) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                            label = if (isSpeakerOn) "سماعة" else "مكبر",
                            isActive = false,
                            activeColor = BrandLight,
                            onClick = {
                                isSpeakerOn = !isSpeakerOn
                                agoraManager?.setSpeakerphone(isSpeakerOn)
                            }
                        )
                    }

                    Spacer(Modifier.height(24.dp))

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(70.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        listOf(Color(0xFFFF4D4D), Color(0xFFCC0000))
                                    )
                                )
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { endCallLocally(true) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.CallEnd,
                                contentDescription = "إنهاء المكالمة",
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "إنهاء",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoCallControlButton(
    icon: ImageVector,
    label: String,
    isActive: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    // wa3r xfaf but yban — glass 0.16 + border 0.14
    val bgColor = if (isActive) activeColor.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.16f)
    val iconTint = if (isActive) activeColor else Color.White.copy(alpha = 0.92f)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onClick
        )
    ) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(CircleShape)
                .background(bgColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = iconTint,
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            color = Color.White.copy(alpha = 0.65f),
            fontSize = 11.sp,
            textAlign = TextAlign.Center
        )
    }
}