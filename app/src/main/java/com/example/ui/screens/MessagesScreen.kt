package com.example.ui.screens
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.ui.components.AppSpacing
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.ChatViewModel
import com.example.ui.viewmodel.ConversationUiModel
import kotlin.math.abs
import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessagesScreen(
    chatViewModel: ChatViewModel = hiltViewModel(),
    onBack: () -> Unit,
    onNavigateToChat: (String) -> Unit,
    onNewChat: () -> Unit = {},
    modifier: Modifier = Modifier,
    lang: AppLanguage = AppLanguage.ARABIC
) {
    var searchQuery by remember { mutableStateOf("") }
    val conversations by chatViewModel.conversations.collectAsStateWithLifecycle()
    val isLoading by chatViewModel.isLoading.collectAsStateWithLifecycle()
    // A failed load used to render the empty state with no explanation.
    val error by chatViewModel.error.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        chatViewModel.fetchConversations()
    }
    val filteredConversations = remember(conversations, searchQuery) {
        if (searchQuery.isBlank()) conversations
        else conversations.filter {
            it.name.contains(searchQuery, ignoreCase = true) ||
            it.lastMessage.contains(searchQuery, ignoreCase = true)
        }
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        val bannerCtx = androidx.compose.ui.platform.LocalContext.current
        val isOfflineNow by produceState(initialValue = !com.example.core.util.ConnectivityUtil.isOnline(bannerCtx)) {
            val cm = bannerCtx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { value = false }
                override fun onLost(network: android.net.Network) {
                    value = !com.example.core.util.ConnectivityUtil.isOnline(bannerCtx)
                }
            }
            try {
                cm.registerDefaultNetworkCallback(cb)
            } catch (_: Exception) {}
            awaitDispose {
                try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {}
            }
        }
        com.example.ui.components.OfflineBanner(
            isOffline = isOfflineNow,
            onRetry = { chatViewModel.fetchConversations() }
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            LocalAppColors.current.surface,
                            LocalAppColors.current.background.copy(alpha = 0.0f)
                        )
                    )
                )
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(LocalAppColors.current.surfaceVariant)
                    .clickable { onBack() }
                    .align(Alignment.CenterStart),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "رجوع",
                    tint = LocalAppColors.current.onBackground,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = Localization.getString("messages_title", lang),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = LocalAppColors.current.onBackground
                )
                val totalUnread = filteredConversations.sumOf { it.unreadCount }
                if (totalUnread > 0) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "$totalUnread رسالة غير مقروءة",
                        style = MaterialTheme.typography.labelSmall,
                        color = BrandLight.copy(alpha = 0.8f)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(BrandLight.copy(alpha = 0.15f))
                    .border(1.dp, BrandLight.copy(alpha = 0.3f), CircleShape)
                    .clickable { onNewChat() }
                    .align(Alignment.CenterEnd),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.AddComment,
                    contentDescription = null,
                    tint = BrandLight,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm)
                .clip(RoundedCornerShape(14.dp))
                .background(LocalAppColors.current.surfaceVariant)
                .border(
                    1.dp,
                    LocalAppColors.current.border,
                    RoundedCornerShape(14.dp)
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                tint = LocalAppColors.current.onSurfaceMuted,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(10.dp))
            androidx.compose.foundation.text.BasicTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.weight(1f),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = LocalAppColors.current.onBackground
                ),
                singleLine = true,
                decorationBox = { inner ->
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = Localization.getString("search_conversations", lang),
                            style = MaterialTheme.typography.bodyMedium,
                            color = LocalAppColors.current.onSurfaceMuted
                        )
                    }
                    inner()
                }
            )
            AnimatedVisibility(visible = searchQuery.isNotEmpty()) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "مسح",
                    tint = LocalAppColors.current.onSurfaceMuted,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { searchQuery = "" }
                )
            }
        }
        if (isLoading) {
            MessagesLoadingState()
        } else if (error != null && conversations.isEmpty()) {
            ErrorState(
                message = error ?: "",
                onRetry = {
                    chatViewModel.clearError()
                    chatViewModel.fetchConversations()
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            AnimatedContent(
                targetState = filteredConversations.isEmpty(),
                transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(300)) },
                label = "messages_content"
            ) { isEmpty ->
                if (isEmpty) {
                    MessagesEmptyState(hasSearchQuery = searchQuery.isNotBlank(), lang = lang)
                } else {
                    // The set of ids that already played their entrance
                    // animation lived inside the AnimatedContent content
                    // lambda, so it was reset on every empty/non-empty
                    // transition, and it was MUTATED DURING COMPOSITION,
                    // which is a state-write violation and can throw under
                    // concurrent modification.
                    val animatedConversationIds = remember { mutableStateListOf<String>() }
                    LaunchedEffect(filteredConversations.map { it.id }) {
                        filteredConversations.take(12).forEach { conv ->
                            if (conv.id !in animatedConversationIds) {
                                animatedConversationIds.add(conv.id)
                            }
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = AppSpacing.xxl)
                    ) {
                        itemsIndexed(
                            filteredConversations,
                            key = { _, conv -> conv.id }
                        ) { index, conv ->
                            val shouldAnimate = index < 12
                            PremiumConversationItem(
                                conversation = conv,
                                index = index,
                                animateIn = shouldAnimate,
                                onClick = { onNavigateToChat(conv.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}
@Composable
private fun MessagesLoadingState() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = AppSpacing.md)
    ) {
        repeat(6) {
            ShimmerPlaceholder(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm)
                    .height(74.dp)
            )
        }
    }
}
@Composable
private fun MessagesEmptyState(hasSearchQuery: Boolean, lang: AppLanguage = AppLanguage.ARABIC) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(AppSpacing.xl),
        contentAlignment = Alignment.Center
    ) {
        if (hasSearchQuery) {
            EmptyState(
                icon = Icons.Default.SearchOff,
                title = Localization.getString("no_results", lang),
                subtitle = Localization.getString("no_matching_conversations", lang)
            )
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AppSpacing.lg)
            ) {
                Box(
                    modifier = Modifier
                        .size(100.dp)
                        .background(
                            Brush.radialGradient(
                                listOf(BrandLight.copy(alpha = 0.25f), Color.Transparent)
                            ),
                            CircleShape
                        )
                        .border(1.dp, BrandLight.copy(alpha = 0.3f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.ChatBubbleOutline,
                        contentDescription = null,
                        tint = BrandLight.copy(alpha = 0.8f),
                        modifier = Modifier.size(44.dp)
                    )
                }
                Text(
                    text = Localization.getString("no_messages_yet", lang),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onBackground
                )
                Text(
                    text = Localization.getString("conversations_appear_here", lang),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalAppColors.current.onSurfaceMuted,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                GsBadge(
                    text = Localization.getString("coming_soon_badge", lang),
                    color = Gold
                )
            }
        }
    }
}
@Composable
fun PremiumConversationItem(
    conversation: ConversationUiModel,
    index: Int,
    animateIn: Boolean = true,
    onClick: () -> Unit
) {
    val avatarInitial = conversation.name.take(1).uppercase()
    val avatarGradients = remember(avatarInitial) {
        val palettes = listOf(
            listOf(Color(0xFF7C3AED), Color(0xFF6366F1)),
            listOf(Color(0xFF2563EB), Color(0xFF38BDF8)),
            listOf(Color(0xFF059669), Color(0xFF34D399)),
            listOf(Color(0xFFD97706), Color(0xFFFBBF24)),
            listOf(Color(0xFFDC2626), Color(0xFFF87171)),
            listOf(Color(0xFF7C3AED), Color(0xFFEC4899))
        )
        palettes[Math.floorMod(avatarInitial.hashCode(), palettes.size)]
    }
    val hasUnread = conversation.unreadCount > 0
    val enterAnim = remember { Animatable(if (animateIn) 0f else 1f) }
    LaunchedEffect(animateIn) {
        if (!animateIn) return@LaunchedEffect
        kotlinx.coroutines.delay(index * 40L)
        enterAnim.animateTo(1f, tween(300, easing = FastOutSlowInEasing))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = enterAnim.value }
            .clickable { onClick() }
            .background(
                if (hasUnread) BrandLight.copy(alpha = 0.03f) else Color.Transparent
            )
            .padding(horizontal = AppSpacing.lg, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.md)
    ) {
        Box {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .shadow(
                        elevation = if (hasUnread) 6.dp else 0.dp,
                        shape = CircleShape,
                        ambientColor = avatarGradients.first().copy(alpha = 0.4f),
                        spotColor = avatarGradients.first().copy(alpha = 0.4f)
                    )
                    .clip(CircleShape)
                    .background(Brush.linearGradient(avatarGradients)),
                contentAlignment = Alignment.Center
            ) {
                if (conversation.otherUserAvatar.isNotEmpty()) {
                    coil3.compose.AsyncImage(
                        model = conversation.otherUserAvatar,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop
                    )
                } else {
                    Text(
                        text = avatarInitial,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 22.sp
                    )
                }
            }
            if (conversation.otherUserOnline) {
                Box(
                    modifier = Modifier
                        .size(15.dp)
                        .align(Alignment.BottomEnd)
                        .border(2.dp, LocalAppColors.current.background, CircleShape)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(listOf(SuccessLight, Success))
                        )
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = conversation.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (hasUnread) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = LocalAppColors.current.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = conversation.time,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasUnread) Color(0xFF25D366) else LocalAppColors.current.onSurfaceMuted,
                    fontWeight = if (hasUnread) FontWeight.SemiBold else FontWeight.Normal
                )
            }
            Spacer(Modifier.height(3.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = conversation.lastMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (hasUnread) LocalAppColors.current.onSurface else LocalAppColors.current.onSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (hasUnread) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .shadow(
                                elevation = 4.dp,
                                shape = CircleShape,
                                ambientColor = Color(0xFF25D366).copy(alpha = 0.6f),
                                spotColor = Color(0xFF25D366).copy(alpha = 0.6f)
                            )
                            .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF25D366))
                            .padding(horizontal = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (conversation.unreadCount > 99) "99+" else conversation.unreadCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        )
                    }
                }
            }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (AppSpacing.lg + 58.dp + AppSpacing.md))
            .height(0.5.dp)
            .background(LocalAppColors.current.border)
    )
}
@Composable
fun ConversationItem(
    conversation: ConversationUiModel,
    onClick: () -> Unit
) = PremiumConversationItem(conversation = conversation, index = 0, onClick = onClick)
