package com.example.ui.screens

import android.Manifest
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.data.websocket.CallSession
import com.example.ui.viewmodel.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 1-1 call screen backed by a WebView running a small RTCPeerConnection
 * script (assets/call.html). The Rust backend only forwards signaling
 * frames over the chat WebSocket; media flows peer-to-peer, so there is
 * no media load on our server and no native RTC library in the APK.
 */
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
    var muted by remember { mutableStateOf(false) }
    var camOn by remember { mutableStateOf(isVideo) }

    fun finish(sendHangup: Boolean = true) {
        if (ended) return
        ended = true
        if (sendHangup) {
            chatViewModel.sendCallSignal(peerId, "hangup", JSONObject(), callId, callTypeStr, channel)
        }
        scope.launch { chatViewModel.endCall(callId.toLongOrNull() ?: 0L) }
        CallSession.clearIncoming(callId)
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
    }

    val bridge = remember {
        object {
            @JavascriptInterface
            fun signal(type: String, payload: String) {
                scope.launch {
                    val obj = try {
                        if (type == "candidate") JSONObject(payload)
                        else JSONObject().put("sdp", payload)
                    } catch (_: Exception) {
                        JSONObject()
                    }
                    if (type == "answer") connected = true
                    chatViewModel.sendCallSignal(peerId, type, obj, callId, callTypeStr, channel)
                }
            }

            @JavascriptInterface
            fun callEnded() {
                scope.launch { finish(sendHangup = false) }
            }
        }
    }

    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    request.grant(request.resources)
                }

                override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                    Log.d("CallWeb", "${consoleMessage.lineNumber()}: ${consoleMessage.message()}")
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    view?.evaluateJavascript(
                        "window.CallConfig={video:$isVideo,initiator:${!isIncoming}}; if(window.startCall) window.startCall();",
                        null
                    )
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
            }
            addJavascriptInterface(bridge, "AndroidBridge")
            loadUrl("file:///android_asset/call.html")
        }
    }

    LaunchedEffect(webView) {
        CallSession.signals.collect { sig ->
            if (sig.callId == callId) {
                if (sig.signalType == "answer") connected = true
                val js = "window.onCallSignal(${JSONObject.quote(sig.signalType)}, ${JSONObject.quote(sig.payload.toString())});"
                webView.evaluateJavascript(js, null)
            }
        }
    }

    LaunchedEffect(Unit) {
        delay(45_000)
        if (!connected && !ended) finish()
    }

    DisposableEffect(webView) {
        onDispose {
            try { webView.destroy() } catch (_: Exception) {}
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

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = peerName,
                color = Color.White,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (connected) peerName else Localization.getString("calling", lang),
                color = Color.White.copy(alpha = 0.75f),
                style = MaterialTheme.typography.bodyMedium
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FloatingActionButton(
                onClick = {
                    muted = !muted
                    webView.evaluateJavascript("window.toggleMute()", null)
                },
                shape = CircleShape,
                modifier = Modifier.size(56.dp)
            ) {
                Icon(if (muted) Icons.Default.MicOff else Icons.Default.Mic, contentDescription = null)
            }
            if (isVideo) {
                FloatingActionButton(
                    onClick = {
                        camOn = !camOn
                        webView.evaluateJavascript("window.toggleCam()", null)
                    },
                    shape = CircleShape,
                    modifier = Modifier.size(56.dp)
                ) {
                    Icon(if (camOn) Icons.Default.Videocam else Icons.Default.VideocamOff, contentDescription = null)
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
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = session.peerName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = Localization.getString(if (session.isVideo) "video_call" else "voice_call", lang),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                chatViewModel.respondCall(session.callId.toLongOrNull() ?: 0L, "decline")
                                CallSession.clearIncoming(session.callId)
                            }
                        }
                    ) {
                        Text(Localization.getString("decline_call", lang))
                    }
                    Button(
                        onClick = {
                            scope.launch {
                                chatViewModel.respondCall(session.callId.toLongOrNull() ?: 0L, "accept")
                                CallSession.clearIncoming(session.callId)
                                onAccept(session)
                            }
                        }
                    ) {
                        Text(Localization.getString("accept_call", lang))
                    }
                }
            }
        }
    }
}
