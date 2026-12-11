package com.example.ui.screens
import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.core.localization.AppLanguage
import com.example.data.calls.CallRepository
import com.example.data.calls.CallSessionManager
import com.example.data.calls.CallSessionManager.CallSignalEvent
import com.example.data.calls.startCallForegroundService
import com.example.data.calls.stopCallForegroundService
import com.example.data.media.AgoraCallManager
import com.example.ui.components.AudioWaveformVisualizer
import com.example.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
@Composable
fun VoiceCallScreen(
    callerName: String,
    callerInitial: String,
    userId: String,
    lang: AppLanguage,
    onEndCall: () -> Unit,
    onBack: () -> Unit,
    onSwitchToVideo: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isMuted by remember { mutableStateOf(false) }
    var isSpeakerOn by remember { mutableStateOf(true) }
    var callDuration by remember { mutableIntStateOf(0) }
    var isCallActive by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var permissionReady by remember { mutableStateOf(false) }
    // Token fetch and RTC creation are single-flight. A call can be signalled
    // as accepted and permissions can complete nearly simultaneously.
    var joinInProgress by remember { mutableStateOf(false) }
    var agoraManager by remember { mutableStateOf<AgoraCallManager?>(null) }
    var remoteUid by remember { mutableStateOf<Int?>(null) }
    var showEndConfirm by remember { mutableStateOf(false) }
    var showPermissionRationale by remember { mutableStateOf(false) }
    val session by CallSessionManager.session.collectAsStateWithLifecycle()
    fun endCallLocally(notifyBackend: Boolean, showToast: String? = null) {
        if (finished) return
        finished = true
        if (showToast != null) {
            Toast.makeText(context, showToast, Toast.LENGTH_SHORT).show()
        }
        val callId = session?.callId
        agoraManager?.leave()
        CallSessionManager.clear()
        dismissCallNotification(context, callId)
        // Do the backend/service cleanup BEFORE leaving the screen:
        // onEndCall() pops the destination, which cancels
        // rememberCoroutineScope() and used to abort endCall() /
        // stopCallForegroundService() mid-flight (the peer kept ringing).
        // Bounded so a hung network cannot freeze the call screen.
        scope.launch {
            kotlinx.coroutines.withTimeoutOrNull(3_000) {
                if (notifyBackend && callId != null && callId > 0) {
                    try { CallRepository.endCall(callId) } catch (_: Exception) {}
                }
                try { stopCallForegroundService(context) } catch (_: Exception) {}
            }
            onEndCall()
        }
    }
    // System back used to pop the destination without touching the Agora
    // channel, the foreground service or the ringing timeout - the call stayed
    // alive with no UI. Tear it down properly instead.
    BackHandler(enabled = true) {
        // Back used to end the call instantly (pocket/back accidents killed
        // calls). Confirm first; a true minimise/PiP banner is beyond this
        // screen's scope (cross-note AppNav).
        showEndConfirm = true
    }
    fun startJoin() {
        // Read from the source-of-truth session, not a potentially older UI
        // snapshot held by a long-lived event collector.
        val s = CallSessionManager.session.value ?: return
        if (finished || joinInProgress || agoraManager != null) return
        joinInProgress = true
        scope.launch {
            try {
                val tokenInfo = CallRepository.fetchAgoraToken(s.channel)
                // The user can end/switch calls while token issuance is in flight.
                // Do not create an RTC engine for a session that no longer exists.
                if (finished || CallSessionManager.session.value?.callId != s.callId) {
                    joinInProgress = false
                    return@launch
                }
                val rtcUid = tokenInfo?.uid
                    ?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }
                    ?.toInt()
                if (tokenInfo == null || tokenInfo.token.isBlank() ||
                    tokenInfo.app_id.isBlank() || tokenInfo.channel_name != s.channel ||
                    tokenInfo.expires_in <= 0 || rtcUid == null) {
                    joinInProgress = false
                    endCallLocally(true, "تعذر الاتصال بخادم المكالمات")
                    return@launch
                }
                    val manager = AgoraCallManager(
                        context, tokenInfo.app_id, s.channel, tokenInfo.token, rtcUid, isVideo = false
                    )
                    manager.tokenRefresher = { ch -> CallRepository.fetchAgoraToken(ch)?.token }
                    manager.scheduleTokenRenewal(tokenInfo.expires_in)
                    manager.listener = object : AgoraCallManager.Listener {
                        override fun onJoined() {
                            isCallActive = true
                            CallSessionManager.markConnected()
                            scope.launch { startCallForegroundService(context, false) }
                        }
                        override fun onRemoteUserJoined(uid: Int) {
                            isCallActive = true
                            remoteUid = uid
                            CallSessionManager.markConnected()
                        }
                        override fun onRemoteUserOffline(uid: Int) {
                            // A voice<->video switch leaves and rejoins the
                            // channel with a new uid. End only if nobody has
                            // rejoined after a short grace period; a real
                            // hangup also arrives as a PeerEnded WS event.
                            if (remoteUid == uid) remoteUid = null
                            scope.launch {
                                delay(6_000)
                                if (!finished && remoteUid == null) {
                                    endCallLocally(false, "انتهت المكالمة")
                                }
                            }
                        }
                        override fun onError(code: Int) {
                            // Agora may invoke this from its worker thread;
                            // the teardown touches UI state, Toasts and
                            // navigation, so marshal it to the main thread.
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                endCallLocally(true, "خطأ في المكالمة ($code)")
                            }
                        }
                    }
                if (finished || CallSessionManager.session.value?.callId != s.callId) {
                    try { manager.leave() } catch (_: Exception) {}
                    joinInProgress = false
                    return@launch
                }
                agoraManager = manager
                joinInProgress = false
                manager.join()
            } catch (e: kotlinx.coroutines.CancellationException) {
                joinInProgress = false
                throw e
            } catch (_: Exception) {
                joinInProgress = false
                endCallLocally(true, "تعذر الاتصال بخادم المكالمات")
            }
        }
    }
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionReady = granted
        if (granted) {
            val s = CallSessionManager.session.value
            if (s != null && (!s.isOutgoing || CallSessionManager.state.value == CallSessionManager.State.CONNECTED)) startJoin()
        } else {
            // Rationale first (retry/settings) instead of killing the call
            // intent on first denial; ending remains one tap away.
            showPermissionRationale = true
        }
    }
    fun ensureAudioPermission() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            permissionReady = true
            val s = CallSessionManager.session.value
            if (s != null && (!s.isOutgoing || CallSessionManager.state.value == CallSessionManager.State.CONNECTED)) startJoin()
        } else {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    LaunchedEffect(Unit) {
        if (userId.isBlank() && CallSessionManager.session.value == null) {
            Toast.makeText(context, "تعذر بدء المكالمة: معرف المستخدم فارغ", Toast.LENGTH_SHORT).show()
            onEndCall()
            return@LaunchedEffect
        }
        val existing = CallSessionManager.session.value
        if (existing != null) {
            // Switching from the video screen: the call is already accepted,
            // so no PeerAccepted event will ever arrive again - mark it active
            // so the join below happens immediately.
            if (CallSessionManager.state.value == CallSessionManager.State.CONNECTED) isCallActive = true
            ensureAudioPermission()
        } else {
            val call = CallRepository.createCall(userId, "voice")
            if (call == null || call.channel.isBlank()) {
                Toast.makeText(context, "تعذر بدء المكالمة", Toast.LENGTH_SHORT).show()
                onEndCall()
                return@LaunchedEffect
            }
            CallSessionManager.startOutgoing(
                CallSessionManager.Session(
                    callId = call.id,
                    channel = call.channel,
                    callType = "voice",
                    peerId = userId,
                    peerName = callerName,
                    peerInitial = callerInitial,
                    isOutgoing = true
                )
            )
            ensureAudioPermission()
        }
    }
    val latestManager by rememberUpdatedState(agoraManager)
    DisposableEffect(agoraManager) {
        val managerToLeave = agoraManager
        onDispose {
            // Do not destroy the shared Agora engine or clear the session while
            // switching to the video screen: the new screen must reuse the same call.
            if (!CallSessionManager.isHandoffActive()) {
                try { managerToLeave?.leave() } catch (_: Exception) {}
                if (managerToLeave != null) {
                    try { CallSessionManager.clear() } catch (_: Exception) {}
                }
            }
            @Suppress("UNUSED_EXPRESSION") latestManager
        }
    }
    // A Unit-keyed collector outlives recompositions; always invoke the latest
    // permission state and latest join callback from that collector.
    val latestPermissionReady by rememberUpdatedState(permissionReady)
    val latestStartJoin by rememberUpdatedState(newValue = { startJoin() })
    LaunchedEffect(Unit) {
        CallSessionManager.events.collect { event ->
            when (event) {
                is CallSignalEvent.PeerAccepted -> {
                    if (event.callId == CallSessionManager.session.value?.callId) {
                        isCallActive = true
                        CallSessionManager.markConnected()
                        if (latestPermissionReady) latestStartJoin()
                        else audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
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
                    // Guard like every other event: a stale failure for another
                    // call must not tear down the active one.
                    if (event.callId == CallSessionManager.session.value?.callId) {
                        endCallLocally(true, "فشلت المكالمة")
                    }
                }
                is CallSignalEvent.PeerMissed -> {
                    if (event.callId == CallSessionManager.session.value?.callId) {
                        endCallLocally(false, "مكالمة فائتة")
                    }
                }
                else -> {}
            }
        }
    }
    LaunchedEffect(session) {
        val s = session
        if (s != null && s.isOutgoing && !isCallActive) {
            delay(60_000)
            if (!finished && !isCallActive) {
                endCallLocally(true, "لا يوجد رد")
            }
        }
    }
    var callStartedAtMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isCallActive) {
        if (isCallActive) {
            callStartedAtMs = android.os.SystemClock.elapsedRealtime()
            while (isCallActive) {
                // Wall-clock based: delay(1000)+increment drifts minutes
                // over a long call.
                callDuration = ((android.os.SystemClock.elapsedRealtime() - callStartedAtMs) / 1000).toInt()
                delay(1000)
            }
        }
    }
    if (showEndConfirm) {
        AlertDialog(
            onDismissRequest = { showEndConfirm = false },
            title = { Text("إنهاء المكالمة؟") },
            text = { Text("سيتم إنهاء المكالمة مع $callerName.") },
            confirmButton = {
                Button(onClick = {
                    showEndConfirm = false
                    endCallLocally(true)
                }) { Text("إنهاء") }
            },
            dismissButton = {
                TextButton(onClick = { showEndConfirm = false }) { Text("البقاء في المكالمة") }
            }
        )
    }
    if (showPermissionRationale) {
        AlertDialog(
            onDismissRequest = { showPermissionRationale = false },
            title = { Text("إذن الميكروفون مطلوب") },
            text = { Text("لا يمكن إجراء المكالمة دون الميكروفون. يمكنك تفعيل الإذن من إعدادات التطبيق أو المحاولة مجدداً.") },
            confirmButton = {
                Button(onClick = {
                    showPermissionRationale = false
                    val intent = android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", context.packageName, null)
                    )
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                }) { Text("فتح الإعدادات") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showPermissionRationale = false
                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }) { Text("المحاولة مجدداً") }
                    TextButton(onClick = {
                        showPermissionRationale = false
                        endCallLocally(true, "مطلوب إذن الميكروفون لإجراء المكالمة")
                    }) { Text("إلغاء المكالمة") }
                }
            }
        )
    }
    val minutes = callDuration / 60
    val seconds = callDuration % 60
    val durationText = "%02d:%02d".format(minutes, seconds)
    val infiniteTransition = rememberInfiniteTransition(label = "voice_call")
    // Animations only exist while the call is active; while ringing the
    // infinite ticker previously ran (and janked/burned battery) unused.
    val pulse: State<Float> = if (isCallActive) {
        infiniteTransition.animateFloat(
            initialValue = 1f,
            targetValue = 1.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "avatar_pulse"
        )
    } else {
        remember { mutableStateOf(1f) }
    }
    val rippleScales: List<State<Float>> = if (isCallActive) {
        (0..2).map { i ->
            infiniteTransition.animateFloat(
                initialValue = 0.8f,
                targetValue = 1.7f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1800),
                    repeatMode = RepeatMode.Restart,
                    initialStartOffset = StartOffset(i * 600)
                ),
                label = "ripple_$i"
            )
        }
    } else {
        List(3) { mutableStateOf(0.8f) }
    }
    val rippleAlphas: List<State<Float>> = if (isCallActive) {
        (0..2).map { i ->
            infiniteTransition.animateFloat(
                initialValue = 0.4f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1800),
                    repeatMode = RepeatMode.Restart,
                    initialStartOffset = StartOffset(i * 600)
                ),
                label = "ripple_alpha_$i"
            )
        }
    } else {
        List(3) { mutableStateOf(0.4f) }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF040412))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF1A0050),
                            Color(0xFF0D0030),
                            Color(0xFF040412)
                        ),
                        radius = 1400f
                    )
                )
        )
        Box(
            modifier = Modifier
                .size(300.dp)
                .align(Alignment.TopEnd)
                .offset(x = 70.dp, y = (-70).dp)
                .background(
                    Brush.radialGradient(listOf(Brand.copy(alpha = 0.2f), Color.Transparent)),
                    CircleShape
                )
        )
        Box(
            modifier = Modifier
                .size(220.dp)
                .align(Alignment.BottomStart)
                .offset(x = (-50).dp, y = 50.dp)
                .background(
                    Brush.radialGradient(listOf(Accent.copy(alpha = 0.14f), Color.Transparent)),
                    CircleShape
                )
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(24.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.1f))
                        .semantics {
                            role = androidx.compose.ui.semantics.Role.Button
                            contentDescription = "رجوع"
                        }
                        .clickable(
                        ) { showEndConfirm = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.weight(1f))
            Box(contentAlignment = Alignment.Center) {
                if (isCallActive) {
                    rippleScales.zip(rippleAlphas).forEach { (scale, alpha) ->
                        Box(
                            modifier = Modifier
                                .size(160.dp)
                                .scale(scale.value)
                                .alpha(alpha.value)
                                .background(BrandLight.copy(alpha = 0.2f), CircleShape)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .scale(if (isCallActive) pulse.value else 1f)
                        .size(140.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(GradientBrandSoft)),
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
            Spacer(Modifier.height(28.dp))
            Text(
                text = callerName,
                color = Color.White,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            AnimatedContent(
                targetState = isCallActive,
                transitionSpec = { fadeIn(tween(400)) togetherWith fadeOut(tween(400)) },
                label = "call_status"
            ) { active ->
                Text(
                    text = if (active) durationText else "جاري الاتصال...",
                    color = if (active) Success.copy(alpha = 0.9f) else BrandLight.copy(alpha = 0.8f),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.height(36.dp))
            AudioWaveformVisualizer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                isActive = isCallActive && !isMuted,
                barColor = BrandLight.copy(alpha = 0.75f),
                barCount = 24,
                barWidth = 3.5.dp,
                barGap = 4.dp
            )
            Spacer(Modifier.weight(1f))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp),
                shape = RoundedCornerShape(28.dp),
                color = Color.White.copy(alpha = 0.08f),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp)
                ) {
                    CallControlButton(
                        icon = if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                        label = if (isMuted) "تشغيل" else "كتم",
                        isActive = isMuted,
                        activeColor = Error,
                        onClick = {
                            isMuted = !isMuted
                            agoraManager?.setMuted(isMuted)
                        }
                    )
                    CallControlButton(
                        icon = Icons.Default.Videocam,
                        label = "فيديو",
                        isActive = false,
                        activeColor = BrandLight,
                        enabled = onSwitchToVideo != null,
                        onClick = {
                            // No fake "starting camera" path: without a
                            // wired switch callback the button is disabled.
                            if (onSwitchToVideo != null) {
                                CallSessionManager.beginHandoff()
                                onSwitchToVideo()
                            }
                        }
                    )
                    CallControlButton(
                        icon = if (isSpeakerOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeDown,
                        // Label describes the CURRENT output, matching icon+active state.
                        label = if (isSpeakerOn) "مكبر الصوت" else "سماعة الأذن",
                        isActive = isSpeakerOn,
                        activeColor = BrandLight,
                        onClick = {
                            isSpeakerOn = !isSpeakerOn
                            agoraManager?.setSpeakerphone(isSpeakerOn)
                        }
                    )
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        listOf(Color(0xFFFF4D4D), Color(0xFFCC0000))
                                    )
                                )
                                .clickable(
                                ) { endCallLocally(true) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.CallEnd,
                                contentDescription = "إنهاء المكالمة",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("إنهاء", color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
@Composable
private fun CallControlButton(
    icon: ImageVector,
    label: String,
    isActive: Boolean,
    activeColor: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .semantics {
                role = androidx.compose.ui.semantics.Role.Button
                contentDescription = label
                if (!enabled) disabled()
            }
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(CircleShape)
                .background(
                    if (isActive) activeColor.copy(alpha = 0.28f)
                    else Color.White.copy(alpha = 0.16f)
                )
                .then(
                    if (isActive) Modifier
                    else Modifier.border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = if (isActive) activeColor else Color.White.copy(alpha = 0.92f),
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(Modifier.height(7.dp))
        Text(label, color = Color.White.copy(alpha = if (enabled) 0.85f else 0.45f), fontSize = 11.sp, textAlign = TextAlign.Center, fontWeight = FontWeight.Medium)
    }
}
