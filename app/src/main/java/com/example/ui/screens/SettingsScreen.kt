package com.example.ui.screens
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.Help
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.ShopViewModel
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
// All colours come from Material3 / LocalAppColors; the old private 16-colour
// palette made this screen ignore light/dark mode and the merchant's theme.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: ShopViewModel,
    authViewModel: com.example.ui.viewmodel.AuthViewModel,
    onNavigateToProfile: () -> Unit = {},
    onNavigateToSubscription: () -> Unit = {},
    onNavigateToPrivacy: () -> Unit = {},
    onNavigateToAccountSettings: () -> Unit = {},
    onNavigateToProfessionalMode: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val isDark by authViewModel.isDarkTheme.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    // ONE source of truth for the badge and the benefits section; the old code
    // mixed authViewModel.isPremium with a never-refreshed controller state,
    // so a paying user could see "Premium" and FREE benefits at the same time.
    val isPremium by viewModel.isPremium.collectAsStateWithLifecycle()
    val subscriptionPlan by viewModel.subscriptionPlan.collectAsStateWithLifecycle()
    val subscriptionTier by viewModel.subscriptionTier.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.checkSubscriptionStatus() }
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    val cacheScope = rememberCoroutineScope()
    var showLangDialog by remember { mutableStateOf(false) }
    var showLogoutConfirm by remember { mutableStateOf(false) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var showSecurityDialog by remember { mutableStateOf(false) }
    var selectedTheme by remember(isDark) {
        mutableStateOf(if (isDark) "dark" else "light")
    }
    val merchantName = currentUser?.name ?: "Ghassanstore"
    val merchantEmail = currentUser?.email ?: "merchant@ghassanstore.ma"
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.lg),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = Localization.getString("settings", lang),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onBackground
                )
                Text(
                    text = Localization.getString("settings_subtitle", lang),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalAppColors.current.onSurfaceMuted,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Surface(
                onClick = { onNavigateToSubscription() },
                shape = RoundedCornerShape(AppRadius.pill),
                color = if (isPremium) {
                    if (subscriptionTier.isGold) LocalAppColors.current.warning
                    else MaterialTheme.colorScheme.primary
                } else LocalAppColors.current.surfaceVariant
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        if (isPremium) {
                            if (subscriptionTier.isGold) Icons.Default.EmojiEvents else Icons.Default.Verified
                        } else Icons.Default.WorkspacePremium,
                        contentDescription = "مميّز",
                        tint = if (isPremium) Color.White else LocalAppColors.current.onSurface,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        if (isPremium) subscriptionTier.displayNameAr else Localization.getString("upgrade_account", lang),
                        color = if (isPremium) Color.White else LocalAppColors.current.onSurface,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            shape = RoundedCornerShape(AppRadius.md),
            color = LocalAppColors.current.surfaceVariant,
            onClick = { onNavigateToProfile() }
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(50.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = merchantName.take(1).uppercase(),
                            fontWeight = FontWeight.Black,
                            color = Color.White,
                            fontSize = 20.sp
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = merchantName,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium,
                            color = LocalAppColors.current.onBackground
                        )
                        if (isPremium) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = if (subscriptionTier.isGold) Icons.Default.EmojiEvents else Icons.Default.Verified,
                                contentDescription = "مميّز",
                                tint = if (subscriptionTier.isGold) LocalAppColors.current.warning else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Text(
                        text = merchantEmail,
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    if (isPremium) {
                        GsBadge(
                            text = if (subscriptionTier.isGold) Localization.getString("gold_badge", lang) else "✓ ${subscriptionTier.displayNameAr}",
                            color = if (subscriptionTier.isGold) LocalAppColors.current.warning else MaterialTheme.colorScheme.primary
                        )
                    } else {
                        GsBadge(text = Localization.getString("active_seller", lang), color = LocalAppColors.current.success)
                    }
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = null,
                    tint = LocalAppColors.current.onSurfaceMuted
                )
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
        SectionHeader(text = Localization.getString("appearance_section", lang))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = Localization.getString("display_mode", lang),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onBackground
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ThemeModeCard(
                        label = Localization.getString("dark_mode_label", lang),
                        icon = Icons.Rounded.DarkMode,
                        isSelected = selectedTheme == "dark",
                        gradient = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary),
                        modifier = Modifier.weight(1f)
                    ) {
                        selectedTheme = "dark"
                        authViewModel.toggleDarkTheme(true)
                    }
                    ThemeModeCard(
                        label = Localization.getString("light_mode_label", lang),
                        icon = Icons.Rounded.LightMode,
                        isSelected = selectedTheme == "light",
                        gradient = listOf(MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.tertiary),
                        modifier = Modifier.weight(1f)
                    ) {
                        selectedTheme = "light"
                        authViewModel.toggleDarkTheme(false)
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
        ) {
            Column {
                SettingsRow(
                    title = Localization.getString("language_label", lang),
                    subtitle = lang.displayName,
                    icon = Icons.Rounded.Language,
                    tint = MaterialTheme.colorScheme.secondary,
                    onClick = { showLangDialog = true }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 64.dp),
                    color = LocalAppColors.current.border,
                    thickness = 0.5.dp
                )
                SettingsRow(
                    title = Localization.getString("security_label", lang),
                    subtitle = Localization.getString("security_subtitle", lang),
                    icon = Icons.Rounded.Shield,
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = { showSecurityDialog = true }
                )
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
        SectionHeader(text = Localization.getString("security_section", lang))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
        ) {
            Column {
                SettingsRow(
                    title = Localization.getString("clear_cache", lang),
                    subtitle = Localization.getString("clear_cache_subtitle", lang),
                    icon = Icons.Rounded.CleaningServices,
                    tint = LocalAppColors.current.warning,
                    onClick = { showClearCacheDialog = true }
                )
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
        if (isPremium) {
            SectionHeader(text = Localization.getString("premium_features", lang))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primaryContainer,
                                MaterialTheme.colorScheme.secondaryContainer
                            )
                        )
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (subscriptionTier.isGold) Icons.Default.EmojiEvents else Icons.Default.WorkspacePremium,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "الباقة ${subscriptionTier.displayNameAr} مفعلة",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    val benefits = listOf(
                        Triple(Icons.Default.Block, "بدون إعلانات", subscriptionTier.hasAds.not()),
                        Triple(Icons.Default.Analytics, "إحصائيات متقدمة", subscriptionTier.hasAdvancedAnalytics),
                        Triple(Icons.Default.SmartToy, "مساعد AI", subscriptionTier.hasAiAssistant),
                        Triple(Icons.Default.AutoAwesome, "تحليل المنتجات بالـ AI", subscriptionTier.hasAiProductAnalysis),
                        Triple(Icons.Default.Speed, "تسريع الريلز ${subscriptionTier.reelBoostMultiplier.toInt()}x", true),
                        Triple(Icons.Default.Search, "بحث غير محدود", subscriptionTier.hasUnlimitedSearch),
                        Triple(Icons.Default.Cloud, "نسخ احتياطي سحابي", subscriptionTier.hasCloudBackup),
                        Triple(Icons.Default.Support, "دعم على مدار الساعة", subscriptionTier.has24x7Support),
                    )
                    benefits.forEach { (icon, label, enabled) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .background(
                                        if (enabled) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f)
                                        else MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.05f),
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (enabled) LocalAppColors.current.success else LocalAppColors.current.onSurfaceDim,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            if (enabled) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = LocalAppColors.current.success,
                                    modifier = Modifier.size(16.dp)
                                )
                            } else {
                                Icon(
                                    Icons.Default.Cancel,
                                    contentDescription = null,
                                    tint = LocalAppColors.current.onSurfaceDim,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
        SectionHeader(text = Localization.getString("support_section", lang))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
        ) {
            Column {
                SettingsRow(
                    title = Localization.getString("support_label", lang),
                    subtitle = "support@ghassanstore.ma",
                    icon = Icons.Rounded.Email,
                    tint = MaterialTheme.colorScheme.error,
                    onClick = {
                        val intent = Intent(Intent.ACTION_SENDTO).apply {
                            data = Uri.parse("mailto:support@ghassanstore.ma")
                            putExtra(Intent.EXTRA_SUBJECT, "${Localization.getString("support_label", lang)} - Ghassanstore")
                        }
                        // No mail app installed → ActivityNotFoundException
                        // used to crash the screen on tap.
                        try {
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            Toast.makeText(context, Localization.getString("no_mail_app", lang).takeIf { it != "no_mail_app" } ?: "لا يوجد تطبيق بريد على جهازك", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 64.dp),
                    color = LocalAppColors.current.border,
                    thickness = 0.5.dp
                )
                SettingsRow(
                    title = Localization.getString("faq_label", lang),
                    subtitle = Localization.getString("faq_subtitle", lang),
                    icon = Icons.AutoMirrored.Rounded.Help,
                    tint = MaterialTheme.colorScheme.tertiary,
                    onClick = {
                        Toast.makeText(context, Localization.getString("help_center_soon", lang), Toast.LENGTH_SHORT).show()
                    }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 64.dp),
                    color = LocalAppColors.current.border,
                    thickness = 0.5.dp
                )
                val crashPrefs = remember(context) {
                    context.getSharedPreferences("ghassanstore_ui_prefs", Context.MODE_PRIVATE)
                }
                var crashEnabled by remember {
                    // Mirrors GhassanStoreApplication.initCrashReporting(),
                    // which enables collection by default: the old false here
                    // showed "Off" while reports were actually being sent.
                    mutableStateOf(crashPrefs.getBoolean("crashlytics_enabled", true))
                }
                SettingsRow(
                    title = if (lang == AppLanguage.ARABIC) "تقارير الأعطال" else "Crash reports",
                    subtitle = if (crashEnabled) {
                        if (lang == AppLanguage.ARABIC) "مفعّلة — تساعدنا نصلح الأخطاء" else "On — helps us fix bugs"
                    } else {
                        if (lang == AppLanguage.ARABIC) "متوقفة — اضغط للتفعيل" else "Off — tap to enable"
                    },
                    icon = Icons.Rounded.BugReport,
                    tint = LocalAppColors.current.warning,
                    onClick = {
                        crashEnabled = !crashEnabled
                        crashPrefs.edit().putBoolean("crashlytics_enabled", crashEnabled).apply()
                        try {
                            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                                .setCrashlyticsCollectionEnabled(crashEnabled)
                        } catch (_: Exception) { }
                        Toast.makeText(
                            context,
                            if (lang == AppLanguage.ARABIC) {
                                if (crashEnabled) "تم تفعيل تقارير الأعطال" else "تم إيقاف تقارير الأعطال"
                            } else {
                                if (crashEnabled) "Crash reports enabled" else "Crash reports disabled"
                            },
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
        SectionHeader(text = Localization.getString("account_section", lang))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
        ) {
            Column {
                SettingsRow(
                    title = Localization.getString("pro_mode_title", lang),
                    subtitle = if (currentUser?.isProfessional == true) {
                        Localization.getString("pro_mode_active_subtitle", lang)
                    } else {
                        Localization.getString("pro_mode_subtitle", lang)
                    },
                    icon = Icons.Rounded.Storefront,
                    tint = Color(0xFF9333EA),
                    onClick = { onNavigateToProfessionalMode() }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 64.dp),
                    color = LocalAppColors.current.border,
                    thickness = 0.5.dp
                )
                SettingsRow(
                    title = Localization.getString("account_settings", lang),
                    subtitle = Localization.getString("account_settings_subtitle", lang),
                    icon = Icons.Rounded.ManageAccounts,
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = { onNavigateToAccountSettings() }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 64.dp),
                    color = LocalAppColors.current.border,
                    thickness = 0.5.dp
                )
                SettingsRow(
                    title = Localization.getString("privacy_label", lang),
                    subtitle = Localization.getString("privacy_subtitle", lang),
                    icon = Icons.Rounded.Policy,
                    tint = MaterialTheme.colorScheme.secondary,
                    onClick = { onNavigateToPrivacy() }
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .border(1.dp, LocalAppColors.current.border, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
                .clickable { showLogoutConfirm = true }
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(MaterialTheme.colorScheme.error, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Logout,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = Localization.getString("logout", lang),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = Localization.getString("logout_subtitle", lang),
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(32.dp))
        Text(
            text = "Ghassanstore v${com.example.BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.labelSmall,
            color = LocalAppColors.current.onSurfaceDim,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 32.dp),
            textAlign = TextAlign.Center
        )
    }
    if (showLogoutConfirm) {
        AlertDialog(
            onDismissRequest = { showLogoutConfirm = false },
            containerColor = LocalAppColors.current.surface,
            shape = RoundedCornerShape(20.dp),
            title = { Text(Localization.getString("logout", lang), fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground) },
            text = { Text(Localization.getString("logout_subtitle", lang), style = MaterialTheme.typography.bodySmall, color = LocalAppColors.current.onSurfaceMuted) },
            confirmButton = {
                Button(
                    onClick = { showLogoutConfirm = false; authViewModel.logout() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(Localization.getString("logout", lang), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                OutlinedButton(onClick = { showLogoutConfirm = false }, shape = RoundedCornerShape(12.dp)) {
                    Text(Localization.getString("cancel", lang))
                }
            }
        )
    }
    if (showLangDialog) {
        AlertDialog(
            onDismissRequest = { showLangDialog = false },
            containerColor = LocalAppColors.current.surface,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    text = Localization.getString("select_language", lang),
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onBackground
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppLanguage.entries.forEach { appLang ->
                        val isSelected = appLang == lang
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                    else LocalAppColors.current.surfaceVariant
                                )
                                .border(
                                    width = if (isSelected) 1.5.dp else 0.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else Color.Transparent,
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable {
                                    authViewModel.setLanguage(appLang)
                                    showLangDialog = false
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = appLang.displayName,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else LocalAppColors.current.onBackground
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {}
        )
    }
    if (showClearCacheDialog) {
        AlertDialog(
            onDismissRequest = { showClearCacheDialog = false },
            containerColor = LocalAppColors.current.surface,
            shape = RoundedCornerShape(20.dp),
            icon = {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(LocalAppColors.current.warning, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.CleaningServices,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }
            },
            title = {
                Text(
                    text = Localization.getString("clear_cache_confirm", lang),
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onBackground
                )
            },
            text = {
                Text(
                    text = Localization.getString("clear_cache_body", lang),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalAppColors.current.onSurfaceMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearCacheDialog = false
                        cacheScope.launch(Dispatchers.IO) {
                            try {
                                coil3.SingletonImageLoader.get(context).let { loader ->
                                    loader.diskCache?.clear()
                                    loader.memoryCache?.clear()
                                }
                            } catch (_: Exception) { }
                            try {
                                com.example.data.media.ExoPlayerCache.trimShared()
                            } catch (_: Exception) {}
                            runCatching {
                                context.cacheDir.listFiles()?.forEach { file ->
                                    if (file.name != "reel_video_cache") runCatching { file.deleteRecursively() }
                                }
                            }
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, Localization.getString("cache_cleared", lang), Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(Localization.getString("clear", lang), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showClearCacheDialog = false },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = LocalAppColors.current.onSurfaceMuted)
                ) {
                    Text(Localization.getString("cancel", lang))
                }
            }
        )
    }
    if (showSecurityDialog) {
        AlertDialog(
            onDismissRequest = { showSecurityDialog = false },
            containerColor = LocalAppColors.current.surface,
            shape = RoundedCornerShape(20.dp),
            icon = {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }
            },
            title = {
                Text(
                    text = Localization.getString("security_settings", lang),
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onBackground
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecurityCard(
                        icon = Icons.Rounded.Lock,
                        title = Localization.getString("change_password", lang),
                        subtitle = Localization.getString("change_password_subtitle", lang),
                        tint = MaterialTheme.colorScheme.primary
                    ) {
                        Toast.makeText(context, Localization.getString("soon_backend", lang), Toast.LENGTH_SHORT).show()
                    }
                    SecurityCard(
                        icon = Icons.Rounded.Fingerprint,
                        title = Localization.getString("biometric", lang),
                        subtitle = Localization.getString("biometric_subtitle", lang),
                        tint = LocalAppColors.current.success
                    ) {
                        Toast.makeText(context, Localization.getString("soon", lang), Toast.LENGTH_SHORT).show()
                    }
                    SecurityCard(
                        icon = Icons.Rounded.Devices,
                        title = Localization.getString("connected_devices", lang),
                        subtitle = Localization.getString("connected_devices_subtitle", lang),
                        tint = MaterialTheme.colorScheme.secondary
                    ) {
                        Toast.makeText(context, Localization.getString("soon", lang), Toast.LENGTH_SHORT).show()
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { showSecurityDialog = false },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(Localization.getString("close", lang), fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}
@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.ExtraBold,
        color = LocalAppColors.current.onSurfaceMuted,
        modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 10.dp)
    )
}
@Composable
private fun ThemeModeCard(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    gradient: List<Color>,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .height(80.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (isSelected) Brush.linearGradient(gradient)
                else Brush.linearGradient(listOf(LocalAppColors.current.surfaceVariant, LocalAppColors.current.surfaceVariant))
            )
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) gradient[0].copy(alpha = 0.6f) else LocalAppColors.current.border,
                shape = RoundedCornerShape(14.dp)
            )
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted,
                modifier = Modifier.size(26.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                color = if (isSelected) Color.White else LocalAppColors.current.onSurfaceMuted
            )
        }
    }
}
@Composable
private fun SettingsRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .background(tint.copy(alpha = 0.12f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = tint,
                modifier = Modifier.size(22.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = LocalAppColors.current.onBackground
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = LocalAppColors.current.onSurfaceMuted,
                maxLines = 1
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            contentDescription = null,
            tint = LocalAppColors.current.onSurfaceDim,
            modifier = Modifier.size(20.dp)
        )
    }
}
@Composable
private fun SecurityCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(LocalAppColors.current.surfaceVariant)
            .clickable { onClick() }
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(tint.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = LocalAppColors.current.onBackground
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = LocalAppColors.current.onSurfaceMuted
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            contentDescription = null,
            tint = LocalAppColors.current.onSurfaceDim,
            modifier = Modifier.size(18.dp)
        )
    }
}
// (Dead launchWhatsAppOwner/launchBugReportEmail helpers removed — zero
// call sites; the support row above opens mailto directly with a guard.)
