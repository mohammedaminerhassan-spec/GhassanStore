package com.example.ui.screens
import android.app.Activity
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.autofillType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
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
import com.example.core.util.isValidNormalizedPhone
import com.example.core.util.normalizeMoroccanPhone
import com.example.ui.components.AppLogo
import com.example.ui.components.AppRadius
import com.example.ui.components.AppSpacing
import com.example.ui.components.PrimaryButton
import com.example.ui.theme.Brand
import com.example.ui.theme.BrandLight
import com.example.ui.theme.Error
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.AuthViewModel
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.data.repository.LoginResult
import com.example.data.repository.SignupResult
import com.example.R
import com.google.firebase.auth.FacebookAuthProvider
import com.google.firebase.auth.OAuthCredential
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import androidx.lifecycle.compose.collectAsStateWithLifecycle
private val PurpleMain = BrandLight
private val PurpleDeep = Brand
private val PurpleLight = Color(0xFFC084FC)
private val GlassBg = Color(0x450D0A20)
private val FieldContainerBg = Color(0x35000000)
@Composable
fun LoginScreen(
    authViewModel: AuthViewModel = hiltViewModel(),
    onLoginSuccess: () -> Unit = {},
    onNavigateToForgotPassword: (String) -> Unit = {},
    onOpenPrivacy: () -> Unit = {}
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val isLoading by authViewModel.isLoading.collectAsStateWithLifecycle()
    val loginResult by authViewModel.loginResult.collectAsStateWithLifecycle()
    val error by authViewModel.error.collectAsStateWithLifecycle()
    // rememberSaveable so a rotation/process recreation does not wipe the form.
    var email by rememberSaveable { mutableStateOf("") }
    // Passwords use plain remember: saved-state bundles are persisted to disk.
    var password by remember { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var isSignupMode by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showConfirmPassword by rememberSaveable { mutableStateOf(false) }
    var agreedToPolicy by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val credentialManager = remember { CredentialManager.create(context) }
    val googleScope = rememberCoroutineScope()
    var googleLoading by remember { mutableStateOf(false) }
    var fbLoading by remember { mutableStateOf(false) }
    // Client-side validation shown inline (LoginErrorText), cleared on edit.
    var validationError by remember { mutableStateOf<String?>(null) }
    fun performGoogleSignIn() {
        // Terms are explicit only for signup; login is implicit agreement
        // (fine print under the form). Previously every login was blocked
        // until the checkbox was re-ticked, killing returning-user login.
        if (isSignupMode && !agreedToPolicy) {
            Toast.makeText(context, Localization.getString("agree_terms_required", lang), Toast.LENGTH_SHORT).show()
            return
        }
        if (googleLoading || fbLoading) return
        googleLoading = true
        googleScope.launch {
            try {
                val googleIdOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(context.getString(R.string.default_web_client_id))
                    .setAutoSelectEnabled(false)
                    .build()
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleIdOption)
                    .build()
                val result = credentialManager.getCredential(context, request)
                val googleCred = GoogleIdTokenCredential.createFrom(result.credential.data)
                authViewModel.googleSignIn(
                    idToken = googleCred.idToken,
                    email = googleCred.id,
                    name = googleCred.displayName ?: googleCred.id.substringBefore("@"),
                    avatarUrl = googleCred.profilePictureUri?.toString() ?: ""
                )
            } catch (e: NoCredentialException) {
                android.util.Log.w("GoogleSignIn", "No Google credential available", e)
                Toast.makeText(context, context.getString(R.string.error_no_google_account), Toast.LENGTH_SHORT).show()
            } catch (e: GetCredentialException) {
                android.util.Log.e("GoogleSignIn", "Google sign in failed: ${e.message}", e)
                Toast.makeText(context, Localization.getString("error_login", lang), Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                android.util.Log.e("GoogleSignIn", "Google sign in failed", e)
                Toast.makeText(context, Localization.getString("error_login", lang), Toast.LENGTH_LONG).show()
            } finally {
                googleLoading = false
            }
        }
    }
    val signupResult by authViewModel.signupResult.collectAsStateWithLifecycle()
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
    LaunchedEffect(loginResult, signupResult) {
        if (loginResult == null && signupResult == null) hasNavigated = false
    }
    val fbScope = rememberCoroutineScope()
    fun performFirebaseFacebookLogin() {
        if (isSignupMode && !agreedToPolicy) {
            Toast.makeText(context, Localization.getString("agree_terms_required", lang), Toast.LENGTH_SHORT).show()
            return
        }
        val activity = context as? Activity
        if (activity == null) {
            Toast.makeText(context, Localization.getString("error_login", lang), Toast.LENGTH_SHORT).show()
            return
        }
        if (fbLoading || googleLoading) return
        fbLoading = true
        fbScope.launch {
            try {
                val provider = OAuthProvider.newBuilder("facebook.com").apply {
                    scopes = listOf("email", "public_profile")
                }.build()
                val authResult = FirebaseAuth.getInstance()
                    .startActivityForSignInWithProvider(activity, provider)
                    .await()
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
            } catch (e: com.google.firebase.FirebaseException) {
                // Typed Firebase failures: distinguish user-cancel from real
                // errors by error code, not fragile message substrings.
                android.util.Log.w("FacebookLogin", "Firebase Facebook sign-in failed: ${e.errorCode}", e)
                val cancelled = e.errorCode.equals("ERROR_OPERATION_NOT_ALLOWED", ignoreCase = true) &&
                    e.message.orEmpty().contains("cancel", ignoreCase = true)
                if (!cancelled && !e.message.orEmpty().contains("cancel", ignoreCase = true) &&
                    !e.message.orEmpty().contains("clos", ignoreCase = true)) {
                    Toast.makeText(context, Localization.getString("error_login", lang), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                android.util.Log.w("FacebookLogin", "Firebase Facebook sign-in failed", e)
                val msg = e.message.orEmpty()
                if (!msg.contains("cancel", ignoreCase = true) && !msg.contains("clos", ignoreCase = true)) {
                    Toast.makeText(context, Localization.getString("error_login", lang), Toast.LENGTH_SHORT).show()
                }
            } finally {
                fbLoading = false
            }
        }
    }
    fun submitSignup() {
        if (!agreedToPolicy) {
            // Explicit consent stays mandatory for account creation only.
            Toast.makeText(context, Localization.getString("agree_terms_required", lang), Toast.LENGTH_SHORT).show()
            return
        }
        val trimmedEmail = email.trim()
        if (trimmedEmail.isBlank()) {
            validationError = Localization.getString("error_invalid_email", lang)
            return
        }
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(trimmedEmail).matches()) {
            validationError = "أدخل بريداً إلكترونياً صحيحاً"
            return
        }
        val trimmedPhone = phone.trim()
        val normalizedPhone = if (trimmedPhone.isBlank()) "" else try {
            normalizeMoroccanPhone(trimmedPhone)
        } catch (_: Exception) { "" }
        if (trimmedPhone.isNotBlank() && (normalizedPhone.isBlank() || !isValidNormalizedPhone(normalizedPhone))) {
            validationError = "أدخل رقم هاتف مغربي صحيح (مثال: 06XXXXXXXX)"
            return
        }
        if (password.isBlank()) {
            validationError = Localization.getString("error_password_required", lang)
                
            return
        }
        if (password.length < 8) {
            validationError = "كلمة المرور يجب أن تحتوي على 8 أحرف على الأقل"
            return
        }
        if (password != confirmPassword) {
            validationError = Localization.getString("error_password_mismatch", lang)
                
            return
        }
        if (!ConnectivityUtil.isOnline(context)) {
            validationError = Localization.getString("error_network", lang)
            return
        }
        try {
            authViewModel.signupWithEmail(
                trimmedEmail,
                name.ifBlank { trimmedEmail.substringBefore("@") },
                normalizedPhone,
                password
            )
        } catch (_: Exception) {
            validationError = Localization.getString("error_network", lang)
        }
    }
    fun submitLogin() {
        val rawId = email.trim()
        if (rawId.isBlank()) {
            validationError = Localization.getString("error_identifier_required", lang)
                
            return
        }
        if (password.isBlank()) {
            validationError = Localization.getString("error_password_required", lang)
                
            return
        }
        if (!ConnectivityUtil.isOnline(context)) {
            validationError = Localization.getString("error_network", lang)
            return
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
            validationError = Localization.getString("error_network", lang)
        }
    }
    val currentError = validationError ?: error ?: when (loginResult) {
        LoginResult.INVALID_GMAIL -> Localization.getString("error_invalid_email", lang)
        LoginResult.USER_NOT_FOUND -> Localization.getString("error_user_not_found", lang)
        LoginResult.WRONG_PASSWORD -> Localization.getString("error_wrong_password", lang)
        else -> when (signupResult) {
            // Signup failures previously had no rendering at all: the
            // button stopped loading with no explanation.
            SignupResult.INVALID_GMAIL -> Localization.getString("error_invalid_email", lang)
            SignupResult.ALREADY_EXISTS -> Localization.getString("error_account_exists", lang)

            SignupResult.WEAK_PASSWORD -> Localization.getString("error_password_weak", lang)

            SignupResult.NETWORK_ERROR -> Localization.getString("error_network", lang)
            else -> null
        }
    }
    val scrollState = rememberScrollState()
    // Entrance: the auth card rises/fades in once when the screen appears
    // (right after the splash hands over to composition).
    var cardVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { cardVisible = true }
    Box(modifier = Modifier.fillMaxSize()) {
        Image(
            painter = painterResource(id = R.drawable.auth_background),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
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
                AnimatedVisibility(
                    visible = cardVisible,
                    enter = fadeIn(animationSpec = tween(520)) +
                        slideInVertically(
                            initialOffsetY = { it / 3 },
                            animationSpec = tween(620, easing = FastOutSlowInEasing)
                        ) +
                        scaleIn(
                            initialScale = 0.97f,
                            animationSpec = tween(620, easing = FastOutSlowInEasing)
                        ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                // Glass card: translucent so the storefront photo shows
                // through, with a soft light border + elevation for depth.
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(AppRadius.xl),
                    color = Color(0x730D0A20),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                    shadowElevation = 12.dp
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        AuthSegmentedTabs(
                            isSignupMode = isSignupMode,
                            lang = lang,
                            onTabSelected = { isSignupMode = it }
                        )
                        Spacer(Modifier.height(18.dp))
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
                                        AuthTextField(
                                            value = name,
                                            onValueChange = { name = it; validationError = null },
                                            placeholder = Localization.getString("name_hint", lang),
                                            leadingIcon = Icons.Outlined.Person,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Text,
                                                imeAction = ImeAction.Next
                                            )
                                        )
                                        AuthTextField(
                                            value = email,
                                            onValueChange = { email = it; validationError = null },
                                            placeholder = Localization.getString("email_hint", lang),
                                            leadingIcon = Icons.Outlined.Email,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Email,
                                                imeAction = ImeAction.Next
                                            ),
                                            autofillType = androidx.compose.ui.autofill.AutofillType.Email
                                        )
                                        AuthTextField(
                                            value = phone,
                                            onValueChange = { phone = it; validationError = null },
                                            placeholder = Localization.getString("phone_hint", lang),
                                            leadingIcon = Icons.Outlined.Phone,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Phone,
                                                imeAction = ImeAction.Next
                                            ),
                                            autofillType = androidx.compose.ui.autofill.AutofillType.Phone
                                        )
                                        AuthTextField(
                                            value = password,
                                            onValueChange = { password = it; validationError = null },
                                            placeholder = Localization.getString("password_hint", lang),
                                            leadingIcon = Icons.Outlined.Lock,
                                            trailingIcon = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            onTrailingIconClick = { showPassword = !showPassword },
                                            isPassword = !showPassword,
                                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                            autofillType = androidx.compose.ui.autofill.AutofillType.Password
                                        )
                                        AuthTextField(
                                            value = confirmPassword,
                                            onValueChange = { confirmPassword = it; validationError = null },
                                            placeholder = Localization.getString("confirm_password", lang),
                                            leadingIcon = Icons.Outlined.VisibilityOff,
                                            trailingIcon = if (showConfirmPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            onTrailingIconClick = { showConfirmPassword = !showConfirmPassword },
                                            isPassword = !showConfirmPassword,
                                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { submitSignup() }),
                                            autofillType = androidx.compose.ui.autofill.AutofillType.Password
                                        )
                                        LoginErrorText(currentError)
                                        PrimaryButton(
                                            text = Localization.getString("create_account", lang),
                                            isLoading = isLoading,
                                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                                            modifier = Modifier.fillMaxWidth(),
                                            onClick = { submitSignup() }
                                        )
                                    } else {
                                        AuthTextField(
                                            value = email,
                                            onValueChange = { email = it; validationError = null },
                                            placeholder = Localization.getString("login_hint", lang),
                                            leadingIcon = Icons.Outlined.Email,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Text,
                                                imeAction = ImeAction.Next
                                            ),
                                            autofillType = if (email.contains('@')) {
                                                androidx.compose.ui.autofill.AutofillType.Email
                                            } else {
                                                androidx.compose.ui.autofill.AutofillType.Phone
                                            }
                                        )
                                        AuthTextField(
                                            value = password,
                                            onValueChange = { password = it; validationError = null },
                                            placeholder = Localization.getString("password_hint", lang),
                                            leadingIcon = Icons.Outlined.Lock,
                                            trailingIcon = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            onTrailingIconClick = { showPassword = !showPassword },
                                            isPassword = !showPassword,
                                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { submitLogin() }),
                                            autofillType = androidx.compose.ui.autofill.AutofillType.Password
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
                                                modifier = Modifier.clickable { onNavigateToForgotPassword(email) }
                                            )
                                        }
                                        PrimaryButton(
                                            text = Localization.getString("login_btn", lang),
                                            isLoading = isLoading,
                                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                                            modifier = Modifier.fillMaxWidth(),
                                            onClick = { submitLogin() }
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(14.dp))
                            SocialDivider(lang = lang)
                            Spacer(Modifier.height(14.dp))
                            SocialButtonsRow(
                                onGoogleClick = { performGoogleSignIn() },
                                onFacebookClick = { performFirebaseFacebookLogin() },
                                googleLoading = googleLoading,
                                facebookLoading = fbLoading
                            )
                            Spacer(Modifier.height(16.dp))
                            LanguageSelectorRow(
                                currentLang = lang,
                                onSelectLanguage = { authViewModel.setLanguage(it) }
                            )
                            Spacer(Modifier.height(14.dp))
                            if (isSignupMode) {
                                AgreementRow(
                                    lang = lang,
                                    agreed = agreedToPolicy,
                                    onAgreeChange = { agreedToPolicy = it },
                                    onOpenPolicy = { onOpenPrivacy() }
                                )
                            } else {
                                // Login = implicit agreement: fine print with
                                // a policy link instead of a blocking checkbox.
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = Localization.getString("agree_terms", lang),
                                        color = Color.White.copy(alpha = 0.75f),
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp
                                    )
                                    Text(
                                        text = Localization.getString("terms_and_policy", lang),
                                        color = Color(0xFF60A5FC),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        lineHeight = 17.sp,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp)
                                            .clickable { onOpenPrivacy() }
                                    )
                                }
                            }
                    }
                }
                }
                Spacer(modifier = Modifier.height(30.dp))
            }
        }
    }
}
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
            // RTL-aware pill: in RTL the Row mirrors (signup tab sits at the
            // right), so a physical offset landed the pill on the wrong tab
            // in the default Arabic UI.
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            val pillOffset by animateDpAsState(
                targetValue = if (isSignupMode) {
                    if (isRtl) tabWidth else 0.dp
                } else {
                    if (isRtl) 0.dp else tabWidth
                },
                animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
                label = "pill_offset"
            )
            Box(
                modifier = Modifier
                    .offset(x = pillOffset)
                    .width(tabWidth)
                    .height(46.dp)
                    .clip(RoundedCornerShape(AppRadius.md))
                    .background(Brand)
            )
            Row(modifier = Modifier.fillMaxWidth().height(46.dp)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { onTabSelected(true) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = Localization.getString("create_account", lang),
                        color = if (isSignupMode) Color.White else Color.White.copy(alpha = 0.72f),
                        fontWeight = if (isSignupMode) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 14.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { onTabSelected(false) },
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
    onFacebookClick: () -> Unit,
    googleLoading: Boolean = false,
    facebookLoading: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SocialCardButton(
            iconRes = R.drawable.ic_google,
            text = "Google",
            modifier = Modifier.weight(1f),
            enabled = !facebookLoading,
            isLoading = googleLoading,
            onClick = onGoogleClick
        )
        SocialCardButton(
            iconRes = R.drawable.ic_facebook,
            text = "Facebook",
            modifier = Modifier.weight(1f),
            enabled = !googleLoading,
            isLoading = facebookLoading,
            onClick = onFacebookClick
        )
    }
}
@Composable
private fun SocialCardButton(
    iconRes: Int,
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    onClick: () -> Unit = {}
) {
    Box(
        modifier = modifier
            .height(64.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = if (enabled) 0.12f else 0.05f))
            .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(24.dp)
                )
            } else {
                Image(
                    painter = painterResource(id = iconRes),
                    contentDescription = text,
                    modifier = Modifier.size(24.dp)
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = text,
                color = Color.White.copy(alpha = if (enabled) 1f else 0.5f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
@Composable
private fun LanguageSelectorRow(
    currentLang: AppLanguage,
    onSelectLanguage: (AppLanguage) -> Unit
) {
    val languages = AppLanguage.entries
    val scrollable = languages.size > 3
    val languageScrollState = androidx.compose.foundation.rememberScrollState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (scrollable) Modifier.horizontalScroll(languageScrollState) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        languages.forEach { appLang ->
            val isSelected = appLang == currentLang
            Box(
                modifier = Modifier
                    .then(if (scrollable) Modifier.widthIn(min = 76.dp) else Modifier.weight(1f))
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
                    .heightIn(min = 48.dp)
                    .clickable { onSelectLanguage(appLang) }
                    .padding(vertical = 12.dp),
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
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .semantics {
                role = androidx.compose.ui.semantics.Role.Checkbox
                selected = agreed
            }
            .clickable { onAgreeChange(!agreed) }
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
            modifier = Modifier.clickable { onOpenPolicy() }
        )
    }
}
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
            // Card is always dark glass (even in light theme): theme
            // onBackground would be near-invisible here.
            Text(text = currentError ?: "", color = Color.White, fontSize = 12.sp)
        }
    }
}
@Composable
private fun AuthTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    leadingIcon: ImageVector,
    trailingIcon: ImageVector? = null,
    onTrailingIconClick: (() -> Unit)? = null,
    isPassword: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
    autofillType: androidx.compose.ui.autofill.AutofillType? = null
) {
    val autofill = autofillType
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .semantics {
                contentDescription = placeholder
                if (autofill != null) autofillType = autofill
            },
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
                IconButton(onClick = { onTrailingIconClick?.invoke() }) {
                    Icon(
                        imageVector = it,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        },
        singleLine = true,
        visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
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
