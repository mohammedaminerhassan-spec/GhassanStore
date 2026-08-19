package com.example.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.viewmodel.AuthViewModel
import kotlinx.coroutines.launch

// Brand colours (mirror LoginScreen palette)
private val FpPurple = Color(0xFF8B5CF6)
private val FpPurpleDeep = Color(0xFF7C3AED)
private val FpFieldBg = Color(0x35000000)
private val FpStroke = Color.White.copy(alpha = 0.28f)

@Composable
fun ForgotPasswordFlow(
    step: Int,
    email: String,
    onEmailChange: (String) -> Unit,
    onStepChange: (Int) -> Unit,
    authViewModel: AuthViewModel,
    onBackToLogin: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val isLoading by authViewModel.isLoading.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {

        // ── Header row: back + title + step pill ──────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Back button
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1A1730))
                    .border(1.dp, FpStroke, CircleShape)
                    .clickable(MutableInteractionSource(), null) { onBackToLogin() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }

            // Title
            Text(
                text = "استعادة الحساب",
                color = Color.White,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 16.sp
            )

            // Step pill (e.g. "1 / 2")
            if (step < 3) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(FpPurple.copy(alpha = 0.18f))
                        .border(1.dp, FpPurple.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "$step / 2",
                        color = FpPurple,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Spacer(Modifier.size(40.dp))
            }
        }

        Spacer(Modifier.height(20.dp))

        // ── Step indicator dots ──────────────────────────────────────────────
        if (step < 3) {
            FpStepDots(currentStep = step)
            Spacer(Modifier.height(22.dp))
        }

        // ── Step content ─────────────────────────────────────────────────────
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                fadeIn(tween(300)) + slideInHorizontally(tween(300)) { it / 3 } togetherWith
                        fadeOut(tween(200)) + slideOutHorizontally(tween(200)) { -it / 3 }
            },
            label = "fp_step"
        ) { currentStep ->
            when (currentStep) {
                1 -> FpStepEmail(
                    email = email,
                    onEmailChange = onEmailChange,
                    isLoading = isLoading,
                    onSend = {
                        val targetEmail = email.trim()
                        if (targetEmail.isEmpty() || !targetEmail.contains("@")) {
                            android.widget.Toast.makeText(
                                context,
                                "الرجاء إدخال بريد إلكتروني صحيح",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                            return@FpStepEmail
                        }
                        coroutineScope.launch {
                            val ok = authViewModel.requestPasswordReset(targetEmail)
                            if (ok) {
                                android.widget.Toast.makeText(
                                    context,
                                    "تم إرسال رابط إعادة تعيين كلمة المرور إلى بريدك الإلكتروني",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                                onStepChange(2)
                            } else {
                                android.widget.Toast.makeText(
                                    context,
                                    "لا يوجد حساب مرتبط بهذا البريد. يرجى التحقق من البريد.",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                )

                2 -> FpStepCheckEmail(onBackToLogin = onBackToLogin)
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Step dots indicator
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun FpStepDots(currentStep: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        (1..2).forEach { s ->
            val isActive = s == currentStep
            val isPast = s < currentStep
            Box(
                modifier = Modifier
                    .height(6.dp)
                    .width(if (isActive) 28.dp else 8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        when {
                            isActive -> Brush.horizontalGradient(listOf(Color(0xFFAB3CF7), FpPurpleDeep))
                            isPast -> Brush.horizontalGradient(listOf(FpPurple.copy(alpha = 0.5f), FpPurple.copy(alpha = 0.5f)))
                            else -> Brush.horizontalGradient(listOf(Color(0xFF2A2350), Color(0xFF2A2350)))
                        }
                    )
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Step 1: Enter email
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun FpStepEmail(
    email: String,
    onEmailChange: (String) -> Unit,
    isLoading: Boolean,
    onSend: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Icon circle
        Box(
            modifier = Modifier
                .size(70.dp)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(FpPurpleDeep.copy(alpha = 0.4f), Color(0xFF1A1730)))),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Email, null, tint = FpPurple, modifier = Modifier.size(34.dp))
        }

        Text("أدخل بريدك الإلكتروني", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text(
            "سنرسل لك رابطاً لإعادة تعيين كلمة المرور",
            color = Color(0xFF9090AA),
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(4.dp))

        FpOutlinedField(
            value = email,
            onValueChange = onEmailChange,
            placeholder = "البريد الإلكتروني",
            leadingIcon = {
                Icon(Icons.Default.Email, null, tint = FpPurple.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
            }
        )

        Spacer(Modifier.height(6.dp))

        FpPrimaryButton(text = "إرسال رابط إعادة التعيين", isLoading = isLoading, onClick = onSend)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Step 2: Check your email (Firebase sends a password-reset link)
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun FpStepCheckEmail(onBackToLogin: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(70.dp)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(FpPurpleDeep.copy(alpha = 0.4f), Color(0xFF1A1730)))),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Email, null, tint = FpPurple, modifier = Modifier.size(34.dp))
        }

        Text("تحقق من بريدك الإلكتروني", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text(
            "لقد أرسلنا رابط إعادة تعيين كلمة المرور إلى بريدك الإلكتروني.\nافتح الرابط، اختر كلمة مرور جديدة، ثم عد وسجّل الدخول.",
            color = Color(0xFF9090AA),
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(6.dp))

        FpPrimaryButton(text = "العودة لتسجيل الدخول", isLoading = false, onClick = onBackToLogin)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Shared: Outlined text field for forgot-password steps
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun FpOutlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth().height(58.dp),
        placeholder = { Text(placeholder, color = Color.White.copy(alpha = 0.65f), fontSize = 14.sp) },
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        visualTransformation = visualTransformation,
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = FpPurple.copy(alpha = 0.65f),
            unfocusedBorderColor = FpStroke,
            focusedContainerColor = FpFieldBg,
            unfocusedContainerColor = FpFieldBg,
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            cursorColor = FpPurple
        )
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// Shared: Primary purple gradient button
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun FpPrimaryButton(text: String, isLoading: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .shadow(
                elevation = 16.dp,
                shape = RoundedCornerShape(18.dp),
                ambientColor = FpPurple.copy(alpha = 0.45f),
                spotColor = FpPurpleDeep.copy(alpha = 0.35f)
            )
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.horizontalGradient(
                    if (isLoading)
                        listOf(Color(0xFF4C3A7A), Color(0xFF3D2D6B))
                    else
                        listOf(Color(0xFFAB3CF7), FpPurpleDeep, Color(0xFF6366F1))
                )
            )
            .clickable(MutableInteractionSource(), null, enabled = !isLoading) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.8f),
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(24.dp)
            )
        } else {
            Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}
