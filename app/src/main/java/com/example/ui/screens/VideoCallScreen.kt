package com.example.ui.screens
import android.Manifest
import android.content.pm.PackageManager
import android.view.SurfaceView
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.automirrored.filled.VolumeOff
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.core.localization.AppLanguage
import com.example.data.calls.CallRepository
import com.example.data.calls.CallSessionManager
import com.example.data.calls.CallSessionManager.CallSignalEvent
import com.example.data.media.AgoraCallManager
import com.example.data.calls.startCallForegroundService
import com.example.data.calls.stopCallForegroundService
import com.example.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    var callDuration by remember { mutableLongStateOf(0L) }
    var isCallConnected by remember { mutableStateOf(false) }
    var showControls by remember { mutableStateOf(true) }
    var finished by remember { mutableStateOf(false) }
    var permissionReady by remember { mutableStateOf(false) }
    // Token fetch and RTC creation are single-flight. A call can be signalled
    // as accepted and permissions can complete nearly simultaneously.
    var joinInProgress by remember { mutableStateOf(false) }
    var agoraManager by remember { mutableStateOf<AgoraCallManager?>(null) }
    var remoteUid by remember { mutableStateOf<Int?>(null) }
    var localSurface by remember { mutableStateOf<SurfaceView?>(null) }
    var remoteSurface by remember { mutableStateOf<SurfaceView?>(null) }
    var showEndConfirm by remember { mutableStateOf(false) }
    var showPermissionRationale by remember { mutableStateOf(false) }
    var controlsTick by remember { mutableIntStateOf(0) }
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
    // Without this, system back popped the destination and left the Agora
    // channel, the foreground service and the ringing timeout running.
    BackHandler(enabled = true) {
        // Confirm before ending: system back used to kill the call instantly.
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
                        context, tokenInfo.app_id, s.channel, tokenInfo.token, rtcUid, isVideo = true
                    )
                    manager.tokenRefresher = { ch -> CallRepository.fetchAgoraToken(ch)?.token }
                    manager.scheduleTokenRenewal(tokenInfo.expires_in)
                    manager.listener = object : AgoraCallManager.Listener {
                        override fun onJoined() {
                            isCallConnected = true
                            CallSessionManager.markConnected()
                            scope.launch { startCallForegroundService(context, true) }
                        }
                        override fun onRemoteUserJoined(uid: Int) {
                            isCallConnected = true
                            CallSessionManager.markConnected()
                            remoteUid = uid
                        }
                        override fun onRemoteUserOffline(uid: Int) {
                            // A voice<->video switch leaves and rejoins with
                            // a new uid: wait briefly for a rejoin instead of
                            // ending the call. A real hangup also arrives as a
                            // PeerEnded WS event.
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
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val audioOk = perms[Manifest.permission.RECORD_AUDIO] == true
        val cameraOk = perms[Manifest.permission.CAMERA] == true
        permissionReady = audioOk
        if (audioOk && cameraOk) {
            val s = CallSessionManager.session.value
            if (s != null && (!s.isOutgoing || CallSessionManager.state.value == CallSessionManager.State.CONNECTED)) startJoin()
        } else if (audioOk && !cameraOk) {
            // Mic-only downgrade: continue as a voice call instead of
            // killing a call the user was willing to take.
            isCameraOn = false
            agoraManager?.setCameraEnabled(false)
            Toast.makeText(context, "تم رفض الكاميرا — ستستمر المكالمة صوتية", Toast.LENGTH_LONG).show()
            val s = CallSessionManager.session.value
            if (s != null && (!s.isOutgoing || CallSessionManager.state.value == CallSessionManager.State.CONNECTED)) startJoin()
        } else {
            // No mic: rationale (retry/settings) before giving up.
            showPermissionRationale = true
        }
    }
    fun ensurePermissions() {
        if (permissionReady) {
            // Already granted (or mic-only downgrade accepted): don't
            // re-prompt on every re-entry.
            val s = CallSessionManager.session.value
            if (s != null && (!s.isOutgoing || CallSessionManager.state.value == CallSessionManager.State.CONNECTED)) startJoin()
            return
        }
        val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (hasAudio && hasCamera) {
            permissionReady = true
            val s = CallSessionManager.session.value
            if (s != null && (!s.isOutgoing || CallSessionManager.state.value == CallSessionManager.State.CONNECTED)) startJoin()
        } else {
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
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
            // Switching from the voice screen: already accepted, so no
            // PeerAccepted event will arrive again.
            if (CallSessionManager.state.value == CallSessionManager.State.CONNECTED) isCallConnected = true
            ensurePermissions()
        } else {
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
    val latestVideoManager by rememberUpdatedState(agoraManager)
    DisposableEffect(agoraManager) {
        val managerToLeave = agoraManager
        onDispose {
            // Do not destroy the shared Agora engine or clear the session while
            // switching to the voice screen.
            if (!CallSessionManager.isHandoffActive()) {
                try { managerToLeave?.leave() } catch (_: Exception) {}
                if (managerToLeave != null) {
                    try { CallSessionManager.clear() } catch (_: Exception) {}
                }
            }
            @Suppress("UNUSED_EXPRESSION") latestVideoManager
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
                        isCallConnected = true
                        CallSessionManager.markConnected()
                        if (latestPermissionReady) latestStartJoin()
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
        if (s != null && s.isOutgoing && !isCallConnected) {
            delay(60_000)
            if (!finished && !isCallConnected) {
                endCallLocally(true, "لا يوجد رد")
            }
        }
    }
    var callStartedAtMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isCallConnected) {
        if (isCallConnected) {
            callStartedAtMs = android.os.SystemClock.elapsedRealtime()
            while (isCallConnected) {
                callDuration = (android.os.SystemClock.elapsedRealtime() - callStartedAtMs) / 1000
                delay(1000)
            }
        }
    }
    LaunchedEffect(showControls, controlsTick) {
        // Auto-hide only once connected, and restart the countdown on any
        // control interaction (mute/camera/speaker/flip bump controlsTick).
        if (showControls && isCallConnected) {
            delay(4000)
            showControls = false
        }
    }
    LaunchedEffect(agoraManager, localSurface) {
        agoraManager?.let { mgr ->
            localSurface?.let { mgr.setupLocalVideo(it) }
        }
    }
    LaunchedEffect(agoraManager, remoteUid, remoteSurface) {
        val uid = remoteUid
        val mgr = agoraManager
        val surface = remoteSurface
        if (mgr != null && uid != null && uid > 0 && surface != null) {
            mgr.setupRemoteVideo(uid, surface)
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
                        permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
                    }) { Text("المحاولة مجدداً") }
                    TextButton(onClick = {
                        showPermissionRationale = false
                        endCallLocally(true, "مطلوب إذن الميكروفون والكاميرا للمكالمة")
                    }) { Text("إلغاء المكالمة") }
                }
            }
        )
    }
    val minutes = callDuration / 60
    val seconds = callDuration % 60
    val durationText = "%02d:%02d".format(minutes, seconds)
    val infiniteTransition = rememberInfiniteTransition(label = "connecting_pulse")
    // Connecting-state animations only tick while actually connecting.
    val pulse: State<Float> = if (!isCallConnected) {
        infiniteTransition.animateFloat(
            initialValue = 1f,
            targetValue = 1.12f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "avatar_pulse"
        )
    } else {
        remember { mutableStateOf(1f) }
    }
    val ripple1: State<Float> = if (!isCallConnected) {
        infiniteTransition.animateFloat(
            initialValue = 0.7f,
            targetValue = 1.5f,
            animationSpec = infiniteRepeatable(animation = tween(1500), repeatMode = RepeatMode.Restart),
            label = "ripple1"
        )
    } else {
        remember { mutableStateOf(0.7f) }
    }
    val rippleAlpha1: State<Float> = if (!isCallConnected) {
        infiniteTransition.animateFloat(
            initialValue = 0.5f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(animation = tween(1500), repeatMode = RepeatMode.Restart),
            label = "ripple_alpha1"
        )
    } else {
        remember { mutableStateOf(0.5f) }
    }
    val ripple2: State<Float> = if (!isCallConnected) {
        infiniteTransition.animateFloat(
            initialValue = 0.7f,
            targetValue = 1.5f,
            animationSpec = infiniteRepeatable(animation = tween(1500, delayMillis = 500), repeatMode = RepeatMode.Restart),
            label = "ripple2"
        )
    } else {
        remember { mutableStateOf(0.7f) }
    }
    val rippleAlpha2: State<Float> = if (!isCallConnected) {
        infiniteTransition.animateFloat(
            initialValue = 0.5f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(animation = tween(1500, delayMillis = 500), repeatMode = RepeatMode.Restart),
            label = "ripple_alpha2"
        )
    } else {
        remember { mutableStateOf(0.5f) }
    }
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
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (isCallConnected && remoteUid != null) {
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).also { view ->
                            remoteSurface = view
                            val uid = remoteUid ?: 0
                            view.tag = uid
                            if (uid > 0) agoraManager?.setupRemoteVideo(uid, view)
                        }
                    },
                    // Binding is driven by LaunchedEffect(agoraManager,
                    // remoteUid, remoteSurface) above, so a manager that
                    // arrives after the view (or a uid that changes) rebinds
                    // exactly once — the old update block missed the
                    // manager-arrives-late case and stayed black.
                    update = { },
                    modifier = Modifier.fillMaxSize()
                )
            } else if (!isCallConnected) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(200.dp)
                            .scale(ripple1.value)
                            .alpha(rippleAlpha1.value)
                            .background(BrandLight.copy(alpha = 0.15f), CircleShape)
                    )
                    Box(
                        modifier = Modifier
                            .size(200.dp)
                            .scale(ripple2.value)
                            .alpha(rippleAlpha2.value)
                            .background(BrandLight.copy(alpha = 0.1f), CircleShape)
                    )
                    Box(
                        modifier = Modifier
                            .scale(pulse.value)
                            .size(130.dp)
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
                    // No state writes / re-setup in update: factory runs once
                    // per view, and LaunchedEffect(agoraManager, localSurface)
                    // below binds whenever either side arrives/changes.
                    update = { },
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.5f))
                        .semantics {
                            role = androidx.compose.ui.semantics.Role.Button
                            contentDescription = "قلب الكاميرا"
                            if (!isCameraOn) disabled()
                        }
                        .clickable(enabled = isCameraOn) {
                            controlsTick++
                            agoraManager?.flipCamera()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.FlipCameraAndroid,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = showControls,
            modifier = Modifier.align(Alignment.TopStart),
            enter = fadeIn() + slideInVertically(),
            exit = fadeOut() + slideOutVertically()
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                shape = RoundedCornerShape(22.dp),
                color = Color.Black.copy(alpha = 0.42f),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f))
                            .semantics {
                                role = androidx.compose.ui.semantics.Role.Button
                                contentDescription = "رجوع"
                            }
                            .clickable(
                            ) { showEndConfirm = true }
                            .align(Alignment.CenterStart),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "رجوع",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = callerName,
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (isCallConnected) durationText else "جاري الاتصال...",
                            color = if (isCallConnected) Success else Color.White.copy(alpha = 0.75f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    // Single flip-camera affordance lives on the local
                    // preview (PiP) — the duplicate top-bar button was
                    // removed to avoid two competing tap targets.
                }
            }
        }
        AnimatedVisibility(
            visible = showControls,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it })
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 20.dp)
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(28.dp),
                    color = Color.Black.copy(alpha = 0.44f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VideoCallControlButton(
                            icon = if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                            label = if (isMuted) "تشغيل" else "كتم",
                            isActive = isMuted,
                            activeColor = Error,
                            onClick = {
                                controlsTick++
                                isMuted = !isMuted
                                agoraManager?.setMuted(isMuted)
                            }
                        )
                        VideoCallControlButton(
                            icon = if (isCameraOn) Icons.Default.Videocam else Icons.Default.VideocamOff,
                            label = if (isCameraOn) "الكاميرا" else "إيقاف",
                            isActive = !isCameraOn,
                            activeColor = Error,
                            onClick = {
                                controlsTick++
                                isCameraOn = !isCameraOn
                                agoraManager?.setCameraEnabled(isCameraOn)
                            }
                        )
                        VideoCallControlButton(
                            icon = Icons.Default.Call,
                            label = "صوت",
                            isActive = false,
                            activeColor = BrandLight,
                            enabled = onSwitchToVoice != null,
                            onClick = {
                                // Callback check FIRST: previously the camera
                                // was disabled even when no switch happened.
                                if (onSwitchToVoice != null) {
                                    controlsTick++
                                    isCameraOn = false
                                    agoraManager?.setCameraEnabled(false)
                                    CallSessionManager.beginHandoff()
                                    onSwitchToVoice()
                                }
                            }
                        )
                        VideoCallControlButton(
                            icon = if (isSpeakerOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                            label = if (isSpeakerOn) "مكبر الصوت" else "سماعة الأذن",
                            isActive = isSpeakerOn,
                            activeColor = BrandLight,
                            onClick = {
                                controlsTick++
                                isSpeakerOn = !isSpeakerOn
                                agoraManager?.setSpeakerphone(isSpeakerOn)
                            }
                        )
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(54.dp)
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
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "إنهاء",
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 11.sp,
                                textAlign = TextAlign.Center
                            )
                        }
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
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val bgColor = if (isActive) activeColor.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.16f)
    val iconTint = if (isActive) activeColor else Color.White.copy(alpha = 0.92f)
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
            color = Color.White.copy(alpha = if (enabled) 0.85f else 0.45f),
            fontSize = 11.sp,
            textAlign = TextAlign.Center
        )
    }
}
