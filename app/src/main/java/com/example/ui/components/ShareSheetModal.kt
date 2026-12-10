package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.example.core.util.MediaUtils
import com.example.data.websocket.ProductShareDto
import com.example.ui.theme.Brand
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.ChatViewModel
import com.example.ui.viewmodel.ShopViewModel
import kotlinx.coroutines.launch

data class SharePayload(
    val title: String,
    val shareUrl: String,
    val shareText: String,
    val productShare: ProductShareDto? = null
)

private data class ShareRecipient(
    val userId: String,
    val conversationId: String?,
    val name: String,
    val avatar: String
)

private fun android.content.Context.findComponentActivity(): androidx.activity.ComponentActivity? {
    var ctx: android.content.Context = this
    while (true) {
        if (ctx is androidx.activity.ComponentActivity) return ctx
        ctx = (ctx as? android.content.ContextWrapper)?.baseContext ?: return null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheetModal(
    payload: SharePayload,
    onDismiss: () -> Unit,
    chatViewModel: ChatViewModel? = null,
    shopViewModel: ShopViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    // Inside a NavHost destination the default hiltViewModel() would create a
    // SECOND ChatViewModel (its own WebSocket collectors, and on dispose it
    // clears the shared active conversation). Resolve the activity-scoped one.
    val chatVm: ChatViewModel = chatViewModel ?: run {
        val activity = context.findComponentActivity()
        if (activity != null) hiltViewModel(activity) else hiltViewModel()
    }
    val colors = LocalAppColors.current
    val scope = rememberCoroutineScope()

    val conversations by chatVm.conversations.collectAsStateWithLifecycle()
    val merchants by shopViewModel.allMerchants.collectAsStateWithLifecycle()
    val currentUser by shopViewModel.currentUser.collectAsStateWithLifecycle()

    var showChatPicker by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val selectedIds = remember { mutableStateListOf<String>() }
    var isSending by remember { mutableStateOf(false) }
    // Targets already served during this sheet session: a retry after a
    // partial failure must not re-send to everyone (see stable keys below).
    val sentTargetIds = remember(payload) { mutableStateListOf<String>() }

    LaunchedEffect(showChatPicker) {
        if (showChatPicker) {
            chatVm.fetchConversations()
        }
    }

    // Unfiltered list: recipient selection must survive a search query change.
    val allRecipients = remember(conversations, merchants, currentUser?.id) {
        val map = LinkedHashMap<String, ShareRecipient>()
        conversations.forEach { conv ->
            val uid = conv.otherUserId
            if (uid.isNotBlank() && uid != currentUser?.id) {
                map[uid] = ShareRecipient(
                    userId = uid,
                    conversationId = conv.id,
                    name = conv.name.ifBlank { "مستخدم" },
                    avatar = MediaUtils.resolveMediaUrl(conv.otherUserAvatar)
                )
            }
        }
        merchants.forEach { m ->
            if (m.id.isNotBlank() && m.id != currentUser?.id && !map.containsKey(m.id)) {
                map[m.id] = ShareRecipient(
                    userId = m.id,
                    conversationId = null,
                    name = m.name.ifBlank { "تاجر" },
                    avatar = MediaUtils.resolveMediaUrl(m.avatarUri)
                )
            }
        }
        map.values.toList()
    }
    val recipients = remember(allRecipients, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) allRecipients
        else allRecipients.filter { it.name.lowercase().contains(q) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        contentColor = colors.onSurface
    ) {
        AnimatedContent(
            targetState = showChatPicker,
            label = "share_sheet_mode"
        ) { inChatPicker ->
            if (!inChatPicker) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "مشاركة",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface
                    )
                    Text(
                        text = payload.title,
                        fontSize = 13.sp,
                        color = colors.onSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    // Option 1: Share in Chat (WhatsApp-style recipient picker)
                    ShareOptionRow(
                        icon = Icons.AutoMirrored.Filled.Chat,
                        iconBg = Brand,
                        title = "مشاركة عبر المحادثة",
                        subtitle = "أرسل مباشرة إلى أي شخص داخل التطبيق",
                        onClick = { showChatPicker = true }
                    )

                    // Option 2: Share via Other Apps
                    ShareOptionRow(
                        icon = Icons.Default.Share,
                        iconBg = Color(0xFF10B981),
                        title = "مشاركة عبر تطبيقات أخرى",
                        subtitle = "WhatsApp, Instagram, Messenger, Telegram...",
                        onClick = {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, payload.title)
                                putExtra(Intent.EXTRA_TEXT, payload.shareText)
                            }
                            try {
                                context.startActivity(Intent.createChooser(shareIntent, "مشاركة عبر"))
                            } catch (_: Exception) {}
                            onDismiss()
                        }
                    )

                    // Option 3: Copy Direct Link
                    ShareOptionRow(
                        icon = Icons.Default.Link,
                        iconBg = Color(0xFF3B82F6),
                        title = "نسخ الرابط المباشر",
                        subtitle = payload.shareUrl,
                        onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText("GhassanStore Link", payload.shareUrl))
                            Toast.makeText(context, "تم نسخ الرابط ✓", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }
                    )
                    Spacer(Modifier.height(12.dp))
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 340.dp, max = 560.dp)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { showChatPicker = false }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "رجوع",
                                tint = colors.onSurface
                            )
                        }
                        Text(
                            text = "إرسال إلى...",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (selectedIds.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Brand.copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = "${selectedIds.size} محدد",
                                    color = Brand,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("ابحث عن شخص أو متجر...", fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                    )

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(recipients, key = { it.userId }) { person ->
                            val isSelected = person.userId in selectedIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isSelected) Brand.copy(alpha = 0.10f) else Color.Transparent)
                                    .clickable {
                                        if (isSelected) selectedIds.remove(person.userId)
                                        else selectedIds.add(person.userId)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(colors.surfaceVariant),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (person.avatar.isNotBlank()) {
                                        AsyncImage(
                                            model = rememberThumbRequest(person.avatar, 144),
                                            contentDescription = person.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Text(
                                            text = person.name.firstOrNull()?.toString() ?: "?",
                                            fontWeight = FontWeight.Bold,
                                            color = Brand
                                        )
                                    }
                                }
                                Text(
                                    text = person.name,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) Brand else Color.Transparent)
                                        .border(
                                            1.5.dp,
                                            if (isSelected) Brand else colors.border,
                                            CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Button(
                        enabled = selectedIds.isNotEmpty() && !isSending,
                        onClick = {
                            isSending = true
                            val targets = allRecipients.filter { it.userId in selectedIds && it.userId !in sentTargetIds }
                            val product = payload.productShare
                            scope.launch {
                                var sentCount = 0
                                try {
                                    chatVm.ensureConnected()
                                    for (target in targets) {
                                        val convId = target.conversationId
                                            ?: shopViewModel.repository.getOrCreateConversation(
                                                target.userId,
                                                target.name,
                                                target.avatar
                                            )
                                        if (!convId.isNullOrBlank()) {
                                            // Stable per-(payload, target) idempotency
                                            // key: even if this sheet session dies,
                                            // a later retry de-dupes server-side
                                            // instead of duplicating messages.
                                            val shareKey = "sh_${payload.shareUrl.hashCode()}_${target.userId}"
                                            val ok = if (product != null) {
                                                chatVm.sendProductMessageAwait(convId, product, shareKey)
                                            } else {
                                                chatVm.sendTextMessageAwait(convId, payload.shareText, shareKey)
                                            }
                                            if (ok) {
                                                sentCount++
                                                sentTargetIds.add(target.userId)
                                            }
                                        }
                                    }
                                } catch (_: Exception) {
                                    // fall through to the failure toast
                                } finally {
                                    isSending = false
                                }
                                Toast.makeText(
                                    context,
                                    if (sentCount > 0) "تم الإرسال إلى $sentCount ✓" else "تعذر الإرسال",
                                    Toast.LENGTH_SHORT
                                ).show()
                                if (sentCount == targets.size) onDismiss()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp)
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Brand)
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, tint = Color.White)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "إرسال (${selectedIds.size})",
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareOptionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconBg: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val colors = LocalAppColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceVariant.copy(alpha = 0.55f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(iconBg, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = colors.onSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
