package com.example.ui.screens
import androidx.compose.animation.*
import androidx.compose.animation.core.*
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.ui.theme.*
import com.example.ui.viewmodel.EmailVerificationViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmailVerificationScreen(
    email: String,
    onVerificationSuccess: () -> Unit,
    onBack: () -> Unit,
    lang: AppLanguage = AppLanguage.ARABIC,
    viewModel: EmailVerificationViewModel = hiltViewModel()
) {
    var enteredCode by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    // Absolute resend deadline (epoch ms), saveable: rotation/process death
    // previously reset the 60s lockout, enabling resend spam, and a failed
    // resend started the lockout before the server confirmed anything.
    var resendAvailableAt by rememberSaveable(email) {
        mutableLongStateOf(System.currentTimeMillis() + 60_000L)
    }
    var resendTimer by remember { mutableIntStateOf(60) }
    var attempts by remember { mutableIntStateOf(0) }
    val canResend = resendTimer <= 0
    var verifying by remember { mutableStateOf(false) }
    var otpErrorTrigger by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val backInteractionSource = remember { MutableInteractionSource() }
    val resendInteractionSource = remember { MutableInteractionSource() }
    val backToLoginInteractionSource = remember { MutableInteractionSource() }
    LaunchedEffect(resendAvailableAt) {
        while (true) {
            val remainingMs = resendAvailableAt - System.currentTimeMillis()
            if (remainingMs <= 0) {
                resendTimer = 0
                break
            }
            resendTimer = ((remainingMs + 999) / 1000).toInt()
            delay(250)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF07001A), Color(0xFF0D0424), Color(0xFF110730))
                )
            )
    ) {
        Box(
            modifier = Modifier
                .size(360.dp)
                // Static ambient glow (no blur render layer — expensive).
                .offset(x = (-35).dp, y = 80.dp)
                .background(
                    Brush.radialGradient(listOf(Color(0xFF7C3AED).copy(alpha = 0.22f), Color.Transparent)),
                    CircleShape
                )
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(48.dp))
            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.06f))
                        .clickable { onBack() }
                        .semantics {
                            contentDescription = Localization.getString("back_to_login", lang)
                            role = Role.Button
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.height(24.dp))
            Box(
                modifier = Modifier
                    .size(100.dp)
                    .shadow(8.dp, CircleShape)
                    .background(
                        Brush.linearGradient(listOf(Color(0xFF7C3AED), Color(0xFF6366F1))),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.MarkEmailRead,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(48.dp)
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = Localization.getString("verify_email", lang),
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = Localization.getString("enter_verification_code", lang),
                fontSize = 13.sp,
                color = Color(0xFF8E8EA8),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = email,
                fontSize = 14.sp,
                color = BrandLight,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(32.dp))
            OtpBoxes(
                otp = enteredCode,
                onOtpChange = { digits ->
                    if (digits.length <= 6 && digits.all { it.isDigit() }) {
                        enteredCode = digits
                        error = null
                    }
                },
                enabled = !verifying,
                errorTrigger = otpErrorTrigger
            )
            val emailVerificationContext = androidx.compose.ui.platform.LocalContext.current
            LaunchedEffect(enteredCode) {
                if (enteredCode.length == 6 && !verifying) {
                    verifying = true
                    val ok = try {
                        viewModel.verifyEmail(email, enteredCode)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        verifying = false
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    verifying = false
                    if (ok) {
                        onVerificationSuccess()
                    } else {
                        otpErrorTrigger++
                        attempts++
                        // The VM collapses wrong-code and network failures
                        // into `false`; distinguish offline explicitly so
                        // the user isn't told their code is wrong when the
                        // request never reached the server.
                        error = if (!com.example.core.util.ConnectivityUtil.isOnline(emailVerificationContext)) {
                            Localization.getString("error_network", lang)
                                .takeIf { it != "error_network" }
                                ?: "لا يوجد اتصال بالإنترنت. تحقق من الشبكة وحاول مجدداً."
                        } else {
                            Localization.getString("verification_failed", lang)
                        }
                    }
                }
            }
            if (attempts > 0 && error != null) {
                Text(
                    text = "محاولات خاطئة: $attempts — تأكد من الرمز المُرسل لبريدك، أو اطلب رمزاً جديداً",
                    color = Color(0xFF8E8EA8),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            AnimatedVisibility(visible = error != null) {
                Text(
                    text = error ?: "",
                    color = Color(0xFFEF4444),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (canResend) Localization.getString("resend_code", lang)
                    else "${resendTimer}s",
                    color = if (canResend) BrandLight else Color(0xFF8E8EA8),
                    fontSize = 13.sp,
                    fontWeight = if (canResend) FontWeight.Bold else FontWeight.Normal,
                    modifier = if (canResend) Modifier.clickable(
                    ) {
                        // Lockout starts only after the server confirms the
                        // resend; a failed send leaves the action available.
                        scope.launch {
                            val ok = try {
                                viewModel.resendCode(email)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                            if (ok) {
                                attempts = 0
                                error = null
                                resendAvailableAt = System.currentTimeMillis() + 60_000L
                            } else {
                                error = Localization.getString("resend_failed", lang)
                                    .takeIf { it != "resend_failed" }
                                    ?: "تعذر إرسال الرمز، حاول مجدداً"
                            }
                        }
                    } else Modifier
                )
            }
            Spacer(Modifier.height(32.dp))
            Text(
                text = Localization.getString("back_to_login", lang),
                color = Color(0xFF8E8EA8),
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp).clickable(
                    interactionSource = backToLoginInteractionSource, indication = null
                ) { onBack() }
            )
        }
    }
}
