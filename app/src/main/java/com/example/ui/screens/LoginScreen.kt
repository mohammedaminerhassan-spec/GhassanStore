package com.example.ui.screens

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.core.util.ConnectivityUtil
import com.example.ui.components.AppRadius
import com.example.ui.components.AppSpacing
import com.example.ui.theme.Brand
import com.example.ui.theme.BrandLight
import com.example.ui.theme.Error
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.AuthViewModel
import androidx.hilt.navigation.compose.hiltViewModel
import com.example.data.repository.LoginResult
import com.example.data.repository.SignupResult
import com.example.R
import com.google.firebase.auth.FacebookAuthProvider
import com.google.firebase.auth.OAuthCredential
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import androidx.lifecycle.compose.collectAsStateWithLifecycle
// ── Brand colours (aliases of the shared Design-System tokens in ui/theme) ─────
private val PurpleMain = BrandLight
private val PurpleDeep = Brand
private val PurpleLight = Color(0xFFC084FC)
private val GlassBg = Color(0x450D0A20)
private val FieldContainerBg = Color(0x35000000)

@Composable
fun LoginScreen(
    authViewModel: AuthViewModel = hiltViewModel(),
    onLoginSuccess: () -> Unit = {},
    onNavigateToSignup: () -> Unit = {},
    onOpenPrivacy: () -> Unit = {}
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val isLoading by authViewModel.isLoading.collectAsStateWithLifecycle()
    val loginResult by authViewModel.loginResult.collectAsStateWithLifecycle()
    val error by authViewModel.error.collectAsStateWithLifecycle()

    // rememberSaveable for the non-sensitive identifier only: rotation must not
    // wipe the typed email. Passwords stay in plain remember (never persisted).
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var isSignupMode by remember { mutableStateOf(true) } // Default to Signup mode as in screenshot
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showConfirmPassword by remember { mutableStateOf(false) }
    // forgotMode: when true → HIDE social buttons + register tabs, show only
    // email/phone field + back-arrow UP (sahm lfo9) to restore.
    var forgotMode by remember { mutableStateOf(false) }
    var forgotPasswordStep by remember { mutableIntStateOf(1) }
    // Holds email-OR-phone identifier in forgot mode (email aw nmra f khana whda)
    var forgotPasswordEmail by remember { mutableStateOf("") }
    var agreedToPolicy by remember { mutableStateOf(false) }

    val context = LocalContext.current

    // ── Real Google Sign-In (Firebase) ────────────────────────────────────
    val googleSignInClient = remember {
        GoogleSignIn.getClient(
            context,
            GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(context.getString(R.string.default_web_client_id))
                .requestEmail()
                .build()
        )
    }
    val googleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        try {
            val account = GoogleSignIn.getSignedInAccountFromIntent(result.data).getResult(ApiException::class.java)
            val idToken = account.idToken
            if (idToken != null) {
                authViewModel.googleSignIn(
                    idToken = idToken,
                    email = account.email ?: "",
                    name = account.displayName ?: account.email?.substringBefore("@") ?: "",
                    avatarUrl = account.photoUrl?.toString() ?: ""
                )
            } else {
                android.util.Log.e("GoogleSignIn", "GoogleSignIn account idToken is null")
                Toast.makeText(context, "${Localization.getString("error_login", lang)} (Token is null)", Toast.LENGTH_SHORT).show()
            }
        } catch (e: ApiException) {
            android.util.Log.e("GoogleSignIn", "Google sign in failed: status code = ${e.statusCode}, message = ${e.message}", e)
            val detail = when (e.statusCode) {
                10 -> " (Code 10: SHA-1 mismatch in Firebase Console)"
                12500 -> " (Code 12500: Sign in failed)"
                7 -> " (Code 7: Network error)"
                else -> " (${e.statusCode})"
            }
            Toast.makeText(context, "${Localization.getString("error_login", lang)}$detail", Toast.LENGTH_LONG).show()
        }
    }

    val signupResult by authViewModel.signupResult.collectAsStateWithLifecycle()
    // ROOT FIX for "logout -> auth -> home in same second":
    // loginResult/signupResult are STATES (not events) and stayed SUCCESS after logout.
    // Old code called onLoginSuccess() instantly when Login recomposed. Now consume once
    // with a guard + clearResults() so each SUCCESS navigates exactly once, kol screen msta9la.
    var hasNavigated by remember { mutableStateOf(false) }
    LaunchedEffect(loginResult) {
        if (loginResult == LoginResult.SUCCESS && !hasNavigated) {
            hasNavigated = true
            authViewModel.clearResults()
            onLoginSuccess()
        }
    }
    LaunchedEffect(signupResult) {
        if (signupResult == SignupResult.SUCCESS && !hasNavigated) {
            hasNavigated = true
            authViewModel.clearResults()
            onLoginSuccess()
        }
    }
    // Reset guard once results are cleared (allows next real login to navigate).
    LaunchedEffect(loginResult, signupResult) {
        if (loginResult == null && signupResult == null) hasNavigated = false
    }

    // ── Facebook Sign-In via Firebase Auth (no native FB SDK) ─────────────
    // Flow: OAuthProvider("facebook.com") → Firebase sign-in → access token →
    // FacebookAuthProvider.getCredential(token) → signInWithCredential →
    // Firebase ID token → backend via AuthViewModel.facebookSignIn().
    // Requires the Facebook provider enabled in the Firebase console.
    val fbScope = rememberCoroutineScope()
    var fbLoading by remember { mutableStateOf(false) }
    fun performFirebaseFacebookLogin() {
        if (!agreedToPolicy) {
            Toast.makeText(context, Localization.getString("agree_terms_required", lang), Toast.LENGTH_SHORT).show()
            return
        }
        val activity = context as? Activity
        if (activity == null) {
            Toast.makeText(context, Localization.getString("error_login", lang), Toast.LENGTH_SHORT).show()
            return
        }
        if (fbLoading) return
        fbLoading = true
        fbScope.launch {
            try {
                val provider = OAuthProvider.newBuilder("facebook.com").apply {
                    scopes = listOf("email", "public_profile")
                }.build()
                val authResult = FirebaseAuth.getInstance()
                    .startActivityForSignInWithProvider(activity, provider)
                    .await()
                // Explicit Facebook credential round-trip: re-issue the Firebase
                // session from the Facebook access token, then mint the ID token.
                val fbAccessToken = (authResult.credential as? OAuthCredential)?.accessToken.orEmpty()
                val idToken = if (fbAccessToken.isNotBlank()) {
                    val fbCredential = FacebookAuthProvider.getCredential(fbAccessToken)
                    FirebaseAuth.getInstance().signInWithCredential(fbCredential).await()
                        .user?.getIdToken(true)?.await()?.token
                } else {
                    authResult.user?.getIdToken(true)?.await()?.token
                }
                if (!idToken.isNullOrBlank()) {
                    authViewModel.facebookSignIn(idToken)
                } else {
                    Toast.makeText(context, Localization.getString("error_login", lang), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                android.util.Log.w("FacebookLogin", "Firebase Facebook sign-in failed", e)
                // User dismissal of the provider tab is silent; real errors toast.
                val msg = e.message.orEmpty()
                if (!msg.contains("cancel", ignoreCase = true) && !msg.contains("clos", ignoreCase = true)) {
                    Toast.makeText(context, Localization.getString("error_login", lang), Toast.LENGTH_SHORT).show()
                }
            } finally {
                fbLoading = false
            }
        }
    }

    val currentError = error ?: when (loginResult) {
        LoginResult.INVALID_GMAIL -> Localization.getString("error_invalid_email", lang)
        LoginResult.USER_NOT_FOUND -> Localization.getString("error_user_not_found", lang)
        LoginResult.WRONG_PASSWORD -> Localization.getString("error_wrong_password", lang)
        else -> null
    }

    val scrollState = rememberScrollState()

    // ── Fullscreen Root Container ─────────────────────────────────────────────
    Box(modifier = Modifier.fillMaxSize()) {

        // 1. Background image (auth_background.png)
        Image(
            painter = painterResource(id = R.drawable.auth_background),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

        // 2. Translucent Scrim for contrast & readability
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0x33000000),
                            Color(0x55050210),
                            Color(0x77070118)
                        )
                    )
                )
        )

        // 3. Main Content Wrapper
        Box(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {

                Spacer(modifier = Modifier.height(140.dp)) // Space for Ghassanstore storefront in background

                // ── Centered Glassmorphic Card ─────────────────────────────────
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        .background(GlassBg)
                        .border(
                            width = 1.2.dp,
                            brush = Brush.linearGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.40f),
                                    PurpleMain.copy(alpha = 0.45f),
                                    Color.White.copy(alpha = 0.15f)
                                )
                            ),
                            shape = RoundedCornerShape(26.dp)
                        )
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {

                        // ── Top Segmented Tab Switcher (hidden in forgotMode) ──
                        if (!forgotMode) {
                            AuthSegmentedTabs(
                                isSignupMode = isSignupMode,
                                lang = lang,
                                onTabSelected = { isSignupMode = it }
                            )
                            Spacer(Modifier.height(18.dp))
                        }

                        // ── Form Area / Forgot Password Flow (forgotMode hides social + register) ──
                        if (forgotMode) {
                            ForgotPasswordFlow(
                                step = forgotPasswordStep,
                                email = forgotPasswordEmail,
                                onEmailChange = { forgotPasswordEmail = it },
                                onStepChange = { forgotPasswordStep = it },
                                authViewModel = authViewModel,
                                onBackToLogin = {
                                    forgotMode = false
                                    forgotPasswordStep = 1
                                    forgotPasswordEmail = ""
                                },
                                // After reset-password + auto-login with NEW password → enter Home.
                                onResetComplete = { onLoginSuccess() }
                            )
                        } else {
                            AnimatedContent(
                                targetState = isSignupMode,
                                transitionSpec = {
                                    fadeIn(animationSpec = tween(300)) togetherWith fadeOut(animationSpec = tween(300))
                                },
                                label = "auth_form_switch"
                            ) { signup ->
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    if (signup) {
                                        // ── REGISTER FIELDS ───────────────────
                                        AuthTextField(
                                            value = email,
                                            onValueChange = { email = it },
                                            placeholder = Localization.getString("email_hint", lang),
                                            leadingIcon = Icons.Outlined.Email,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Email,
                                                imeAction = ImeAction.Next
                                            )
                                        )
                                        AuthTextField(
                                            value = phone,
                                            onValueChange = { phone = it },
                                            placeholder = Localization.getString("phone_hint", lang),
                                            leadingIcon = Icons.Outlined.Phone,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Phone,
                                                imeAction = ImeAction.Next
                                            )
                                        )
                                        AuthTextField(
                                            value = password,
                                            onValueChange = { password = it },
                                            placeholder = Localization.getString("password_hint", lang),
                                            leadingIcon = Icons.Outlined.Lock,
                                            trailingIcon = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            onTrailingIconClick = { showPassword = !showPassword },
                                            isPassword = !showPassword,
                                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                                        )
                                        AuthTextField(
                                            value = confirmPassword,
                                            onValueChange = { confirmPassword = it },
                                            placeholder = Localization.getString("confirm_password", lang),
                                            leadingIcon = Icons.Outlined.VisibilityOff,
                                            trailingIcon = if (showConfirmPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            onTrailingIconClick = { showConfirmPassword = !showConfirmPassword },
                                            isPassword = !showConfirmPassword,
                                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
                                        )
                                        LoginErrorText(currentError)
                                        AuthPrimaryButton(
                                            text = Localization.getString("create_account", lang),
                                            isLoading = isLoading
                                        ) {
                                            if (!agreedToPolicy) {
                                                Toast.makeText(context, Localization.getString("agree_terms_required", lang), Toast.LENGTH_SHORT).show()
                                                return@AuthPrimaryButton
                                            }
                                            if (email.trim().isBlank() || password.isBlank()) {
                                                Toast.makeText(context, Localization.getString("error_invalid_email", lang), Toast.LENGTH_SHORT).show()
                                                return@AuthPrimaryButton
                                            }
                                            if (password != confirmPassword) {
                                                Toast.makeText(context, Localization.getString("confirm_password", lang), Toast.LENGTH_SHORT).show()
                                                return@AuthPrimaryButton
                                            }
                                            if (!ConnectivityUtil.isOnline(context)) {
                                                Toast.makeText(context, Localization.getString("error_network", lang), Toast.LENGTH_LONG).show()
                                                return@AuthPrimaryButton
                                            }
                                            try {
                                                authViewModel.signupWithEmail(
                                                    email.trim(),
                                                    name.ifBlank { email.trim().substringBefore("@") },
                                                    phone.trim(),
                                                    password
                                                )
                                            } catch (_: Exception) {
                                                Toast.makeText(context, Localization.getString("error_network", lang), Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    } else {
                                        // ── UNIFIED LOGIN: ONE field email-or-phone (email aw nmra f khana whda) ──
                                        // Detection: contains '@' → email login, else normalize Moroccan
                                        // phone (06/07 → +2126/+2127, keep +212, strip spaces/dashes)
                                        // then call existing backend login (identifier supports both).
                                        // Firebase phone OTP path is used only in forgot-flow (SMS reset).
                                        AuthTextField(
                                            value = email,
                                            onValueChange = { email = it },
                                            placeholder = Localization.getString("login_hint", lang),
                                            leadingIcon = Icons.Outlined.Email,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Text,
                                                imeAction = ImeAction.Next
                                            )
                                        )
                                        AuthTextField(
                                            value = password,
                                            onValueChange = { password = it },
                                            placeholder = Localization.getString("password_hint", lang),
                                            leadingIcon = Icons.Outlined.Lock,
                                            trailingIcon = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            onTrailingIconClick = { showPassword = !showPassword },
                                            isPassword = !showPassword,
                                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
                                        )
                                        LoginErrorText(currentError)

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End
                                        ) {
                                            Text(
                                                text = Localization.getString("forgot_password", lang),
                                                color = PurpleLight,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null
                                                ) {
                                                    // "نسيت كلمة السر": hide social + register, show only
                                                    // email/phone field with back-arrow UP to restore.
                                                    forgotMode = true
                                                    forgotPasswordStep = 1
                                                    forgotPasswordEmail = email
                                                }
                                            )
                                        }

                                        AuthPrimaryButton(
                                            text = Localization.getString("login_btn", lang),
                                            isLoading = isLoading
                                        ) {
                                            if (!agreedToPolicy) {
                                                Toast.makeText(context, Localization.getString("agree_terms_required", lang), Toast.LENGTH_SHORT).show()
                                                return@AuthPrimaryButton
                                            }
                                            val rawId = email.trim()
                                            if (rawId.isBlank()) {
                                                Toast.makeText(context, Localization.getString("login_hint", lang), Toast.LENGTH_SHORT).show()
                                                return@AuthPrimaryButton
                                            }
                                            if (password.isBlank()) {
                                                Toast.makeText(context, Localization.getString("password_hint", lang), Toast.LENGTH_SHORT).show()
                                                return@AuthPrimaryButton
                                            }
                                            if (!ConnectivityUtil.isOnline(context)) {
                                                Toast.makeText(context, Localization.getString("error_network", lang), Toast.LENGTH_LONG).show()
                                                return@AuthPrimaryButton
                                            }
                                            try {
                                                if (rawId.contains('@')) {
                                                    authViewModel.loginWithEmail(rawId, password)
                                                } else {
                                                    val normalized = try {
                                                        normalizeMoroccanPhone(rawId)
                                                    } catch (_: Exception) {
                                                        rawId
                                                    }
                                                    authViewModel.loginWithEmail(normalized.ifBlank { rawId }, password)
                                                }
                                            } catch (_: Exception) {
                                                Toast.makeText(context, Localization.getString("error_network", lang), Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }
                                }
                            }

                            // ── Divider "Or continue with" ──────────────────────
                            Spacer(Modifier.height(14.dp))
                            SocialDivider(lang = lang)
                            Spacer(Modifier.height(14.dp))

                            // ── Social Buttons Row ──────────────────────────────
                            SocialButtonsRow(
                                onGoogleClick = {
                                    if (!agreedToPolicy) {
                                        Toast.makeText(context, Localization.getString("agree_terms_required", lang), Toast.LENGTH_SHORT).show()
                                    } else {
                                        googleLauncher.launch(googleSignInClient.signInIntent)
                                    }
                                },
                                onFacebookClick = { performFirebaseFacebookLogin() }
                            )
                            Spacer(Modifier.height(16.dp))

                            // ── Language Selector Row ───────────────────────────
                            LanguageSelectorRow(
                                currentLang = lang,
                                onSelectLanguage = { authViewModel.setLanguage(it) }
                            )
                            Spacer(Modifier.height(14.dp))

                            // ── Terms & Privacy Agreement ───────────────────────
                            AgreementRow(
                                lang = lang,
                                agreed = agreedToPolicy,
                                onAgreeChange = { agreedToPolicy = it },
                                onOpenPolicy = { onOpenPrivacy() }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(30.dp))
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Segmented Tabs: "تسجيل الدخول" & "حساب جديد" with Animated Sliding Pill
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun AuthSegmentedTabs(
    isSignupMode: Boolean,
    lang: AppLanguage,
    onTabSelected: (Boolean) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0x550A0818))
            .border(1.2.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(22.dp))
            .padding(4.dp)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val tabWidth = maxWidth / 2
            val pillOffset by animateDpAsState(
                targetValue = if (isSignupMode) 0.dp else tabWidth,
                animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
                label = "pill_offset"
            )

            // Sliding active indicator pill
            Box(
                modifier = Modifier
                    .offset(x = pillOffset)
                    .width(tabWidth)
                    .height(46.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color(0xFF9333EA),
                                PurpleDeep,
                                Color(0xFF6366F1)
                            )
                        )
                    )
                    .border(
                        1.dp,
                        Color.White.copy(alpha = 0.35f),
                        RoundedCornerShape(18.dp)
                    )
            )

            // Tabs text row on top
            Row(modifier = Modifier.fillMaxWidth().height(46.dp)) {
                // Left Tab: "حساب جديد" (Signup)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onTabSelected(true) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = Localization.getString("create_account", lang),
                        color = if (isSignupMode) Color.White else Color.White.copy(alpha = 0.72f),
                        fontWeight = if (isSignupMode) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 14.sp
                    )
                }

                // Right Tab: "تسجيل الدخول" (Login)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onTabSelected(false) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = Localization.getString("login_btn", lang),
                        color = if (!isSignupMode) Color.White else Color.White.copy(alpha = 0.72f),
                        fontWeight = if (!isSignupMode) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 14.sp
                    )
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Divider Line
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun SocialDivider(lang: AppLanguage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.35f))))
        )
        Text(
            text = "  ${Localization.getString("or_sign_in_with", lang)}  ",
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent)))
        )
    }
}

@Composable
private fun SocialButtonsRow(
    onGoogleClick: () -> Unit,
    onFacebookClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SocialCardButton(
            iconRes = R.drawable.ic_google,
            text = "Google",
            modifier = Modifier.weight(1f),
            onClick = onGoogleClick
        )
        SocialCardButton(
            iconRes = R.drawable.ic_facebook,
            text = "Facebook",
            modifier = Modifier.weight(1f),
            onClick = onFacebookClick
        )
    }
}

@Composable
private fun SocialCardButton(
    iconRes: Int,
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {}
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .height(64.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
            .clickable(interactionSource, null) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Image(
                painter = painterResource(id = iconRes),
                contentDescription = text,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = text,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Language Selector Row (Bottom of Card)
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun LanguageSelectorRow(
    currentLang: AppLanguage,
    onSelectLanguage: (AppLanguage) -> Unit
) {
    val languages = AppLanguage.values().toList()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        languages.forEach { appLang ->
            val isSelected = appLang == currentLang
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (isSelected)
                            Brush.linearGradient(
                                listOf(
                                    PurpleMain.copy(alpha = 0.45f),
                                    PurpleDeep.copy(alpha = 0.35f)
                                )
                            )
                        else
                            Brush.linearGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.06f),
                                    Color.White.copy(alpha = 0.04f)
                                )
                            )
                    )
                    .border(
                        width = if (isSelected) 1.5.dp else 0.8.dp,
                        color = if (isSelected) PurpleLight else Color.White.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(14.dp)
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onSelectLanguage(appLang) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = appLang.displayName,
                    color = if (isSelected) Color.White else Color.White.copy(alpha = 0.75f),
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Terms & Privacy Policy Agreement Row
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun AgreementRow(
    lang: AppLanguage,
    agreed: Boolean,
    onAgreeChange: (Boolean) -> Unit,
    onOpenPolicy: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onAgreeChange(!agreed) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = agreed,
            onCheckedChange = { onAgreeChange(it) },
            colors = CheckboxDefaults.colors(
                checkedColor = PurpleMain,
                uncheckedColor = Color.White.copy(alpha = 0.6f),
                checkmarkColor = Color.White
            ),
            modifier = Modifier.size(30.dp)
        )
        Text(
            text = Localization.getString("agree_terms", lang),
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        Text(
            text = Localization.getString("terms_and_policy", lang),
            color = Color(0xFF60A5FA),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 17.sp,
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onOpenPolicy() }
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Error Message Display
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun LoginErrorText(currentError: String?) {
    AnimatedVisibility(
        visible = currentError != null,
        enter = fadeIn(tween(300)) + expandVertically(tween(300)),
        exit = fadeOut(tween(200)) + shrinkVertically(tween(200))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Error.copy(alpha = 0.15f), RoundedCornerShape(AppRadius.md))
                .border(1.dp, Error.copy(alpha = 0.4f), RoundedCornerShape(AppRadius.md))
                .padding(horizontal = 14.dp, vertical = AppSpacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.ErrorOutline, contentDescription = "خطأ", tint = Error, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            // P1 light-theme: error text uses theme onBackground (was hardcoded White).
            Text(text = currentError ?: "", color = LocalAppColors.current.onBackground, fontSize = 12.sp)
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Primary Action Button (Gradient Purple)
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun AuthPrimaryButton(text: String, isLoading: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .shadow(
                elevation = 14.dp,
                shape = RoundedCornerShape(16.dp),
                ambientColor = PurpleMain.copy(alpha = 0.5f),
                spotColor = PurpleDeep.copy(alpha = 0.4f)
            )
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.horizontalGradient(
                    colors = if (isLoading)
                        listOf(Color(0xFF4C3A7A), Color(0xFF3D2D6B))
                    else
                        listOf(Color(0xFFAB3CF7), PurpleDeep, Color(0xFF6366F1))
                )
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !isLoading
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(24.dp)
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    text = text,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Styled Translucent Input Field
// ─────────────────────────────────────────────────────────────────────────────
@Composable
private fun AuthTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    leadingIcon: ImageVector,
    trailingIcon: ImageVector? = null,
    onTrailingIconClick: (() -> Unit)? = null,
    isPassword: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp),
        placeholder = {
            Text(
                text = placeholder,
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 14.sp
            )
        },
        leadingIcon = {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(20.dp)
            )
        },
        trailingIcon = trailingIcon?.let {
            {
                Icon(
                    imageVector = it,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier
                        .size(20.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onTrailingIconClick?.invoke() }
                )
            }
        },
        singleLine = true,
        visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = keyboardOptions,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PurpleLight,
            unfocusedBorderColor = Color.White.copy(alpha = 0.28f),
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            cursorColor = PurpleLight,
            focusedContainerColor = FieldContainerBg,
            unfocusedContainerColor = FieldContainerBg,
            focusedPlaceholderColor = Color.White.copy(alpha = 0.65f),
            unfocusedPlaceholderColor = Color.White.copy(alpha = 0.65f)
        ),
        shape = RoundedCornerShape(16.dp)
    )
}
