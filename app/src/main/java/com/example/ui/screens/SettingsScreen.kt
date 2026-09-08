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
import androidx.hilt.navigation.compose.hiltViewModel

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
private val Purple1 = Color(0xFF7C3AED)
private val Purple2 = Color(0xFF6366F1)
private val Purple3 = Color(0xFF8B5CF6)
private val Indigo1 = Color(0xFF4F46E5)
private val Green1 = Color(0xFF10B981)
private val Green2 = Color(0xFF059669)
private val Blue1 = Color(0xFF3B82F6)
private val Blue2 = Color(0xFF2563EB)
private val Orange1 = Color(0xFFF59E0B)
private val Orange2 = Color(0xFFD97706)
private val Red1 = Color(0xFFEF4444)
private val Red2 = Color(0xFFDC2626)
private val Cyan1 = Color(0xFF06B6D4)
private val Cyan2 = Color(0xFF0891B2)
private val Pink1 = Color(0xFFEC4899)
private val Pink2 = Color(0xFFDB2777)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: ShopViewModel,
    authViewModel: com.example.ui.viewmodel.AuthViewModel,
    onNavigateToProfile: () -> Unit = {},
    onNavigateToSubscription: () -> Unit = {},
    onNavigateToPrivacy: () -> Unit = {},
    onNavigateToAccountSettings: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val isDark by authViewModel.isDarkTheme.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val isPremium by authViewModel.isPremium.collectAsStateWithLifecycle()
    val subscriptionPlan by viewModel.subscriptionPlan.collectAsStateWithLifecycle()
    val subscriptionTier by viewModel.subscriptionTier.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    // Coil 3 cache clear is suspend — lifecycle-aware scope for the dialog action.
    val cacheScope = rememberCoroutineScope()

    var showLangDialog by remember { mutableStateOf(false) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var showSecurityDialog by remember { mutableStateOf(false) }
    // Entrance: fade + rise on open
    var screenVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { screenVisible = true }
    var selectedTheme by remember(isDark) {
        mutableStateOf(if (isDark) "dark" else "light")
    }

    val merchantName = currentUser?.name ?: "Ghassanstore"
    val merchantEmail = currentUser?.email ?: "merchant@ghassanstore.ma"

    // Shimmer animation
    val infiniteTransition = rememberInfiniteTransition(label = "shimmer")
    val shimmerOffset by infiniteTransition.animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_offset"
    )

    AnimatedVisibility(
        visible = screenVisible,
        enter = fadeIn(tween(450)) + slideInVertically(tween(450)) { it / 6 },
        modifier = Modifier.fillMaxSize()
    ) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        // ── Header ────────────────────────────────────────────
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF1A0A3D),
                            Color(0xFF2D1B69).copy(alpha = 0.5f),
                            LocalAppColors.current.background
                        )
                    )
                )
                .padding(AppSpacing.lg)
        ) {
            Column {
                Text(
                    text = Localization.getString("settings", lang),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White
                )
                Text(
                    text = Localization.getString("settings_subtitle", lang),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF9CA3AF),
                    modifier = Modifier.padding(top = AppSpacing.xs)
                )
            }

            // Premium Badge
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        if (isPremium) {
                            if (subscriptionTier.isGold) Brush.linearGradient(listOf(Orange1, Orange2))
                            else Brush.linearGradient(listOf(Purple1, Purple2))
                        } else {
                            Brush.linearGradient(listOf(Purple3, Purple1))
                        }
                    )
                    .clickable { onNavigateToSubscription() }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.White.copy(alpha = 0.4f),
                                    Color.Transparent
                                ),
                                start = androidx.compose.ui.geometry.Offset(shimmerOffset * 300f, 0f),
                                end = androidx.compose.ui.geometry.Offset((shimmerOffset + 0.5f) * 300f, 200f)
                            )
                        )
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(
                        if (isPremium) {
                            if (subscriptionTier.isGold) Icons.Default.EmojiEvents else Icons.Default.Verified
                        } else Icons.Default.WorkspacePremium,
                        contentDescription = "Premium",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        if (isPremium) subscriptionTier.displayNameAr else Localization.getString("upgrade_account", lang),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // ── Account Card ──────────────────────────────────────
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .shadow(4.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
                .clickable { onNavigateToProfile() }
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .shadow(6.dp, CircleShape)
                        .background(
                            Brush.linearGradient(listOf(Purple1, Indigo1)),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = merchantName.take(1).uppercase(),
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                        fontSize = 22.sp
                    )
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
                                contentDescription = "Premium",
                                tint = if (subscriptionTier.isGold) Orange1 else Purple1,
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
                            color = if (subscriptionTier.isGold) Orange1 else Purple1
                        )
                    } else {
                        GsBadge(text = Localization.getString("active_seller", lang), color = Green1)
                    }
                }
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = LocalAppColors.current.onSurfaceMuted
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // ── Appearance Section ────────────────────────────────
        SectionHeader(text = Localization.getString("appearance_section", lang))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .shadow(3.dp, RoundedCornerShape(16.dp))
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
                        gradient = listOf(Color(0xFF1E1B4B), Color(0xFF312E81)),
                        modifier = Modifier.weight(1f)
                    ) {
                        selectedTheme = "dark"
                        authViewModel.toggleDarkTheme(true)
                    }
                    ThemeModeCard(
                        label = Localization.getString("light_mode_label", lang),
                        icon = Icons.Rounded.LightMode,
                        isSelected = selectedTheme == "light",
                        gradient = listOf(Color(0xFFFEF3C7), Color(0xFFFDE68A)),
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
                .shadow(3.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
        ) {
            Column {
                SettingsRow(
                    title = Localization.getString("language_label", lang),
                    subtitle = lang.displayName,
                    icon = Icons.Rounded.Language,
                    gradient = listOf(Blue1, Blue2),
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
                    gradient = listOf(Purple1, Purple2),
                    onClick = { showSecurityDialog = true }
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // ── Data & Storage Section ─────────────────────────────
        // NOTE: security row lives ONCE in Appearance box above (dedup fix) —
        // hna ghir clear-cache bach mayt3awdch.
        SectionHeader(text = Localization.getString("security_section", lang))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .shadow(3.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
        ) {
            Column {
                SettingsRow(
                    title = Localization.getString("clear_cache", lang),
                    subtitle = Localization.getString("clear_cache_subtitle", lang),
                    icon = Icons.Rounded.CleaningServices,
                    gradient = listOf(Orange1, Orange2),
                    onClick = { showClearCacheDialog = true }
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // ── Premium Features Section ────────────────────────────
        if (isPremium) {
            SectionHeader(text = Localization.getString("premium_features", lang))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .shadow(4.dp, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.linearGradient(
                            colors = if (subscriptionTier.isGold) listOf(Color(0xFF78350F), Color(0xFF92400E))
                            else listOf(Color(0xFF2E1065), Color(0xFF3B0764))
                        )
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (subscriptionTier.isGold) Icons.Default.EmojiEvents else Icons.Default.WorkspacePremium,
                            contentDescription = null,
                            tint = if (subscriptionTier.isGold) Orange1 else Purple3,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "الباقة ${subscriptionTier.displayNameAr} مفعلة",
                            fontWeight = FontWeight.Bold,
                            color = if (subscriptionTier.isGold) Orange1 else Purple3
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
                                        if (enabled) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.05f),
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (enabled) Green1 else Color(0xFF6B7280),
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (enabled) Color.White else Color(0xFF9CA3AF)
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            if (enabled) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = Green1,
                                    modifier = Modifier.size(16.dp)
                                )
                            } else {
                                Icon(
                                    Icons.Default.Cancel,
                                    contentDescription = null,
                                    tint = Color(0xFF6B7280),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }

        // ── Support Section ────────────────────────────────────
        SectionHeader(text = Localization.getString("support_section", lang))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .shadow(3.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
        ) {
            Column {
                SettingsRow(
                    title = Localization.getString("support_label", lang),
                    subtitle = "rachidaamarbach@gmail.com",
                    icon = Icons.Rounded.Email,
                    gradient = listOf(Red1, Red2),
                    onClick = {
                        val intent = Intent(Intent.ACTION_SENDTO).apply {
                            data = Uri.parse("mailto:rachidaamarbach@gmail.com")
                            putExtra(Intent.EXTRA_SUBJECT, "${Localization.getString("support_label", lang)} - Ghassanstore")
                        }
                        context.startActivity(intent)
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
                    icon = Icons.Rounded.Help,
                    gradient = listOf(Cyan1, Cyan2),
                    onClick = {
                        Toast.makeText(context, Localization.getString("help_center_soon", lang), Toast.LENGTH_SHORT).show()
                    }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 64.dp),
                    color = LocalAppColors.current.border,
                    thickness = 0.5.dp
                )
                // Crash reports opt-in (Crashlytics OFF by default — privacy first).
                // Tapping toggles collection at runtime; takes effect immediately.
                val crashPrefs = remember(context) {
                    context.getSharedPreferences("ghassanstore_ui_prefs", Context.MODE_PRIVATE)
                }
                var crashEnabled by remember {
                    mutableStateOf(crashPrefs.getBoolean("crashlytics_enabled", false))
                }
                SettingsRow(
                    title = if (lang == AppLanguage.ARABIC) "تقارير الأعطال" else "Crash reports",
                    subtitle = if (crashEnabled) {
                        if (lang == AppLanguage.ARABIC) "مفعّلة — تساعدنا نصلح الأخطاء" else "On — helps us fix bugs"
                    } else {
                        if (lang == AppLanguage.ARABIC) "متوقفة — اضغط للتفعيل" else "Off — tap to enable"
                    },
                    icon = Icons.Rounded.BugReport,
                    gradient = listOf(Orange1, Orange2),
                    onClick = {
                        crashEnabled = !crashEnabled
                        crashPrefs.edit().putBoolean("crashlytics_enabled", crashEnabled).apply()
                        try {
                            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                                .setCrashlyticsCollectionEnabled(crashEnabled)
                        } catch (_: Exception) { /* Firebase not configured — ignore */ }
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

        // ── Account Actions ────────────────────────────────────
        SectionHeader(text = Localization.getString("account_section", lang))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .shadow(3.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
        ) {
            Column {
                SettingsRow(
                    title = Localization.getString("account_settings", lang),
                    subtitle = Localization.getString("account_settings_subtitle", lang),
                    icon = Icons.Rounded.ManageAccounts,
                    gradient = listOf(Indigo1, Purple2),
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
                    gradient = listOf(Blue1, Blue2),
                    onClick = { onNavigateToPrivacy() }
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .shadow(3.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(LocalAppColors.current.surface)
                // SINGLE source: AuthViewModel.logout() clears loginResult/signupResult
                // + wipes session. Central gate f AppNavigation kaydi l Login w kayms7
                // backstack — screen ma kat-navigich b yedha (isti9lal).
                .clickable { authViewModel.logout() }
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(
                            Brush.linearGradient(listOf(Red1, Red2)),
                            RoundedCornerShape(12.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Logout,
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
                        color = Red1
                    )
                    Text(
                        text = Localization.getString("logout_subtitle", lang),
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
        }

        // ── App Version Footer ─────────────────────────────────
        Spacer(modifier = Modifier.height(32.dp))
        Text(
            text = "Ghassanstore v1.0.0 • 2026",
            style = MaterialTheme.typography.labelSmall,
            color = LocalAppColors.current.onSurfaceDim,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 32.dp),
            textAlign = TextAlign.Center
        )
    }
    }

    // ── Language Dialog ────────────────────────────────────────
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
                    AppLanguage.values().forEach { appLang ->
                        val isSelected = appLang == lang
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isSelected) BrandLight.copy(alpha = 0.15f)
                                    else LocalAppColors.current.surfaceVariant
                                )
                                .border(
                                    width = if (isSelected) 1.5.dp else 0.dp,
                                    color = if (isSelected) BrandLight.copy(alpha = 0.5f) else Color.Transparent,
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
                                color = if (isSelected) BrandLight else LocalAppColors.current.onBackground
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = BrandLight,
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

    // ── Clear Cache Dialog ─────────────────────────────────────
    if (showClearCacheDialog) {
        AlertDialog(
            onDismissRequest = { showClearCacheDialog = false },
            containerColor = LocalAppColors.current.surface,
            shape = RoundedCornerShape(20.dp),
            icon = {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(Brush.linearGradient(listOf(Orange1, Orange2)), CircleShape),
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
                        // Coil 3 + real singleton: previously built a THROWAWAY loader
                        // whose fresh caches were cleared instead of the app's
                        // (clear did nothing). Now clears the actual app caches.
                        cacheScope.launch {
                            try {
                                coil3.SingletonImageLoader.get(context).let { loader ->
                                    loader.diskCache?.clear()
                                    loader.memoryCache?.clear()
                                }
                            } catch (_: Exception) { /* cache clear is best-effort */ }
                        }
                        try {
                            context.cacheDir.listFiles()?.forEach { it.delete() }
                        } catch (_: Exception) {}
                        Toast.makeText(context, Localization.getString("cache_cleared", lang), Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BrandLight),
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

    // ── Security Dialog ────────────────────────────────────────
    if (showSecurityDialog) {
        AlertDialog(
            onDismissRequest = { showSecurityDialog = false },
            containerColor = LocalAppColors.current.surface,
            shape = RoundedCornerShape(20.dp),
            icon = {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(Brush.linearGradient(listOf(Purple1, Purple2)), CircleShape),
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
                        gradient = listOf(Purple1, Purple2)
                    ) {
                        Toast.makeText(context, Localization.getString("soon_backend", lang), Toast.LENGTH_SHORT).show()
                    }
                    SecurityCard(
                        icon = Icons.Rounded.Fingerprint,
                        title = Localization.getString("biometric", lang),
                        subtitle = Localization.getString("biometric_subtitle", lang),
                        gradient = listOf(Green1, Green2)
                    ) {
                        Toast.makeText(context, Localization.getString("soon", lang), Toast.LENGTH_SHORT).show()
                    }
                    SecurityCard(
                        icon = Icons.Rounded.Devices,
                        title = Localization.getString("connected_devices", lang),
                        subtitle = Localization.getString("connected_devices_subtitle", lang),
                        gradient = listOf(Blue1, Blue2)
                    ) {
                        Toast.makeText(context, Localization.getString("soon", lang), Toast.LENGTH_SHORT).show()
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { showSecurityDialog = false },
                    colors = ButtonDefaults.buttonColors(containerColor = BrandLight),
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
            .shadow(
                elevation = if (isSelected) 6.dp else 2.dp,
                shape = RoundedCornerShape(14.dp)
            )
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
    gradient: List<Color>,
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
                .shadow(3.dp, RoundedCornerShape(12.dp))
                .background(
                    Brush.linearGradient(gradient),
                    RoundedCornerShape(12.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = Color.White,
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
            imageVector = Icons.Default.ChevronRight,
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
    gradient: List<Color>,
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
                .background(
                    Brush.linearGradient(gradient),
                    RoundedCornerShape(10.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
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
            imageVector = Icons.Default.ChevronRight,
            contentDescription = null,
            tint = LocalAppColors.current.onSurfaceDim,
            modifier = Modifier.size(18.dp)
        )
    }
}

fun launchWhatsAppOwner(context: Context) {
    val phone = "+212785726415"
    val msg = "مرحباً، أود الاستفسار عن الدعم الفني لتطبيق Ghassanstore."
    try {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            data = Uri.parse("https://api.whatsapp.com/send?phone=$phone&text=${java.net.URLEncoder.encode(msg, "UTF-8")}")
        }
        context.startActivity(intent)
    } catch (e: Exception) {
        Toast.makeText(context, "الرجاء تثبيت تطبيق واتساب!", Toast.LENGTH_LONG).show()
    }
}

fun launchBugReportEmail(context: Context) {
    val emailIntent = Intent(Intent.ACTION_SENDTO).apply {
        data = Uri.parse("mailto:support@ghassanstore.ma")
        putExtra(Intent.EXTRA_SUBJECT, "إبلاغ عن عطل — Ghassanstore")
        putExtra(Intent.EXTRA_TEXT, "تفاصيل المشكلة:\n\nالجهاز:\nنظام التشغيل:")
    }
    try {
        context.startActivity(Intent.createChooser(emailIntent, "إرسال تقرير..."))
    } catch (e: Exception) {
        Toast.makeText(context, "لا توجد تطبيقات بريد على جهازك!", Toast.LENGTH_LONG).show()
    }
}
