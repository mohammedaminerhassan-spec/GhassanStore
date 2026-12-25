package com.ghassanstore.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Publish
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghassanstore.app.core.localization.AppLanguage
import com.ghassanstore.app.core.localization.Localization
import com.ghassanstore.app.core.util.isValidNormalizedPhone
import com.ghassanstore.app.core.util.normalizeMoroccanPhone
import com.ghassanstore.app.ui.components.GsTextField
import com.ghassanstore.app.ui.components.PrimaryButton
import com.ghassanstore.app.ui.components.liquidGlass
import com.ghassanstore.app.ui.theme.BrandLight
import com.ghassanstore.app.ui.theme.LocalAppColors
import com.ghassanstore.app.ui.viewmodel.AuthViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Password reset in a single glass card that slides between steps:
 * 1) identifier (email or phone, one field)  2) OTP code  3) new password.
 */
@Composable
fun ForgotPasswordScreen(
    email: String = "",
    authViewModel: AuthViewModel,
    onBack: () -> Unit = {},
    onResetComplete: () -> Unit = {}
) {
    var step by rememberSaveable { mutableIntStateOf(1) }
    var emailMode by rememberSaveable { mutableStateOf(true) }
    var identifier by rememberSaveable(email) { mutableStateOf(email) }
    var otp by rememberSaveable { mutableStateOf("") }
    var newPassword by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    var otpErrorTrigger by remember { mutableIntStateOf(0) }
    var resendSeconds by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val authLoading by authViewModel.isLoading.collectAsStateWithLifecycle()
    val resetResult by authViewModel.passwordResetResult.collectAsStateWithLifecycle()
    val updateResult by authViewModel.passwordUpdateResult.collectAsStateWithLifecycle()
    val authError by authViewModel.error.collectAsStateWithLifecycle()

    LaunchedEffect(resetResult) {
        if (resetResult == true && step == 1) {
            step = 2
            resendSeconds = 60
        }
    }
    LaunchedEffect(updateResult) {
        if (updateResult != null) {
            busy = false
            if (updateResult == true && step == 3) {
                step = 4
            }
        }
    }
    LaunchedEffect(resendSeconds) {
        if (resendSeconds > 0) {
            delay(1000)
            resendSeconds--
        }
    }

    fun resolvedIdentifier(): String =
        if (emailMode) identifier.trim().lowercase() else normalizeMoroccanPhone(identifier)

    fun sendCode() {
        val value = identifier.trim()
        if (value.isEmpty()) {
            localError = "أدخل البريد الإلكتروني أو رقم الهاتف"
            return
        }
        if (emailMode) {
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(value).matches()) {
                localError = Localization.getString("error_invalid_email", lang)
                return
            }
        } else if (!isValidNormalizedPhone(normalizeMoroccanPhone(value))) {
            localError = "رقم الهاتف غير صحيح. أدخل رقماً مغربياً من 9 أرقام يبدأ بـ6 أو 7"
            return
        }
        localError = null
        authViewModel.requestPasswordReset(resolvedIdentifier())
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF07001A), Color(0xFF0D0424), Color(0xFF150830))
                )
            )
    ) {
        Box(
            modifier = Modifier
                .size(340.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.radialGradient(listOf(Color(0xFF7C3AED).copy(alpha = 0.20f), Color.Transparent)),
                    CircleShape
                )
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = {
                    if (step > 1 && step < 4) step-- else onBack()
                }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = Localization.getString("back", lang), tint = Color.White)
                }
            }
            Spacer(Modifier.height(8.dp))

            // Glass card containing all steps.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(RoundedCornerShape(28.dp), LocalAppColors.current.glassFillStrong)
                    .padding(24.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    // Step dots
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        for (i in 1..3) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (step >= i) BrandLight else Color.White.copy(alpha = 0.25f)
                                    )
                            )
                            if (i < 3) Spacer(Modifier.size(6.dp))
                        }
                    }

                    AnimatedContent(
                        targetState = step,
                        transitionSpec = {
                            val forward = targetState > initialState
                            (slideInHorizontally(
                                initialOffsetX = { full -> if (forward) full else -full / 3 },
                                animationSpec = tween(320)
                            ) + fadeIn(animationSpec = tween(220))) togetherWith
                                (slideOutHorizontally(
                                    targetOffsetX = { full -> if (forward) -full / 3 else full },
                                    animationSpec = tween(300)
                                ) + fadeOut(animationSpec = tween(180)))
                        },
                        label = "forgot_step"
                    ) { currentStep ->
                        when (currentStep) {
                            1 -> {
                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Text(
                                        Localization.getString("forgot_password", lang),
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )
                                    Text(
                                        "سنرسل رمز التحقق إلى بريدك الإلكتروني المرتبط بالحساب.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.75f)
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        FilterChip(
                                            selected = emailMode,
                                            onClick = { emailMode = true },
                                            label = { Text("البريد الإلكتروني") }
                                        )
                                        FilterChip(
                                            selected = !emailMode,
                                            onClick = { emailMode = false },
                                            label = { Text("رقم الهاتف") }
                                        )
                                    }
                                    GsTextField(
                                        value = identifier,
                                        onValueChange = {
                                            identifier = it
                                            localError = null
                                        },
                                        label = if (emailMode) "البريد الإلكتروني" else "رقم الهاتف",
                                        placeholder = if (emailMode) "example@gmail.com" else "06 XX XX XX XX",
                                        leadingIcon = if (emailMode) Icons.Filled.Email else Icons.Filled.Phone,
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = if (emailMode) KeyboardType.Email else KeyboardType.Phone
                                        )
                                    )
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(AppLanguage.entries.toList()) { language ->
                                            FilterChip(
                                                selected = lang == language,
                                                onClick = { authViewModel.setLanguage(language) },
                                                label = { Text(language.displayName) }
                                            )
                                        }
                                    }
                                    PrimaryButton(
                                        text = "إرسال الرمز",
                                        onClick = { sendCode() },
                                        enabled = !authLoading,
                                        icon = Icons.Filled.Publish,
                                        isLoading = authLoading,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                            2 -> {
                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Text(
                                        "رمز التحقق",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )
                                    Text(
                                        "أدخل الرمز المرسل إلى $identifier",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.75f)
                                    )
                                    OtpBoxes(
                                        otp = otp,
                                        onOtpChange = { otp = it; localError = null },
                                        enabled = !busy,
                                        errorTrigger = otpErrorTrigger,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OtpResendRow(
                                        secondsLeft = resendSeconds,
                                        isLoading = authLoading,
                                        onResend = {
                                            resendSeconds = 60
                                            authViewModel.requestPasswordReset(resolvedIdentifier())
                                        }
                                    )
                                    PrimaryButton(
                                        text = "تأكيد الرمز",
                                        onClick = {
                                            if (otp.length == 6 && !busy) {
                                                busy = true
                                                scope.launch {
                                                    try {
                                                        val ok = authViewModel.verifyPasswordReset(resolvedIdentifier(), otp)
                                                        if (ok) {
                                                            step = 3
                                                        } else {
                                                            otpErrorTrigger++
                                                        }
                                                    } finally {
                                                        busy = false
                                                    }
                                                }
                                            }
                                        },
                                        enabled = otp.length == 6 && !busy,
                                        icon = Icons.Filled.CheckCircle,
                                        isLoading = busy,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    TextButton(
                                        onClick = { step = 1 },
                                        modifier = Modifier.align(Alignment.CenterHorizontally)
                                    ) {
                                        Text("تغيير البريد أو رقم الهاتف", color = BrandLight)
                                    }
                                }
                            }
                            3 -> {
                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Text(
                                        "كلمة مرور جديدة",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )
                                    GsTextField(
                                        value = newPassword,
                                        onValueChange = { newPassword = it; localError = null },
                                        label = "كلمة المرور الجديدة",
                                        leadingIcon = Icons.Filled.Lock,
                                        isPassword = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                                    )
                                    GsTextField(
                                        value = confirmPassword,
                                        onValueChange = { confirmPassword = it; localError = null },
                                        label = "تأكيد كلمة المرور",
                                        leadingIcon = Icons.Filled.Lock,
                                        isPassword = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                                    )
                                    PrimaryButton(
                                        text = "حفظ كلمة المرور",
                                        onClick = {
                                            when {
                                                newPassword.length < 8 -> localError = Localization.getString("error_weak_password", lang)
                                                newPassword != confirmPassword -> localError = "كلمتا المرور غير متطابقتين"
                                                !busy -> {
                                                    busy = true
                                                    localError = null
                                                    authViewModel.updatePassword(resolvedIdentifier(), newPassword)
                                                }
                                            }
                                        },
                                        enabled = !busy && !authLoading,
                                        icon = Icons.Filled.Lock,
                                        isLoading = busy || authLoading,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                            else -> {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(
                                        Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = BrandLight,
                                        modifier = Modifier.size(72.dp)
                                    )
                                    Text(
                                        "تم تغيير كلمة المرور بنجاح",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        textAlign = TextAlign.Center
                                    )
                                    PrimaryButton(
                                        text = Localization.getString("sign_in", lang),
                                        onClick = onResetComplete,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    val shownError = localError ?: authError?.takeIf { step in 2..3 }
                    if (shownError != null) {
                        Text(
                            shownError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}
