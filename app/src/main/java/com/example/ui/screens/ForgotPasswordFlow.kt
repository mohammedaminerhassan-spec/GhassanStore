package com.example.ui.screens
import android.app.Activity
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.util.ConnectivityUtil
import com.example.core.util.isValidNormalizedPhone
import com.example.core.util.normalizeMoroccanPhone
import com.example.data.repository.LoginResult
import com.example.ui.components.PrimaryButton
import com.example.ui.viewmodel.AuthViewModel
import com.google.firebase.FirebaseException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
private val FpPurple = Color(0xFF8B5CF6)
private val FpPurpleDeep = Color(0xFF7C3AED)
private val FpFieldBg = Color(0x35000000)
private val FpStroke = Color.White.copy(alpha = 0.28f)
@Composable
fun ForgotPasswordScreen(
    email: String = "",
    authViewModel: AuthViewModel,
    onBack: () -> Unit = {},
    onResetComplete: () -> Unit = {}
) {
    var step by rememberSaveable { mutableIntStateOf(1) }
    var currentEmail by remember(email) { mutableStateOf(email) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D0A20))
            .systemBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ForgotPasswordFlow(
                step = step,
                email = currentEmail,
                onEmailChange = { currentEmail = it },
                onStepChange = { step = it },
                authViewModel = authViewModel,
                onBackToLogin = onBack,
                onResetComplete = onResetComplete
            )
        }
    }
}
@Composable
fun ForgotPasswordFlow(
    step: Int,
    email: String,
    onEmailChange: (String) -> Unit,
    onStepChange: (Int) -> Unit,
    authViewModel: AuthViewModel,
    onBackToLogin: () -> Unit,
    onResetComplete: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLoading by authViewModel.isLoading.collectAsStateWithLifecycle()
    val loginResult by authViewModel.loginResult.collectAsStateWithLifecycle()
    val passwordResetResult by authViewModel.passwordResetResult.collectAsStateWithLifecycle()
    val passwordResetVerified by authViewModel.passwordResetVerified.collectAsStateWithLifecycle()
    val passwordUpdateResult by authViewModel.passwordUpdateResult.collectAsStateWithLifecycle()
    // Secrets (reset code + passwords) use plain remember: saved-state
    // bundles are persisted to disk by the system.
    var code by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    // verificationId is a plain string: survive rotation/process death so a
    // phone manual-confirm after recreation doesn't dead-end on a lost id.
    // ForceResendingToken is not parcelable/saveable — stays in memory.
    var verificationId by rememberSaveable { mutableStateOf<String?>(null) }
    var resendToken by remember { mutableStateOf<PhoneAuthProvider.ForceResendingToken?>(null) }
    var firebaseLoading by remember { mutableStateOf(false) }
    var otpErrorTrigger by remember { mutableStateOf(0) }
    var resendSeconds by remember { mutableIntStateOf(0) }
    var awaitingAutoLogin by remember { mutableStateOf(false) }
    // Once the password has actually been changed we must not depend on
    // passwordUpdateResult re-emitting: StateFlow conflates equal values, so a
    // second "true" would never reach the effect and the retry would be dead.
    var passwordChanged by remember { mutableStateOf(false) }
    val backButtonInteractionSource = remember { MutableInteractionSource() }
    val busy = isLoading || firebaseLoading
    val identifier = email.trim()
    fun toast(msg: String, long: Boolean = false) {
        Toast.makeText(context, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }
    LaunchedEffect(resendSeconds) {
        if (resendSeconds > 0) {
            delay(1000)
            resendSeconds = (resendSeconds - 1).coerceAtLeast(0)
        }
    }
    LaunchedEffect(loginResult) {
        if (!awaitingAutoLogin || loginResult == null) return@LaunchedEffect
        if (loginResult == LoginResult.SUCCESS) {
            awaitingAutoLogin = false
            Toast.makeText(context, "تمت استعادة حسابك بنجاح ✓", Toast.LENGTH_LONG).show()
            onResetComplete()
        } else {
            // Never leave the flow stuck on "جاري تسجيل الدخول...". Release the
            // button so the user can retry instead of restarting the whole flow.
            awaitingAutoLogin = false
            toast("تعذر تسجيل الدخول تلقائياً بعد تغيير كلمة المرور. اضغط استعادة للمحاولة مجدداً.", true)
        }
    }
    // Watchdog: loginWithEmail swallows its own exceptions and may never emit
    // a result, so never leave the restore button stuck in "logging in".
    LaunchedEffect(awaitingAutoLogin) {
        if (!awaitingAutoLogin) return@LaunchedEffect
        delay(20_000)
        if (awaitingAutoLogin) {
            awaitingAutoLogin = false
            toast("تعذر تسجيل الدخول تلقائياً. اضغط استعادة للمحاولة مجدداً.", true)
        }
    }
    LaunchedEffect(passwordResetResult) {
        if (passwordResetResult == true) {
            toast("تم إرسال رمز الاستعادة إلى بريدك الإلكتروني", true)
            resendSeconds = 60
            verificationId = null
            onStepChange(2)
        } else if (passwordResetResult == false) {
            toast("تعذر إرسال الرمز حالياً. حاول مرة أخرى لاحقاً.", true)
        }
    }
    LaunchedEffect(passwordResetVerified) {
        if (passwordResetVerified == true) {
            onStepChange(3)
        } else if (passwordResetVerified == false) {
            otpErrorTrigger++
            toast("الرمز غير صحيح أو منتهي الصلاحية", true)
        }
    }
    LaunchedEffect(passwordUpdateResult) {
        if (passwordUpdateResult == true) {
            passwordChanged = true
            toast("تم تغيير كلمة المرور، جاري تسجيل الدخول...", true)
            awaitingAutoLogin = true
            val target = email.trim()
            val backendId = if (target.contains('@')) {
                target
            } else {
                try { normalizeMoroccanPhone(target) } catch (_: Exception) { target }
            }
            // Clear the previous result first: loginWithEmail does not reset it,
            // and an equal result would not re-emit from the StateFlow.
            authViewModel.clearResults()
            authViewModel.loginWithEmail(backendId, newPassword)
        } else if (passwordUpdateResult == false) {
            passwordChanged = false
            awaitingAutoLogin = false
            toast("تعذر تغيير كلمة المرور", true)
        }
    }
    fun requireOnline(): Boolean {
        if (!ConnectivityUtil.isOnline(context)) {
            toast("لا يوجد اتصال بالإنترنت. تحقق من الشبكة وحاول مجدداً.", true)
            return false
        }
        return true
    }
    fun sendFirebaseSms(normalizedPhone: String, isResend: Boolean = false) {
        val activity = context as? Activity
        if (activity == null) {
            toast("تعذر بدء التحقق: النشاط غير متوفر")
            return
        }
        if (!requireOnline()) return
        firebaseLoading = true
        try {
            val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
                override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                    val sms = credential.smsCode
                    if (sms != null) {
                        code = sms.filter(Char::isDigit).take(6)
                        firebaseLoading = false
                        toast("تم ملء الرمز تلقائياً، اضغط تأكيد")
                    } else {
                        FirebaseAuth.getInstance().signInWithCredential(credential)
                            .addOnCompleteListener { task ->
                                firebaseLoading = false
                                // Never leave a FirebaseAuth session behind and
                                // never advance unverified.
                                FirebaseAuth.getInstance().signOut()
                                if (task.isSuccessful) {
                                    // Instant verification exposed no smsCode
                                    // (credential.smsCode is null here), so we
                                    // must NOT call the backend verifier with
                                    // the still-empty `code` state — that sent
                                    // "" and failed silently. Require the
                                    // user to enter the delivered code and
                                    // confirm manually (backend verdict then
                                    // decides step 3), instead of pretending
                                    // auto-verification completed the flow.
                                    toast("تم التحقق من رقمك تلقائياً. أدخل الرمز المُرسل إليك ثم اضغط تأكيد.", true)
                                } else {
                                    toast("فشل التحقق التلقائي. أدخل الرمز يدوياً.", true)
                                }
                            }
                    }
                }
                override fun onVerificationFailed(e: FirebaseException) {
                    firebaseLoading = false
                    toast("فشل إرسال SMS: ${e.localizedMessage ?: "تحقق من الرقم وحاول مجدداً"}", true)
                }
                override fun onCodeSent(
                    vid: String,
                    token: PhoneAuthProvider.ForceResendingToken
                ) {
                    verificationId = vid
                    resendToken = token
                    firebaseLoading = false
                    resendSeconds = 60
                    toast("تم إرسال رمز SMS إلى $normalizedPhone", true)
                    onStepChange(2)
                }
            }
            val builder = PhoneAuthOptions.newBuilder(FirebaseAuth.getInstance())
                .setPhoneNumber(normalizedPhone)
                .setTimeout(60L, TimeUnit.SECONDS)
                .setActivity(activity)
                .setCallbacks(callbacks)
            if (isResend && resendToken != null) {
                builder.setForceResendingToken(resendToken!!)
            }
            PhoneAuthProvider.verifyPhoneNumber(builder.build())
        } catch (_: Exception) {
            firebaseLoading = false
            toast("تعذر إرسال SMS حالياً. حاول مرة أخرى.", true)
        }
    }
    fun onSendClicked() {
        val target = email.trim()
        if (target.isBlank()) {
            toast("أدخل البريد الإلكتروني أو رقم الهاتف أولاً")
            return
        }
        if (!requireOnline()) return
        // Drop stale results from any previous attempt first, otherwise the
        // step-advancing effects below re-fire on the cached `true`.
        authViewModel.clearResults()
        if (target.contains('@')) {
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(target).matches()) {
                toast("الرجاء إدخال بريد إلكتروني صحيح")
                return
            }
            scope.launch {
                try {
                    authViewModel.requestPasswordReset(target)
                } catch (_: Exception) {
                    toast("تعذر إرسال الرمز: تحقق من الاتصال وحاول مجدداً.", true)
                }
            }
        } else {
            val normalized = try {
                normalizeMoroccanPhone(target)
            } catch (_: Exception) {
                ""
            }
            if (normalized.isBlank() || !isValidNormalizedPhone(normalized)) {
                toast("أدخل رقم هاتف مغربي صحيح (مثال: 06XXXXXXXX)")
                return
            }
            sendFirebaseSms(normalized, isResend = false)
        }
    }
    fun onResendClicked() {
        if (busy || resendSeconds > 0) return
        val target = email.trim()
        if (target.isBlank()) {
            toast("أدخل البريد الإلكتروني أو رقم الهاتف أولاً")
            return
        }
        if (!requireOnline()) return
        authViewModel.clearResults()
        if (target.contains('@')) {
            scope.launch {
                try {
                    authViewModel.requestPasswordReset(target)
                } catch (_: Exception) {
                    toast("تعذر إعادة الإرسال: تحقق من الاتصال.", true)
                }
            }
        } else {
            val normalized = try {
                normalizeMoroccanPhone(target)
            } catch (_: Exception) {
                ""
            }
            if (!isValidNormalizedPhone(normalized)) {
                toast("رقم الهاتف غير صالح")
                return
            }
            sendFirebaseSms(normalized, isResend = true)
        }
    }
    fun onConfirmCodeClicked() {
        if (code.length != 6) {
            otpErrorTrigger++
            toast("أدخل الرمز المكون من 6 أرقام")
            return
        }
        if (!requireOnline()) return
        authViewModel.clearResults()
        val target = email.trim()
        if (target.contains('@')) {
            scope.launch { authViewModel.verifyPasswordReset(target, code) }
        } else {
            val normalized = try {
                normalizeMoroccanPhone(target)
            } catch (_: Exception) {
                ""
            }
            val vid = verificationId
            if (vid.isNullOrBlank()) {
                toast("انتهت الجلسة. اضغط إعادة إرسال الرمز.", true)
                return
            }
            firebaseLoading = true
            try {
                val credential = PhoneAuthProvider.getCredential(vid, code)
                FirebaseAuth.getInstance().signInWithCredential(credential)
                    .addOnCompleteListener { task ->
                        if (task.isSuccessful) {
                            scope.launch {
                                val verified = try {
                                    authViewModel.verifyPasswordReset(normalized, code)
                                } catch (_: Exception) {
                                    false
                                } finally {
                                    firebaseLoading = false
                                }
                                // Advance ONLY on a backend-verified code.
                                // The old fire-and-forget call returned
                                // instantly, so step 3 was reached even when
                                // the backend rejected the code.
                                if (verified) {
                                    onStepChange(3)
                                } else {
                                    otpErrorTrigger++
                                    toast("الرمز غير صحيح أو منتهي الصلاحية", true)
                                }
                            }
                        } else {
                            firebaseLoading = false
                            otpErrorTrigger++
                            toast("الرمز غير صحيح أو منتهي الصلاحية", true)
                        }
                    }
            } catch (_: Exception) {
                firebaseLoading = false
                otpErrorTrigger++
                toast("تعذر التحقق من الرمز.", true)
            }
        }
    }
    fun onRestoreClicked() {
        if (newPassword.length < 8) {
            toast("كلمة المرور يجب أن تحتوي على 8 أحرف على الأقل")
            return
        }
        if (newPassword != confirmPassword) {
            toast("كلمتا المرور غير متطابقتين")
            return
        }
        if (!requireOnline()) return
        authViewModel.clearResults()
        val target = email.trim()
        val backendId = if (target.contains('@')) {
            target
        } else {
            try {
                normalizeMoroccanPhone(target)
            } catch (_: Exception) {
                target
            }
        }
        if (backendId.isBlank()) {
            toast("المعرّف غير صالح")
            return
        }
        if (passwordChanged) {
            // The password was already updated on the server. A failed
            // auto-login only reset awaitingAutoLogin, so retry the login
            // directly instead of re-posting the password change.
            awaitingAutoLogin = true
            authViewModel.clearResults()
            authViewModel.loginWithEmail(backendId, newPassword)
            return
        }
        scope.launch {
            try {
                authViewModel.updatePassword(backendId, newPassword)
            } catch (_: Exception) {
                toast("تعذر تغيير كلمة المرور: تحقق من الاتصال.", true)
            }
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape)
                    .background(Color(0xFF1A1730).copy(alpha = if (busy) 0.45f else 1f))
                    .border(1.dp, FpStroke, CircleShape)
                    .clickable(interactionSource = backButtonInteractionSource, indication = null) {
                        if (busy) return@clickable
                        if (step > 1) onStepChange(step - 1) else onBackToLogin()
                    }
                    .semantics {
                        contentDescription = "رجوع"
                        role = androidx.compose.ui.semantics.Role.Button
                        if (busy) disabled()
                    },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع", tint = Color.White, modifier = Modifier.size(18.dp)) }
            Text("استعادة الحساب", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
            Box(
                modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(FpPurple.copy(alpha = .18f))
                    .border(1.dp, FpPurple.copy(alpha = .35f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) { Text("$step / 3", color = FpPurple, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        }
        Spacer(Modifier.height(20.dp))
        FpStepDots(step)
        Spacer(Modifier.height(22.dp))
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                fadeIn(tween(220)) + slideInHorizontally(tween(220)) { it / 4 } togetherWith
                    fadeOut(tween(160)) + slideOutHorizontally(tween(160)) { -it / 4 }
            }, label = "forgot_password_step"
        ) { current ->
            when (current) {
                1 -> FpStepEmailPhone(email, onEmailChange, busy, ::onSendClicked)
                2 -> FpStepCodeOtp(
                    identifier = identifier,
                    code = code,
                    onCodeChange = { code = it.filter(Char::isDigit).take(6) },
                    busy = busy,
                    otpErrorTrigger = otpErrorTrigger,
                    resendSeconds = resendSeconds,
                    onConfirm = ::onConfirmCodeClicked,
                    onResend = ::onResendClicked,
                    onChangeIdentifier = { onStepChange(1) }
                )
                else -> FpStepNewPassword(
                    newPassword, { newPassword = it },
                    confirmPassword, { confirmPassword = it },
                    busy, ::onRestoreClicked,
                    awaitingAutoLogin = awaitingAutoLogin
                )
            }
        }
    }
}
@Composable private fun FpStepDots(current: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (1..3).forEach { s ->
            Box(Modifier.height(6.dp).width(if (s == current) 28.dp else 8.dp).clip(RoundedCornerShape(50)).background(
                if (s <= current) Brush.horizontalGradient(listOf(Color(0xFFAB3CF7), FpPurpleDeep))
                else Brush.horizontalGradient(listOf(Color(0xFF2A2350), Color(0xFF2A2350)))
            ))
        }
    }
}
@Composable private fun FpStepEmailPhone(identifier: String, onIdentifierChange: (String) -> Unit, isLoading: Boolean, onSend: () -> Unit) {
    FpStepShell(Icons.Default.Email, "نسيت كلمة السر؟", "أدخل بريدك الإلكتروني أو رقم هاتفك — سنرسل لك رمزاً مؤقتاً") {
        val isEmail = identifier.contains('@')
        FpOutlinedField(
            value = identifier,
            onValueChange = onIdentifierChange,
            placeholder = "البريد الإلكتروني أو رقم الهاتف",
            leadingIcon = { Icon(Icons.Default.Email, null, tint = FpPurple.copy(.7f), modifier = Modifier.size(20.dp)) },
            keyboardOptions = KeyboardOptions(
                keyboardType = if (isEmail) KeyboardType.Email else KeyboardType.Phone,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { if (!isLoading) onSend() })
        )
        Spacer(Modifier.height(6.dp)); PrimaryButton(text = "إرسال", isLoading = isLoading, modifier = Modifier.fillMaxWidth(), onClick = onSend)
    }
}
@Composable private fun FpStepCodeOtp(
    identifier: String,
    code: String,
    onCodeChange: (String) -> Unit,
    busy: Boolean,
    otpErrorTrigger: Int,
    resendSeconds: Int,
    onConfirm: () -> Unit,
    onResend: () -> Unit,
    onChangeIdentifier: () -> Unit = {}
) {
    val channel = if (identifier.contains('@')) "بريدك الإلكتروني" else "رقم هاتفك"
    FpStepShell(Icons.Default.Key, "أدخل رمز التحقق", "أرسلنا رمزاً من 6 أرقام إلى $channel") {
        if (identifier.isNotBlank()) {
            Text(
                text = identifier,
                color = FpPurple.copy(alpha = 0.9f),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "تغيير",
                color = FpPurple,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(vertical = 8.dp).clickable { onChangeIdentifier() }
            )
        }
        OtpBoxes(
            otp = code,
            onOtpChange = onCodeChange,
            enabled = !busy,
            errorTrigger = otpErrorTrigger
        )
        Spacer(Modifier.height(6.dp))
        PrimaryButton(text = "تأكيد", isLoading = busy, modifier = Modifier.fillMaxWidth(), onClick = onConfirm)
        Spacer(Modifier.height(10.dp))
        OtpResendRow(secondsLeft = resendSeconds, isLoading = busy, onResend = onResend)
    }
}
@Composable private fun FpStepNewPassword(
    password: String,
    onPassword: (String) -> Unit,
    confirm: String,
    onConfirm: (String) -> Unit,
    isLoading: Boolean,
    onSave: () -> Unit,
    awaitingAutoLogin: Boolean = false
) {
    var showPassword by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    FpStepShell(Icons.Default.Lock, "كلمة مرور جديدة", "اختر كلمة مرور قوية لا تقل عن 8 أحرف — لن تدخل التطبيق بالكلمة القديمة") {
        FpOutlinedField(
            value = password, onValueChange = onPassword, placeholder = "كلمة المرور الجديدة",
            leadingIcon = { Icon(Icons.Default.Lock, null, tint = FpPurple.copy(.7f), modifier = Modifier.size(20.dp)) },
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(
                        if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (showPassword) "إخفاء كلمة المرور" else "إظهار كلمة المرور",
                        tint = FpPurple.copy(.7f), modifier = Modifier.size(20.dp)
                    )
                }
            },
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation()
        )
        if (password.isNotEmpty() && password.length < 8) {
            Text("كلمة المرور يجب أن تحتوي على 8 أحرف على الأقل", color = Color(0xFFEF4444), fontSize = 12.sp, modifier = Modifier.fillMaxWidth())
        }
        FpOutlinedField(
            value = confirm, onValueChange = onConfirm, placeholder = "تأكيد كلمة المرور",
            leadingIcon = { Icon(Icons.Default.Lock, null, tint = FpPurple.copy(.7f), modifier = Modifier.size(20.dp)) },
            trailingIcon = {
                IconButton(onClick = { showConfirm = !showConfirm }) {
                    Icon(
                        if (showConfirm) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (showConfirm) "إخفاء كلمة المرور" else "إظهار كلمة المرور",
                        tint = FpPurple.copy(.7f), modifier = Modifier.size(20.dp)
                    )
                }
            },
            visualTransformation = if (showConfirm) VisualTransformation.None else PasswordVisualTransformation()
        )
        if (confirm.isNotEmpty() && confirm != password) {
            Text("كلمتا المرور غير متطابقتين", color = Color(0xFFEF4444), fontSize = 12.sp, modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(6.dp)); PrimaryButton(text = if (awaitingAutoLogin) "جاري تسجيل الدخول..." else "استعادة", isLoading = isLoading, modifier = Modifier.fillMaxWidth(), onClick = onSave)
    }
}
@Composable private fun FpStepShell(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(70.dp).clip(CircleShape).background(Brush.radialGradient(listOf(FpPurpleDeep.copy(.4f), Color(0xFF1A1730)))), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = FpPurple, modifier = Modifier.size(34.dp))
        }
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text(subtitle, color = Color(0xFF9090AA), fontSize = 13.sp, textAlign = TextAlign.Center)
        content()
    }
}
@Composable private fun FpOutlinedField(value: String, onValueChange: (String) -> Unit, placeholder: String, leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null, visualTransformation: VisualTransformation = VisualTransformation.None, keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default) {
    OutlinedTextField(value, onValueChange, modifier = Modifier.fillMaxWidth().height(58.dp), placeholder = { Text(placeholder, color = Color.White.copy(.65f), fontSize = 14.sp) }, leadingIcon = leadingIcon, trailingIcon = trailingIcon, visualTransformation = visualTransformation, singleLine = true, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, shape = RoundedCornerShape(16.dp), colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = FpPurple.copy(.65f), unfocusedBorderColor = FpStroke, focusedContainerColor = FpFieldBg, unfocusedContainerColor = FpFieldBg, focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = FpPurple))
}
