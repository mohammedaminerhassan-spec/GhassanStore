package com.ghassanstore.app.ui.navigation.components
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.ghassanstore.app.core.localization.AppLanguage
import com.ghassanstore.app.core.localization.Localization
import com.ghassanstore.app.data.database.MerchantEntity
import com.ghassanstore.app.ui.navigation.Screen
import com.ghassanstore.app.ui.theme.*
import com.ghassanstore.app.ui.viewmodel.AuthViewModel
import androidx.core.net.toUri
@Composable
fun DrawerContent(
    authViewModel: AuthViewModel,
    user: MerchantEntity?,
    lang: AppLanguage,
    navController: NavHostController,
    unreadNotifCount: Int,
    onCloseDrawer: () -> Unit,
    onShowPrivacy: () -> Unit,
    onLoginClick: () -> Unit = {},
    context: Context
) {
    val currentRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    var showLogoutConfirm by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
        Spacer(Modifier.height(16.dp))
        if (user != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(24.dp))
                        .background(BrandLight.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        user.name.trim().firstOrNull()?.toString()?.uppercase() ?: "?",
                        fontWeight = FontWeight.Bold,
                        color = BrandLight
                    )
                }
                Column {
                    Text(
                        user.name,
                        fontWeight = FontWeight.Bold,
                        color = LocalAppColors.current.onBackground,
                        maxLines = 1
                    )
                    Text(
                        if (user.isProfessional) "حساب تجاري" else "حساب شخصي",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (user.isProfessional) BrandLight else LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
            HorizontalDivider(color = LocalAppColors.current.border)
            Spacer(Modifier.height(8.dp))
        }
        DrawerNavItem(
            label = Localization.getString("nav_notifications", lang),
            icon = Icons.Default.Notifications,
            isSelected = currentRoute == Screen.Notifications.route,
            badge = if (unreadNotifCount > 0) unreadNotifCount else null,
            onClick = {
                navController.navigate(Screen.Notifications.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("nav_messages", lang),
            icon = Icons.AutoMirrored.Filled.Message,
            isSelected = currentRoute == Screen.Messages.route,
            onClick = {
                navController.navigate(Screen.Messages.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("stores", lang),
            icon = Icons.Default.Storefront,
            isSelected = currentRoute == Screen.Merchants.route,
            onClick = {
                navController.navigate(Screen.Merchants.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("nav_ai", lang),
            icon = Icons.Default.SmartToy,
            isSelected = currentRoute == Screen.AiChat.route,
            onClick = {
                navController.navigate(Screen.AiChat.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("nav_favorites", lang),
            icon = Icons.Default.Favorite,
            isSelected = currentRoute == Screen.Favorites.route,
            onClick = {
                navController.navigate(Screen.Favorites.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("nav_orders", lang),
            icon = Icons.AutoMirrored.Filled.ReceiptLong,
            isSelected = currentRoute == Screen.Orders.route,
            onClick = {
                navController.navigate(Screen.Orders.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        if (user?.isProfessional == true) {
            DrawerNavItem(
                label = Localization.getString("nav_content", lang),
                icon = Icons.Default.Dashboard,
                isSelected = currentRoute == Screen.ContentManagement.route,
                onClick = {
                    navController.navigate(Screen.ContentManagement.route) { launchSingleTop = true }
                    onCloseDrawer()
                }
            )
            DrawerNavItem(
                label = Localization.getString("nav_subscription", lang),
                icon = Icons.Default.WorkspacePremium,
                isSelected = currentRoute == Screen.Subscription.route,
                onClick = {
                    navController.navigate(Screen.Subscription.route) { launchSingleTop = true }
                    onCloseDrawer()
                }
            )
        }
        HorizontalDivider(color = LocalAppColors.current.border, modifier = Modifier.padding(vertical = 8.dp))
        DrawerNavItem(
            label = Localization.getString("nav_settings", lang),
            icon = Icons.Default.Settings,
            isSelected = currentRoute == Screen.Settings.route,
            onClick = {
                navController.navigate(Screen.Settings.route) { launchSingleTop = true }
                onCloseDrawer()
            }
        )
        DrawerNavItem(
            label = Localization.getString("nav_privacy", lang),
            icon = Icons.Default.Shield,
            isSelected = false,
            onClick = { onShowPrivacy(); onCloseDrawer() }
        )
        DrawerNavItem(
            label = Localization.getString("nav_support", lang),
            icon = Icons.Default.Support,
            isSelected = false,
            onClick = { launchWhatsAppSupport(context); onCloseDrawer() }
        )
        }
        HorizontalDivider(color = LocalAppColors.current.border)
        Spacer(Modifier.height(8.dp))
        if (user == null) {
            DrawerNavItem(
                label = "تسجيل الدخول",
                icon = Icons.AutoMirrored.Filled.Login,
                isSelected = currentRoute == Screen.Login.route,
                onClick = { onLoginClick(); onCloseDrawer() }
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(com.ghassanstore.app.ui.components.AppRadius.md))
                    .clickable { showLogoutConfirm = true }
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ExitToApp, null, tint = Error, modifier = Modifier.size(22.dp))
                    Text(Localization.getString("logout", lang), fontWeight = FontWeight.Bold, color = Error, fontSize = 15.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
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
                    onClick = {
                        showLogoutConfirm = false
                        authViewModel.logout()
                        onCloseDrawer()
                    },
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
}
@Composable
private fun DrawerNavItem(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    badge: Int? = null,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(com.ghassanstore.app.ui.components.AppRadius.md))
            .background(if (isSelected) BrandLight.copy(alpha = 0.15f) else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, label, tint = if (isSelected) BrandLight else LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(22.dp))
            Text(label, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold, color = if (isSelected) BrandLight else LocalAppColors.current.onBackground, fontSize = 15.sp, modifier = Modifier.weight(1f))
            if (badge != null && badge > 0) {
                Box(modifier = Modifier.size(20.dp).background(Error, androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
                    Text(if (badge > 9) "9+" else badge.toString(), color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
fun launchWhatsAppSupport(context: Context) {
    val phone = com.ghassanstore.app.core.common.SupportContact.WHATSAPP_NUMBER
    val msg = "مرحباً، أود الاستفسار عن الدعم الفني لتطبيق Ghassanstore."
    try {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            data = "https://api.whatsapp.com/send?phone=$phone&text=${java.net.URLEncoder.encode(msg, "UTF-8")}".toUri()
        }
        context.startActivity(intent)
    } catch (_: Exception) {}
}
