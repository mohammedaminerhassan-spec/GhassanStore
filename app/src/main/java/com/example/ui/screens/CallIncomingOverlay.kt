package com.example.ui.screens
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.example.core.localization.AppLanguage
import com.example.data.calls.CallRepository
import com.example.data.calls.CallSessionManager
import com.example.data.calls.CallSessionManager.Session
import com.example.ui.navigation.Screen
import com.example.ui.theme.BrandLight
import kotlinx.coroutines.launch
fun dismissCallNotification(context: Context, callId: Long?) {
    if (callId != null && callId > 0) {
        try {
            NotificationManagerCompat.from(context).cancel(
                com.example.data.push.MyFirebaseMessagingService.callTag(callId), 0
            )
        } catch (_: Exception) {}
    }
}
@Composable
fun CallIncomingOverlay(
    lang: AppLanguage,
    navController: NavHostController,
    onOpenCall: (Session) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session by CallSessionManager.session.collectAsStateWithLifecycle()
    val state by CallSessionManager.state.collectAsStateWithLifecycle()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val isOnCallScreen = currentRoute == Screen.VoiceCall.route || currentRoute == Screen.VideoCall.route
    val currentSession = session
    val show = currentSession != null && !currentSession.isOutgoing &&
        state == CallSessionManager.State.RINGING && !isOnCallScreen
    var autoHandledCallId by remember { mutableStateOf<Long?>(null) }
    var responding by remember(currentSession?.callId) { mutableStateOf(false) }
    val currentCallIdForEffect = currentSession?.callId
    LaunchedEffect(currentCallIdForEffect) {
        val s = session ?: return@LaunchedEffect
        if (s.autoAccept && autoHandledCallId != s.callId) {
            autoHandledCallId = s.callId
            dismissCallNotification(context, s.callId)
            scope.launch {
                responding = true
                try {
                    kotlinx.coroutines.withTimeoutOrNull(3_000) {
                        CallRepository.respond(s.callId, accept = true)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    responding = false
                }
                onOpenCall(s)
            }
        }
    }
    val current = session
    AnimatedVisibility(
        visible = show,
        enter = fadeIn() + scaleIn(initialScale = 0.95f),
        exit = fadeOut()
    ) {
        // Hosted inside the visible content so the pulse/ring animations only
        // run while an incoming call is actually on screen.
        val infiniteTransition = rememberInfiniteTransition(label = "incoming_pulse")
        val pulse by infiniteTransition.animateFloat(
            initialValue = 1f,
            targetValue = 1.1f,
            animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "pulse"
        )
        val ringScale by infiniteTransition.animateFloat(
            initialValue = 0.8f,
            targetValue = 1.6f,
            animationSpec = infiniteRepeatable(tween(1600), RepeatMode.Restart),
            label = "ring"
        )
        val ringAlpha by infiniteTransition.animateFloat(
            initialValue = 0.5f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(tween(1600), RepeatMode.Restart),
            label = "ring_alpha"
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xEE060618))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(Color(0xFF2A0A5E), Color(0xFF060618)),
                            radius = 1100f
                        )
                    )
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(24.dp)
            ) {
                Spacer(Modifier.weight(1f))
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(190.dp)
                            .scale(ringScale)
                            .alpha(ringAlpha)
                            .background(BrandLight.copy(alpha = 0.18f), CircleShape)
                    )
                    Box(
                        modifier = Modifier
                            .scale(pulse)
                            .size(120.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(listOf(Color(0xFFAB3CF7), Color(0xFF7C3AED)))
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!current?.peerAvatar.isNullOrBlank()) {
                            coil3.compose.AsyncImage(
                                model = current?.peerAvatar,
                                contentDescription = null,
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                text = current?.peerInitial ?: "?",
                                color = Color.White,
                                fontSize = 46.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                }
                Spacer(Modifier.height(26.dp))
                Text(
                    text = current?.peerName ?: "...",
                    color = Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (current?.callType == "video") "مكالمة فيديو واردة" else "مكالمة صوتية واردة",
                    color = BrandLight.copy(alpha = 0.9f),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.weight(1.2f))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IncomingActionButton(
                        icon = Icons.Default.CallEnd,
                        label = "رفض",
                        color = Color(0xFFFF4D4D),
                        enabled = !responding,
                        onClick = {
                            val c = current ?: return@IncomingActionButton
                            if (responding) return@IncomingActionButton
                            responding = true
                            dismissCallNotification(context, c.callId)
                            scope.launch {
                                try {
                                    kotlinx.coroutines.withTimeoutOrNull(3_000) {
                                        CallRepository.respond(c.callId, accept = false)
                                    }
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                } finally {
                                    responding = false
                                }
                                // Clear only after the decline was attempted:
                                // clearing first left the peer ringing on
                                // slow/failed responses.
                                CallSessionManager.clear()
                            }
                        }
                    )
                    var accepted by remember(current?.callId) { mutableStateOf(false) }
                    IncomingActionButton(
                        icon = if (current?.callType == "video") Icons.Default.Videocam else Icons.Default.Call,
                        label = if (current?.callType == "video") "قبول بالفيديو" else "قبول",
                        color = Color(0xFF22C55E),
                        enabled = !responding && !accepted,
                        onClick = {
                            if (accepted || responding) return@IncomingActionButton
                            val c = current ?: return@IncomingActionButton
                            accepted = true
                            responding = true
                            dismissCallNotification(context, c.callId)
                            scope.launch {
                                try {
                                    kotlinx.coroutines.withTimeoutOrNull(3_000) {
                                        CallRepository.respond(c.callId, accept = true)
                                    }
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                } finally {
                                    responding = false
                                }
                                onOpenCall(c)
                            }
                        }
                    )
                }
                Spacer(Modifier.height(44.dp))
            }
        }
    }
}
@Composable
private fun IncomingActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    color: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val interactionSource = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(
                            color.copy(alpha = if (enabled) 1f else 0.4f),
                            color.copy(alpha = if (enabled) 0.7f else 0.3f)
                        )
                    )
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    onClick = onClick
                )
                .semantics {
                    contentDescription = label
                    role = Role.Button
                    if (!enabled) disabled()
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(30.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(label, color = Color.White.copy(alpha = if (enabled) 0.8f else 0.45f), fontSize = 12.sp)
    }
}
fun hasCallPermissions(context: Context, video: Boolean): Boolean {
    val audio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    if (!video) return audio
    val camera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    return audio && camera
}
