package com.example.ui.screens
import android.widget.Toast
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.InAppNotification
import com.example.ui.viewmodel.NotificationViewModel
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.launch
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(
    notificationViewModel: NotificationViewModel,
    onBack: () -> Unit,
    onNotificationClick: (InAppNotification) -> Unit
) {
    val rawNotifications by notificationViewModel.notifications.collectAsStateWithLifecycle(initialValue = emptyList())
    val notifError by notificationViewModel.error.collectAsStateWithLifecycle()
    val isLoading by notificationViewModel.isLoading.collectAsStateWithLifecycle(initialValue = false)
    val notifScope = rememberCoroutineScope()
    val notifContext = androidx.compose.ui.platform.LocalContext.current
    // Surface delete/load failures (the screen never collected `error`, so a
    // failed swipe-delete vanished silently and left a ghost row).
    LaunchedEffect(notifError) {
        notifError?.let {
            Toast.makeText(notifContext, it, Toast.LENGTH_SHORT).show()
            notificationViewModel.clearError()
        }
    }
    val notifications = remember(rawNotifications) {
        rawNotifications.map { dto ->
            val rawTs = dto.eventAt
            val tsMs = when {
                // Undated notifications go to the oldest bucket (0) instead
                // of being stamped "now" and shown as fresh today-items.
                rawTs <= 0L -> 0L
                rawTs < 10_000_000_000L -> rawTs * 1000L
                else -> rawTs
            }
            InAppNotification(
                id = dto.id,
                text = dto.displayMessage.ifBlank { dto.title },
                timestamp = tsMs,
                type = dto.type,
                isRead = dto.isRead,
                metadata = dto.metadata,
                actionRoute = dto.action_route
            )
        }
    }
    // No screen-level fetch: NotificationViewModel fetches on init and
    // AppNavigation re-fetches on session change (was a triple fetch).
    val unreadCount = remember(notifications) { notifications.count { !it.isRead } }
    var selectedFilter by remember { mutableStateOf("الكل") }
    val filters = listOf("الكل", "متابعات", "إعجابات", "تعليقات", "رسائل", "طلبات")
    val filteredNotifications = remember(notifications, selectedFilter) {
        notifications.filter { notif ->
            when (selectedFilter) {
                "متابعات" -> notif.type == "follow"
                "إعجابات" -> notif.type == "like"
                "تعليقات" -> notif.type == "comment"
                "رسائل" -> notif.type == "message" || notif.type == "chat"
                "طلبات" -> notif.type == "order"
                else -> true
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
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
            GsIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                onClick = onBack,
                containerColor = LocalAppColors.current.surfaceVariant,
                tint = LocalAppColors.current.onBackground,
                modifier = Modifier.align(Alignment.CenterStart)
            )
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
            if (notifications.isNotEmpty()) {
                Text(
                    text = "تحديد الكل",
                    style = MaterialTheme.typography.labelMedium,
                    color = BrandLight,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { notificationViewModel.markAllAsRead() }
                )
            }
        }
        GsDivider()
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            items(filters, key = { it }) { filter ->
                val isSelected = selectedFilter == filter
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(AppRadius.md))
                        .background(if (isSelected) BrandLight.copy(alpha = 0.2f) else LocalAppColors.current.surfaceHigh)
                        .border(
                            width = 1.dp,
                            color = if (isSelected) BrandLight else LocalAppColors.current.border,
                            shape = RoundedCornerShape(AppRadius.md)
                        )
                        .semantics {
                            selected = isSelected
                            role = Role.Button
                        }
                        .clickable { selectedFilter = filter }
                        .padding(horizontal = AppSpacing.md, vertical = AppSpacing.sm),
                    contentAlignment = Alignment.Center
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
        PullToRefreshBox(
            isRefreshing = isLoading,
            onRefresh = { notificationViewModel.fetchNotifications() },
            modifier = Modifier.fillMaxSize()
        ) {
        if (isLoading && rawNotifications.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(top = AppSpacing.md)
            ) {
                repeat(6) {
                    ShimmerPlaceholder(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm)
                            .height(72.dp)
                    )
                }
            }
        } else if (filteredNotifications.isEmpty()) {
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
                                contentDescription = null,
                                tint = BrandLight,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    }
                    Text(
                        text = if (rawNotifications.isEmpty()) "لا توجد إشعارات بعد" else "لا توجد إشعارات في هذا التصنيف",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = LocalAppColors.current.onBackground
                    )
                    Text(
                        text = if (rawNotifications.isEmpty()) {
                            "ستظهر هنا الإشعارات المتعلقة بمنتجاتك وريلزاتك عند التفاعل معها"
                        } else {
                            "جرّب تصنيف «الكل» لعرض جميع الإشعارات"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalAppColors.current.onSurfaceMuted,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(horizontal = AppSpacing.xl)
                    )
                    if (rawNotifications.isEmpty()) Column(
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
            // Single-pass remembered partition (was: Calendar per item per
            // recomposition + `it !in today` linear scans = O(n²) jank).
            val (today, older) = remember(filteredNotifications) {
                val nowCal = Calendar.getInstance()
                val nowYear = nowCal.get(Calendar.YEAR)
                val nowDay = nowCal.get(Calendar.DAY_OF_YEAR)
                val t = mutableListOf<InAppNotification>()
                val o = mutableListOf<InAppNotification>()
                for (n in filteredNotifications) {
                    val c = Calendar.getInstance().also { it.timeInMillis = n.timestamp }
                    if (c.get(Calendar.YEAR) == nowYear && c.get(Calendar.DAY_OF_YEAR) == nowDay) t.add(n) else o.add(n)
                }
                t to o
            }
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
                DismissibleNotification(
                    notification = notif,
                    onDelete = notificationViewModel::deleteNotification,
                    onClick = { onNotificationClick(notif) }
                )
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
                DismissibleNotification(
                    notification = notif,
                    onDelete = notificationViewModel::deleteNotification,
                    onClick = { onNotificationClick(notif) }
                )
                    }
                }
                item { Spacer(modifier = Modifier.height(AppSpacing.xl)) }
            }
        }
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DismissibleNotification(
    notification: InAppNotification,
    onDelete: (String, ((Boolean) -> Unit)?) -> Unit,
    onClick: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val dismissStateHolder = remember(notification.id) { mutableStateOf<SwipeToDismissBoxState?>(null) }
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart || value == SwipeToDismissBoxValue.StartToEnd) {
                onDelete(notification.id) { ok ->
                    // Server refused: un-dismiss the row instead of leaving
                    // an invisible-but-present ghost.
                    if (!ok) scope.launch { dismissStateHolder.value?.reset() }
                }
                true
            } else false
        }
    )
    // SideEffect (not LaunchedEffect): the holder is valid immediately after
    // the first frame commits, so a fast server refusal can never race an
    // unassigned holder and leave the row dismissed.
    SideEffect { dismissStateHolder.value = dismissState }
    SwipeToDismissBox(
        state = dismissState,
        backgroundContent = { SwipeBackground(dismissState) }
    ) {
        NotificationCard(notification = notification, onClick = onClick)
    }
}
@Composable
private fun NotificationCard(notification: InAppNotification, onClick: () -> Unit) {
    val isUnread = !notification.isRead
    val (icon, iconColor) = remember(notification.type, notification.text) {
        when (notification.type) {
            "like" -> Icons.Default.Favorite to Error
            "comment" -> Icons.Default.ChatBubble to BrandLight
            "order" -> Icons.Default.ShoppingBag to Success
            "message", "chat" -> Icons.Default.ChatBubble to BrandLight
            "follow" -> Icons.Default.PersonAdd to BrandLight
            else -> when {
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
    }
    // No entrance animation: AnimatedVisibility(visible=true) replayed
    // slide/fade on every scroll-into-view of every card.
    Card(
            onClick = onClick,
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
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(iconColor.copy(alpha = 0.15f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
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
                contentDescription = null,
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
    if (timestamp <= 0L) return "غير مؤرخ"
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
                contentDescription = "حذف الإشعار",
                tint = Color.White
            )
        }
    }
}
