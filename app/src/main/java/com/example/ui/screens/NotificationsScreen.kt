package com.example.ui.screens
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.InAppNotification
import com.example.ui.viewmodel.ShopViewModel
import java.text.SimpleDateFormat
import java.util.*
import androidx.hilt.navigation.compose.hiltViewModel
import com.example.ui.viewmodel.NotificationIntelligenceViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(
    viewModel: ShopViewModel,
    onBack: () -> Unit
) {
    val notifications by viewModel.notifications.collectAsState(initial = emptyList())
    val aiViewModel: NotificationIntelligenceViewModel = hiltViewModel()
    val aiState by aiViewModel.state.collectAsStateWithLifecycle()

    // Mark all as read when screen opens
    LaunchedEffect(Unit) {
        viewModel.markAllNotificationsAsRead()
    }

    val unreadCount = remember(notifications) { notifications.count { !it.isRead } }

    var selectedFilter by remember { mutableStateOf("الكل") }
    val filters = listOf("الكل", "إعجابات", "تعليقات", "طلبات")

    var deletedNotifications by remember { mutableStateOf(setOf<String>()) }

    val filteredNotifications = remember(notifications, selectedFilter, deletedNotifications) {
        notifications.filter { notif ->
            !deletedNotifications.contains(notif.id) &&
            when (selectedFilter) {
                "إعجابات" -> notif.text.contains("إعجاب") || notif.text.contains("أعجب")
                "تعليقات" -> notif.text.contains("تعليق")
                "طلبات" -> notif.text.contains("شراء") || notif.text.contains("طلب")
                else -> true
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        // ── Top Bar ──────────────────────────────────────────────
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(LocalAppColors.current.surface, LocalAppColors.current.background)
                    )
                )
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.md)
        ) {
            // Back button
            GsIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                onClick = onBack,
                containerColor = LocalAppColors.current.surfaceVariant,
                tint = LocalAppColors.current.onBackground,
                modifier = Modifier.align(Alignment.CenterStart)
            )

            // Title
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "الإشعارات",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onBackground
                )
                if (unreadCount > 0) {
                    Text(
                        text = "$unreadCount جديد",
                        style = MaterialTheme.typography.labelSmall,
                        color = BrandLight
                    )
                }
            }

            // Mark all read button (only if there are notifications)
            if (notifications.isNotEmpty()) {
                Text(
                    text = "تحديد الكل",
                    style = MaterialTheme.typography.labelMedium,
                    color = BrandLight,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { viewModel.markAllNotificationsAsRead() }
                )
            }
        }

        GsDivider()

        // ── Filters ───────────────────────────────────────────────
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            items(filters) { filter ->
                val isSelected = selectedFilter == filter
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(AppRadius.md))
                        .background(if (isSelected) BrandLight.copy(alpha = 0.2f) else LocalAppColors.current.surfaceHigh)
                        .border(
                            width = 1.dp,
                            color = if (isSelected) BrandLight else LocalAppColors.current.border,
                            shape = RoundedCornerShape(AppRadius.md)
                        )
                        .clickable { selectedFilter = filter }
                        .padding(horizontal = AppSpacing.md, vertical = AppSpacing.sm)
                ) {
                    Text(
                        text = filter,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSelected) BrandLight else LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
        }

        // ── Content ───────────────────────────────────────────────
        if (filteredNotifications.isEmpty()) {
            // Beautiful empty state
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(AppSpacing.xl),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.lg)
                ) {
                    // Animated notification bell
                    val infiniteTransition = rememberInfiniteTransition(label = "bell")
                    val bellRotation by infiniteTransition.animateFloat(
                        initialValue = -8f,
                        targetValue = 8f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(600, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "bell_rotation"
                    )

                    Box(
                        modifier = Modifier
                            .size(120.dp)
                            .background(
                                Brush.radialGradient(
                                    listOf(BrandLight.copy(alpha = 0.2f), Color.Transparent)
                                ),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(80.dp)
                                .background(LocalAppColors.current.surfaceVariant, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Notifications,
                                contentDescription = "أيقونة",
                                tint = BrandLight,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    }

                    Text(
                        text = "لا توجد إشعارات بعد",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = LocalAppColors.current.onBackground
                    )

                    Text(
                        text = "ستظهر هنا الإشعارات المتعلقة بمنتجاتك وريلزاتك عند التفاعل معها",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalAppColors.current.onSurfaceMuted,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(horizontal = AppSpacing.xl)
                    )

                    // Preview notification types
                    Column(
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        NotificationTypeHint(
                            icon = Icons.Default.Favorite,
                            color = Error,
                            text = "إعجابات على منتجاتك"
                        )
                        NotificationTypeHint(
                            icon = Icons.Default.ChatBubble,
                            color = BrandLight,
                            text = "تعليقات على ريلزاتك"
                        )
                        NotificationTypeHint(
                            icon = Icons.Default.LocalOffer,
                            color = Gold,
                            text = "طلبات شراء وعروض"
                        )
                    }
                }
            }
        } else {
            // Grouped notifications
            val today = filteredNotifications.filter {
                val cal = Calendar.getInstance()
                val notifCal = Calendar.getInstance().also { c -> c.timeInMillis = it.timestamp }
                cal.get(Calendar.DAY_OF_YEAR) == notifCal.get(Calendar.DAY_OF_YEAR)
            }
            val older = filteredNotifications.filter { it !in today }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    horizontal = AppSpacing.lg,
                    vertical = AppSpacing.md
                ),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                if (today.isNotEmpty()) {
                    item {
                        Text(
                            text = "اليوم",
                            style = MaterialTheme.typography.labelMedium,
                            color = LocalAppColors.current.onSurfaceMuted,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(
                                vertical = AppSpacing.sm,
                                horizontal = AppSpacing.xs
                            )
                        )
                    }
                    items(today, key = { it.id }) { notif ->
                val dismissState = rememberSwipeToDismissBoxState(
                    confirmValueChange = {
                        if (it == SwipeToDismissBoxValue.EndToStart || it == SwipeToDismissBoxValue.StartToEnd) {
                            deletedNotifications = deletedNotifications + notif.id
                            true
                        } else false
                    }
                )
                SwipeToDismissBox(
                    state = dismissState,
                    backgroundContent = { SwipeBackground(dismissState) }
                ) {
                    NotificationCard(notification = notif)
                }
                    }
                }

                if (older.isNotEmpty()) {
                    item {
                        Text(
                            text = "سابقاً",
                            style = MaterialTheme.typography.labelMedium,
                            color = LocalAppColors.current.onSurfaceMuted,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(
                                top = AppSpacing.lg,
                                bottom = AppSpacing.sm,
                                start = AppSpacing.xs,
                                end = AppSpacing.xs
                            )
                        )
                    }
                    items(older, key = { it.id }) { notif ->
                val dismissState = rememberSwipeToDismissBoxState(
                    confirmValueChange = {
                        if (it == SwipeToDismissBoxValue.EndToStart || it == SwipeToDismissBoxValue.StartToEnd) {
                            deletedNotifications = deletedNotifications + notif.id
                            true
                        } else false
                    }
                )
                SwipeToDismissBox(
                    state = dismissState,
                    backgroundContent = { SwipeBackground(dismissState) }
                ) {
                    NotificationCard(notification = notif)
                }
                    }
                }

                // Bottom spacer
                item { Spacer(modifier = Modifier.height(AppSpacing.xl)) }
            }
        }
    }
}

@Composable
private fun NotificationCard(notification: InAppNotification) {
    val isUnread = !notification.isRead

    val (icon, iconColor) = remember(notification.text) {
        when {
            notification.text.contains("إعجاب") || notification.text.contains("أعجب") ->
                Icons.Default.Favorite to Error
            notification.text.contains("تعليق") ->
                Icons.Default.ChatBubble to BrandLight
            notification.text.contains("تفاعل") ->
                Icons.Default.Star to Gold
            notification.text.contains("شراء") || notification.text.contains("طلب") ->
                Icons.Default.ShoppingBag to Success
            else ->
                Icons.Default.Notifications to BrandLight
        }
    }

    AnimatedVisibility(
        visible = true,
        enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 })
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(AppRadius.md),
            colors = CardDefaults.cardColors(
                containerColor = if (isUnread) LocalAppColors.current.surface else LocalAppColors.current.surfaceVariant.copy(alpha = 0.5f)
            ),
            border = if (isUnread) BorderStroke(1.dp, BrandLight.copy(alpha = 0.3f)) else null
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(AppSpacing.lg),
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.md),
                verticalAlignment = Alignment.Top
            ) {
                // Icon container
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(iconColor.copy(alpha = 0.15f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = "أيقونة",
                        tint = iconColor,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = notification.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isUnread) LocalAppColors.current.onBackground else LocalAppColors.current.onSurfaceMuted,
                        fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                        lineHeight = 20.sp
                    )
                    Text(
                        text = formatNotifTime(notification.timestamp),
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalAppColors.current.onSurfaceDim
                    )
                }

                // Unread indicator dot
                if (isUnread) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(BrandLight, CircleShape)
                            .align(Alignment.Top)
                    )
                }
            }
        }
    }
}

@Composable
private fun NotificationTypeHint(
    icon: ImageVector,
    color: Color,
    text: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        modifier = Modifier
            .fillMaxWidth()
            .background(LocalAppColors.current.surface, RoundedCornerShape(AppRadius.sm))
            .padding(AppSpacing.md)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .background(color.copy(alpha = 0.15f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = "أيقونة",
                tint = color,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = LocalAppColors.current.onSurfaceMuted
        )
    }
}

private fun formatNotifTime(timestamp: Long): String {
    val now = System.currentTimeMillis()
    val diff = now - timestamp
    return when {
        diff < 60_000 -> "الآن"
        diff < 3_600_000 -> "${diff / 60_000} دقيقة"
        diff < 86_400_000 -> "${diff / 3_600_000} ساعة"
        else -> SimpleDateFormat("dd/MM", Locale.getDefault()).format(Date(timestamp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeBackground(dismissState: SwipeToDismissBoxState) {
    val color by animateColorAsState(
        when (dismissState.targetValue) {
            SwipeToDismissBoxValue.Settled -> Color.Transparent
            else -> Error.copy(alpha = 0.8f)
        }, label = "swipe_bg"
    )
    val alignment = when (dismissState.dismissDirection) {
        SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
        SwipeToDismissBoxValue.EndToStart -> Alignment.CenterEnd
        else -> Alignment.CenterEnd
    }
    val icon = Icons.Default.Delete

    Box(
        Modifier
            .fillMaxSize()
            .background(color, RoundedCornerShape(AppRadius.md))
            .padding(horizontal = 20.dp),
        contentAlignment = alignment
    ) {
        if (dismissState.targetValue != SwipeToDismissBoxValue.Settled) {
            Icon(
                icon,
                contentDescription = "Delete Notification",
                tint = Color.White
            )
        }
    }
}
