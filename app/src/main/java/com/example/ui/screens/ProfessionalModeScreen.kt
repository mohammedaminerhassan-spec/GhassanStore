package com.example.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.example.R
import com.example.core.localization.Localization
import com.example.ui.theme.Brand
import com.example.ui.theme.BrandLight
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.AuthViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ProfessionalModeScreen(
    authViewModel: AuthViewModel = hiltViewModel(),
    onBack: () -> Unit = {},
    onActivated: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val user by authViewModel.currentUser.collectAsStateWithLifecycle()
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }

    var showSetupCard by remember(user?.id) { mutableStateOf(user?.isProfessional == true) }
    var showWelcomeDialog by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var nameError by remember { mutableStateOf<String?>(null) }
    val scrollState = rememberScrollState()
    val nameFocusRequester = androidx.compose.ui.focus.FocusRequester()

    var storeName by androidx.compose.runtime.saveable.rememberSaveable(user?.id) { mutableStateOf(user?.name.orEmpty()) }
    var storeDescription by androidx.compose.runtime.saveable.rememberSaveable(user?.id) { mutableStateOf(user?.storeDescription.orEmpty()) }
    var storeAddress by androidx.compose.runtime.saveable.rememberSaveable(user?.id) { mutableStateOf(user?.storeAddress.orEmpty()) }
    var avatarUri by androidx.compose.runtime.saveable.rememberSaveable(user?.id) { mutableStateOf(user?.avatarUri.orEmpty()) }
    var coverUri by androidx.compose.runtime.saveable.rememberSaveable(user?.id) { mutableStateOf(user?.coverUri.orEmpty()) }
    var formEdited by remember(user?.id) { mutableStateOf(false) }
    LaunchedEffect(user) {
        val u = user ?: return@LaunchedEffect
        if (!formEdited) {
            storeName = u.name.orEmpty()
            storeDescription = u.storeDescription.orEmpty()
            storeAddress = u.storeAddress.orEmpty()
            avatarUri = u.avatarUri.orEmpty()
            coverUri = u.coverUri.orEmpty()
        }
    }
    var showSubmitLeaveConfirm by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = isSubmitting) {
        showSubmitLeaveConfirm = true
    }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            avatarUri = uri.toString()
            formEdited = true
        }
    }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            coverUri = uri.toString()
            formEdited = true
        }
    }
    if (showSubmitLeaveConfirm) {
        AlertDialog(
            onDismissRequest = { showSubmitLeaveConfirm = false },
            title = { Text(Localization.getString("pro_mode_title", lang)) },
            text = { Text("التفعيل جارٍ الآن. الخروج قد يوقف العملية قبل اكتمالها.") },
            confirmButton = {
                Button(onClick = {
                    showSubmitLeaveConfirm = false
                    onBack()
                }) { Text("الخروج") }
            },
            dismissButton = {
                TextButton(onClick = { showSubmitLeaveConfirm = false }) { Text("الانتظار") }
            }
        )
    }

    val alreadyPro = user?.isProfessional == true

    if (showWelcomeDialog) {
        Dialog(onDismissRequest = {
            showWelcomeDialog = false
            onActivated()
        }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = LocalAppColors.current.surface,
                border = androidx.compose.foundation.BorderStroke(1.dp, BrandLight.copy(alpha = 0.45f)),
                tonalElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .background(
                                Brush.linearGradient(listOf(Brand, BrandLight)),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Verified,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    Text(
                        text = Localization.getString("pro_mode_welcome_title", lang),
                        color = LocalAppColors.current.onBackground,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = Localization.getString("pro_mode_welcome_body", lang),
                        color = LocalAppColors.current.onSurfaceMuted,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp
                    )
                    Button(
                        onClick = {
                            showWelcomeDialog = false
                            onActivated()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Brand)
                    ) {
                        Text(
                            text = Localization.getString("understood_btn", lang),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }
    }

    fun submitForm() {
        if (storeName.trim().length < 2) {
            nameError = Localization.getString("pro_store_name_required", lang)
            scope.launch {
                scrollState.animateScrollTo(0)
                try { nameFocusRequester.requestFocus() } catch (_: Exception) {}
            }
            return
        }
        nameError = null
        isSubmitting = true
        scope.launch {
            val result = authViewModel.activateProfessionalMode(
                storeName = storeName,
                storeDescription = storeDescription,
                storeAddress = storeAddress,
                avatarUri = avatarUri,
                coverUri = coverUri
            )
            isSubmitting = false
            result.fold(
                onSuccess = { showWelcomeDialog = true },
                onFailure = { error ->
                    // Specific failure instead of blaming the network for
                    // validation/auth/server rejections.
                    Toast.makeText(
                        context,
                        com.example.ui.state.userErrorString(
                            error,
                            Localization.getString("error_network", lang)
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                }
            )
        }
    }

    // Theme-aware surfaces (was a hard-coded always-black page that ignored
    // light mode entirely, unlike every other screen in the app).
    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = Localization.getString("pro_mode_title", lang),
                        color = LocalAppColors.current.onBackground,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = Localization.getString("back_label", lang),
                            tint = LocalAppColors.current.onBackground
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LocalAppColors.current.background)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                if (!showSetupCard) {
                    Button(
                        onClick = {
                            showSetupCard = true
                            scope.launch {
                                scrollState.animateScrollTo(0)
                                kotlinx.coroutines.delay(350)
                                try { nameFocusRequester.requestFocus() } catch (_: Exception) {}
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Brand)
                    ) {
                        Icon(Icons.Default.RocketLaunch, contentDescription = null, tint = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (alreadyPro) {
                                Localization.getString("pro_mode_update_btn", lang)
                            } else {
                                Localization.getString("pro_mode_enable_btn", lang)
                            },
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                    }
                } else {
                    Button(
                        enabled = !isSubmitting,
                        onClick = { submitForm() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Brand)
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(
                                text = Localization.getString("pro_mode_switch_btn", lang),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(LocalAppColors.current.background)
                // No imePadding here: the bottomBar already applies it, and
                // innerPadding accounts for the (keyboard-raised) bar.
                // Padding for IME in BOTH places double-shrunk the viewport,
                // clipping the focused field under the top bar (live bug).
                .padding(innerPadding)
                .verticalScroll(scrollState),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AnimatedVisibility(visible = !showSetupCard, enter = fadeIn(), exit = fadeOut()) {
                Image(
                    painter = painterResource(id = R.drawable.professional_mode_banner),
                    contentDescription = Localization.getString("pro_mode_title", lang),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .padding(horizontal = 12.dp)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            AnimatedVisibility(
                visible = !showSetupCard,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ProFeatureRow(
                        icon = Icons.Default.AddBusiness,
                        title = Localization.getString("pro_feat_publish_title", lang),
                        subtitle = Localization.getString("pro_feat_publish_desc", lang)
                    )
                    ProFeatureRow(
                        icon = Icons.Default.Analytics,
                        title = Localization.getString("pro_feat_analytics_title", lang),
                        subtitle = Localization.getString("pro_feat_analytics_desc", lang)
                    )
                    ProFeatureRow(
                        icon = Icons.Default.LocalShipping,
                        title = Localization.getString("pro_feat_delivery_title", lang),
                        subtitle = Localization.getString("pro_feat_delivery_desc", lang)
                    )
                    ProFeatureRow(
                        icon = Icons.Default.Storefront,
                        title = Localization.getString("pro_feat_store_title", lang),
                        subtitle = Localization.getString("pro_feat_store_desc", lang)
                    )
                    // The activation endpoint (AuthController
                    // activateProfessionalMode) only flips account_type and
                    // store fields — no payment/charge path exists there.
                    Text(
                        text = Localization.getString("pro_mode_free_note", lang),
                        color = LocalAppColors.current.onSurfaceMuted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }

            AnimatedVisibility(
                visible = showSetupCard,
                enter = slideInVertically(
                    animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
                    initialOffsetY = { it / 2 }
                ) + fadeIn(),
                exit = slideOutVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                        Text(
                            text = Localization.getString("pro_setup_card_title", lang),
                            color = LocalAppColors.current.onBackground,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )

                        // Cover & Avatar Picker
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(LocalAppColors.current.surfaceVariant)
                                .clickable { coverPicker.launch("image/*") }
                        ) {
                            if (coverUri.isNotBlank()) {
                                AsyncImage(
                                    model = coverUri,
                                    contentDescription = Localization.getString("pro_cover_label", lang),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Column(
                                    modifier = Modifier.align(Alignment.Center),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = BrandLight)
                                    Text(
                                        text = Localization.getString("pro_cover_label", lang),
                                        color = LocalAppColors.current.onSurfaceMuted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(10.dp)
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(LocalAppColors.current.surfaceHigh)
                                    .border(2.dp, BrandLight, CircleShape)
                                    .clickable { avatarPicker.launch("image/*") },
                                contentAlignment = Alignment.Center
                            ) {
                                if (avatarUri.isNotBlank()) {
                                    AsyncImage(
                                        model = avatarUri,
                                        contentDescription = Localization.getString("pro_avatar_label", lang),
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Icon(Icons.Default.Storefront, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted)
                                }
                            }
                        }

                        OutlinedTextField(
                            value = storeName,
                            onValueChange = { storeName = it; nameError = null; formEdited = true },
                            label = { Text(Localization.getString("pro_store_name_label", lang)) },
                            singleLine = true,
                            isError = nameError != null,
                            supportingText = nameError?.let { { Text(it, color = MaterialTheme.colorScheme.error) } },
                            modifier = Modifier.fillMaxWidth()
                                .bringIntoViewRequester(bringIntoViewRequester)
                                .focusRequester(nameFocusRequester)
                                .onFocusEvent { if (it.isFocused) scope.launch { try { bringIntoViewRequester.bringIntoView() } catch (_: Exception) {} } },
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = LocalAppColors.current.onBackground,
                                unfocusedTextColor = LocalAppColors.current.onBackground,
                                focusedBorderColor = BrandLight,
                                unfocusedBorderColor = LocalAppColors.current.border,
                                focusedLabelColor = BrandLight,
                                unfocusedLabelColor = LocalAppColors.current.onSurfaceMuted
                            )
                        )

                        OutlinedTextField(
                            value = storeDescription,
                            onValueChange = { storeDescription = it; formEdited = true },
                            label = { Text(Localization.getString("pro_store_desc_label", lang)) },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                                .bringIntoViewRequester(bringIntoViewRequester)
                                .onFocusEvent { if (it.isFocused) scope.launch { try { bringIntoViewRequester.bringIntoView() } catch (_: Exception) {} } },
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = LocalAppColors.current.onBackground,
                                unfocusedTextColor = LocalAppColors.current.onBackground,
                                focusedBorderColor = BrandLight,
                                unfocusedBorderColor = LocalAppColors.current.border,
                                focusedLabelColor = BrandLight,
                                unfocusedLabelColor = LocalAppColors.current.onSurfaceMuted
                            )
                        )

                        OutlinedTextField(
                            value = storeAddress,
                            onValueChange = { storeAddress = it; formEdited = true },
                            label = { Text(Localization.getString("pro_store_location_label", lang)) },
                            leadingIcon = { Icon(Icons.Default.LocationOn, contentDescription = null, tint = BrandLight) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                                .bringIntoViewRequester(bringIntoViewRequester)
                                .onFocusEvent { if (it.isFocused) scope.launch { try { bringIntoViewRequester.bringIntoView() } catch (_: Exception) {} } },
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = LocalAppColors.current.onBackground,
                                unfocusedTextColor = LocalAppColors.current.onBackground,
                                focusedBorderColor = BrandLight,
                                unfocusedBorderColor = LocalAppColors.current.border,
                                focusedLabelColor = BrandLight,
                                unfocusedLabelColor = LocalAppColors.current.onSurfaceMuted
                            )
                        )
                    }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ProFeatureRow(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = LocalAppColors.current.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, LocalAppColors.current.border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(Brand.copy(alpha = 0.2f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = BrandLight, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(subtitle, color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
    }
}
