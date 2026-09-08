package com.example.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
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
    var resendTimer by remember { mutableIntStateOf(60) }
    var canResend by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Timer that restarts when resendTimer is reset to 60
    LaunchedEffect(resendTimer, canResend) {
        if (!canResend && resendTimer > 0) {
            while (resendTimer > 0) {
                delay(1000)
                resendTimer--
            }
            canResend = true
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "bg")
    val glowOffset by infiniteTransition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(6000, easing = LinearEasing), RepeatMode.Reverse),
        label = "glow"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF07001A), Color(0xFF0D0424), Color(0xFF110730))
                )
            )
    ) {
        // Ambient glow
        Box(
            modifier = Modifier
                .size(360.dp)
                .offset(x = (-60 + glowOffset * 50).dp, y = (60 + glowOffset * 40).dp)
                .blur(64.dp)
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

            // Back button
            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.06f))
                        .clickable(MutableInteractionSource(), null) { onBack() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }

            Spacer(Modifier.height(24.dp))

            // Icon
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

            // Code display
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (index in 0 until 6) {
                    val isFilled = index < enteredCode.length
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .shadow(3.dp, RoundedCornerShape(14.dp))
                            .background(
                                if (isFilled) Color(0xFF7C3AED).copy(alpha = 0.15f)
                                else Color.White.copy(alpha = 0.04f),
                                RoundedCornerShape(14.dp)
                            )
                            .border(
                                width = if (isFilled) 1.5.dp else 0.7.dp,
                                color = if (isFilled) BrandLight else Color.White.copy(alpha = 0.1f),
                                shape = RoundedCornerShape(14.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isFilled) enteredCode[index].toString() else "",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }
            }

            // Hidden text field for input
            TextField(
                value = enteredCode,
                onValueChange = { newValue ->
                    if (newValue.length <= 6 && newValue.all { it.isDigit() }) {
                        enteredCode = newValue
                        error = null
                        if (newValue.length == 6) {
                            scope.launch {
                                val ok = viewModel.verifyEmail(email, newValue)
                                if (ok) onVerificationSuccess()
                                else error = Localization.getString("verification_failed", lang)
                            }
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.dp)
                    .padding(0.dp),
                colors = TextFieldDefaults.colors(
                    focusedTextColor = Color.Transparent,
                    unfocusedTextColor = Color.Transparent,
                    cursorColor = Color.Transparent
                ),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true
            )

            // Make the code boxes clickable to focus
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .offset(y = (-56).dp)
                    .clickable(MutableInteractionSource(), null) { }
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Error
            AnimatedVisibility(visible = error != null) {
                Text(
                    text = error ?: "",
                    color = Color(0xFFEF4444),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            Spacer(Modifier.height(16.dp))

            // Resend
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
                    modifier = if (canResend) Modifier.clickable(MutableInteractionSource(), null) {
                        canResend = false
                        resendTimer = 60
                        // Root-cause fix: the button previously only reset the
                        // timer and never requested a new code from the server.
                        scope.launch {
                            val ok = viewModel.resendCode(email)
                            error = if (!ok) {
                                // No "resend_failed" key in Localization yet — fall
                                // back to Arabic instead of showing a raw key.
                                Localization.getString("resend_failed", lang)
                                    .takeIf { it != "resend_failed" }
                                    ?: "تعذر إرسال الرمز، حاول مجدداً"
                            } else null
                        }
                    } else Modifier
                )
            }

            Spacer(Modifier.height(32.dp))

            // Back to login
            Text(
                text = Localization.getString("back_to_login", lang),
                color = Color(0xFF8E8EA8),
                fontSize = 13.sp,
                modifier = Modifier.clickable(MutableInteractionSource(), null) { onBack() }
            )
        }
    }
}


