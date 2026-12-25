package com.ghassanstore.app.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material.icons.filled.Call
import com.ghassanstore.app.ui.components.liquidGlass
import com.ghassanstore.app.ui.theme.LocalAppColors
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghassanstore.app.core.localization.AppLanguage
import com.ghassanstore.app.core.localization.Localization
import com.ghassanstore.app.data.websocket.CallSession
import com.ghassanstore.app.ui.viewmodel.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

private class CallJavascriptBridge(
    private val onSignal: (String, String) -> Unit,
    private val onConnected: () -> Unit,
    private val onStateChange: (String) -> Unit,
    private val onCallEnded: () -> Unit,
) {
    @JavascriptInterface
    fun signal(type: String, payload: String) = onSignal(type, payload)

    @JavascriptInterface
    fun onConnected() = onConnected.invoke()

    @JavascriptInterface
    fun onStateChange(state: String) = onStateChange.invoke(state)

    @JavascriptInterface
    fun callEnded() = onCallEnded.invoke()
}

private fun installCallJavascriptBridge(webView: WebView, bridge: CallJavascriptBridge) {
    webView.addJavascriptInterface(bridge, "AndroidBridge")
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CallScreen(
    peerName: String,
    peerInitial: String,
    peerId: String,
    isVideo: Boolean,
    callId: String,
    channel: String,
    isIncoming: Boolean,
    lang: AppLanguage,
    chatViewModel: ChatViewModel,
    onEndCall: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val callTypeStr = if (isVideo) "video" else "voice"
    var ended by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(false) }
    var pageLoaded by remember { mutableStateOf(false) }
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    var muted by remember { mutableStateOf(false) }
    var camOn by remember { mutableStateOf(isVideo) }
    var iceServersJson by remember { mutableStateOf("[]") }
    var iceServersLoaded by remember { mutableStateOf(false) }
    val latestIceServers by rememberUpdatedState(iceServersJson)
    LaunchedEffect(Unit) {
        try {
            iceServersJson = chatViewModel.fetchIceServersJson()
        } finally {
            iceServersLoaded = true
        }
    }

    fun finish(sendHangup: Boolean = true) {
        if (ended) return
        ended = true
        if (sendHangup) {
            chatViewModel.sendCallSignal(peerId, "hangup", JSONObject(), callId, callTypeStr, channel)
        }
        val cid = callId.toLongOrNull() ?: 0L
        if (cid > 0L) {
            chatViewModel.endCallAsync(cid)
        }
        CallSession.clearIncoming(callId)
        CallSession.markCallActive(false)
        com.ghassanstore.app.data.websocket.CallForegroundService.stop(context.applicationContext)
        onEndCall()
    }

    val requiredPerms = if (isVideo) {
        arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
    } else {
        arrayOf(Manifest.permission.RECORD_AUDIO)
    }
    var permGranted by remember {
        mutableStateOf(
            requiredPerms.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permGranted = results.values.all { it }
    }
    LaunchedEffect(Unit) {
        if (!permGranted) permissionLauncher.launch(requiredPerms)
        CallSession.markCallActive(true)
    }
    LaunchedEffect(permGranted) {
        if (permGranted) {
            com.ghassanstore.app.data.websocket.CallForegroundService.start(context.applicationContext, isVideo)
        }
    }

    val bridge: CallJavascriptBridge = remember<CallJavascriptBridge> {
        CallJavascriptBridge(
            onSignal = { type, payload ->
                scope.launch {
                    val obj = try {
                        if (type == "candidate") JSONObject(payload)
                        else JSONObject().put("sdp", payload)
                    } catch (_: Exception) {
                        JSONObject()
                    }
                    chatViewModel.sendCallSignal(peerId, type, obj, callId, callTypeStr, channel)
                }
            },
            onConnected = { scope.launch { connected = true } },
            onStateChange = { state ->
                Log.d("CallWeb", "RTC state=$state")
                if (state == "connected") scope.launch { connected = true }
            },
            onCallEnded = { scope.launch { finish(sendHangup = false) } }
        )
    }

    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    val origin = request.origin?.toString().orEmpty()
                    if (!origin.startsWith("file://")) {
                        request.deny()
                        return
                    }
                    val allowed = request.resources.filter {
                        it == PermissionRequest.RESOURCE_AUDIO_CAPTURE ||
                            (isVideo && it == PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                    }.toTypedArray()
                    if (allowed.isNotEmpty()) {
                        request.grant(allowed)
                    } else {
                        request.deny()
                    }
                }

                override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                    Log.d("CallWeb", "${consoleMessage.lineNumber()}: ${consoleMessage.message()}")
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    view?.evaluateJavascript(
                        "window.CallConfig={video:$isVideo,initiator:${!isIncoming},iceServers:$latestIceServers}; if(window.startCall) window.startCall();",
                        null
                    )
                    pageLoaded = true
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
            }
            installCallJavascriptBridge(this, bridge)
        }
    }

    LaunchedEffect(webView, permGranted, iceServersLoaded) {
        if (permGranted && iceServersLoaded && webView.url.isNullOrBlank()) {
            webView.loadUrl("file:///android_asset/call.html")
        }
    }

    LaunchedEffect(webView, pageLoaded) {
        if (!pageLoaded) return@LaunchedEffect
        CallSession.drainPendingSignals(callId).forEach { sig ->
            val js = "window.onCallSignal(${JSONObject.quote(sig.signalType)}, ${JSONObject.quote(sig.payload.toString())});"
            webView.evaluateJavascript(js, null)
        }
        CallSession.signals.collect { sig ->
            if (sig.callId == callId) {
                val js = "window.onCallSignal(${JSONObject.quote(sig.signalType)}, ${JSONObject.quote(sig.payload.toString())});"
                webView.evaluateJavascript(js, null)
            }
        }
    }

    LaunchedEffect(permGranted, pageLoaded) {
        if (!permGranted || !pageLoaded) return@LaunchedEffect
        delay(45_000)
        if (!connected && !ended) finish()
    }

    LaunchedEffect(connected) {
        if (!connected) return@LaunchedEffect
        while (true) {
            delay(1000)
            elapsedSeconds++
        }
    }

    DisposableEffect(webView) {
        onDispose {
            try { webView.evaluateJavascript("if(window.hangup) window.hangup();", null) } catch (_: Exception) {}
            if (!ended) {
                ended = true
                chatViewModel.sendCallSignal(peerId, "hangup", JSONObject(), callId, callTypeStr, channel)
                val cid = callId.toLongOrNull() ?: 0L
                if (cid > 0L) chatViewModel.endCallAsync(cid)
                CallSession.clearIncoming(callId)
            }
            CallSession.markCallActive(false)
            com.ghassanstore.app.data.websocket.CallForegroundService.stop(context.applicationContext)
            webView.post {
                try { webView.destroy() } catch (_: Exception) {}
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (permGranted) {
            AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = Localization.getString("call_permission_required", lang),
                    color = Color.White
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = { permissionLauncher.launch(requiredPerms) }) {
                    Text(Localization.getString("accept_call", lang))
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(210.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)
                    )
                )
        )
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 52.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .background(
                        Brush.linearGradient(
                            listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
                        ),
                        CircleShape
                    )
                    .border(2.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = peerInitial,
                    color = Color.White,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = peerName,
                color = Color.White,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = when {
                    connected -> String.format(java.util.Locale.US, "%02d:%02d", elapsedSeconds / 60, elapsedSeconds % 60)
                    isIncoming -> Localization.getString(if (isVideo) "video_call" else "voice_call", lang)
                    else -> Localization.getString("calling", lang)
                },
                color = Color.White.copy(alpha = 0.75f),
                style = MaterialTheme.typography.bodyMedium
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(170.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f))
                    )
                )
        )
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 40.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .then(
                        if (muted) Modifier.background(MaterialTheme.colorScheme.error, CircleShape)
                        else Modifier.liquidGlass(CircleShape, LocalAppColors.current.glassFillStrong)
                    )
                    .clickable {
                        muted = !muted
                        webView.evaluateJavascript("window.toggleMute()", null)
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(if (muted) Icons.Default.MicOff else Icons.Default.Mic, contentDescription = null, tint = Color.White)
            }
            if (isVideo) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .then(
                            if (camOn) Modifier.liquidGlass(CircleShape, LocalAppColors.current.glassFillStrong)
                            else Modifier.background(MaterialTheme.colorScheme.error, CircleShape)
                        )
                        .clickable {
                            camOn = !camOn
                            webView.evaluateJavascript("window.toggleCam()", null)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(if (camOn) Icons.Default.Videocam else Icons.Default.VideocamOff, contentDescription = null, tint = Color.White)
                }
            }
            FloatingActionButton(
                onClick = { finish() },
                shape = CircleShape,
                containerColor = Color(0xFFDC2626),
                contentColor = Color.White,
                modifier = Modifier.size(64.dp)
            ) {
                Icon(Icons.Default.CallEnd, contentDescription = Localization.getString("end_call", lang))
            }
        }
    }
}

@Composable
fun IncomingCallOverlay(
    lang: AppLanguage,
    onAccept: (CallSession.Incoming) -> Unit,
) {
    val chatViewModel: ChatViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    val incoming by CallSession.incoming.collectAsStateWithLifecycle()
    val session = incoming ?: return
    val scope = rememberCoroutineScope()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        Card(
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.glassFillStrong),
            border = androidx.compose.foundation.BorderStroke(1.dp, LocalAppColors.current.glassBorder)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
                            ),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = session.peerInitial,
                        color = Color.White,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = session.peerName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onBackground
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = Localization.getString(if (session.isVideo) "video_call" else "voice_call", lang),
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalAppColors.current.onSurfaceMuted
                )
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Box(
                        modifier = Modifier
                            .size(60.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.error)
                            .clickable {
                                scope.launch {
                                    chatViewModel.respondCall(session.callId.toLongOrNull() ?: 0L, "decline")
                                    CallSession.clearIncoming(session.callId)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.CallEnd, contentDescription = Localization.getString("decline_call", lang), tint = Color.White)
                    }
                    Box(
                        modifier = Modifier
                            .size(60.dp)
                            .clip(CircleShape)
                            .background(LocalAppColors.current.success)
                            .clickable {
                                scope.launch {
                                    val ok = chatViewModel.respondCall(session.callId.toLongOrNull() ?: 0L, "accept")
                                    CallSession.clearIncoming(session.callId)
                                    // Only enter the call screen if the backend accepted
                                    // (expired/rejected calls stay on the current screen).
                                    if (ok) onAccept(session)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Call, contentDescription = Localization.getString("accept_call", lang), tint = Color.White)
                    }
                }
            }
        }
    }
}
