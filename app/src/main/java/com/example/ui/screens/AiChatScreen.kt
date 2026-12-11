package com.example.ui.screens
import com.example.BuildConfig
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*
import com.example.ui.viewmodel.AIViewModel
import com.example.ui.viewmodel.AuthViewModel
import kotlinx.coroutines.launch
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.foundation.text.selection.SelectionContainer
import com.example.data.ai.dto.ProductContextDto
import com.example.data.ai.dto.ReelContextDto
import android.os.Environment
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Minimal markdown-marker stripper for assistant plain-text replies. */
private fun cleanMarkdownText(raw: String): String {
    var s = raw
    s = Regex("```[a-zA-Z]*\\n?").replace(s, "")
    s = s.replace("```", "")
    s = Regex("`([^`]*)`").replace(s, "$1")
    s = Regex("\\*\\*([^*]+)\\*\\*").replace(s, "$1")
    s = Regex("__([^_]+)__").replace(s, "$1")
    s = Regex("(?m)^#{1,6}\\s+").replace(s, "")
    s = Regex("(?m)^>\\s?").replace(s, "")
    s = Regex("\\[([^\\]]*)\\]\\([^)]*\\)").replace(s, "$1")
    s = Regex("(?m)^[-*]\\s+").replace(s, "• ")
    return s.trim()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiChatScreen(
    aiViewModel: AIViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    shopViewModel: com.example.ui.viewmodel.ShopViewModel = hiltViewModel(),
    onBack: () -> Unit,
    onApplySuggestion: ((String) -> Unit)? = null
) {
    // Single premium source: the shared ShopViewModel PayPal controller
    // (same one Settings reads), refreshed from the server on entry.
    val isPremium by shopViewModel.isPremium.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { shopViewModel.checkSubscriptionStatus() }
    val messages by aiViewModel.coachMessages.collectAsStateWithLifecycle()
    val isLoading by aiViewModel.isCoachLoading.collectAsStateWithLifecycle()
    val aiError by aiViewModel.error.collectAsStateWithLifecycle()
    val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val appLanguage by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Context payload: the full catalogue flows are no longer collected at
    // the screen root (any catalogue change recomposed the whole chat).
    // Cross-note (I): assemble the capped context inside AIViewModel and
    // drop these params; until then the backend enriches context from the
    // DB server-side, so empty context is sent rather than a stale snapshot.
    val userProducts = remember { emptyList<ProductContextDto>() }
    val userReels = remember { emptyList<ReelContextDto>() }
    val totalViews = 0
    val totalLikes = 0
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var inputText by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var lastPrompt by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    val appColors = LocalAppColors.current
    fun sendPrompt(text: String) {
        val msg = text.trim()
        if (msg.isEmpty() || isLoading) return
        lastPrompt = msg
        localError = null
        aiViewModel.sendCoachMessage(
            msg,
            currentUser?.name ?: "تاجر",
            userProducts.size,
            userReels.size,
            currentUser?.followersCount ?: 0,
            appLanguage.displayName,
            userProducts,
            userReels,
            totalViews,
            totalLikes
        )
    }
    LaunchedEffect(aiError) {
        aiError?.let { msg ->
            localError = msg
            // Restore the failed draft so the user can edit/retry instead of
            // retyping; the error card below offers one-tap retry.
            if (inputText.isBlank()) inputText = lastPrompt
            aiViewModel.clearError()
        }
    }
    val isNearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index
            last == null || info.totalItemsCount == 0 || last >= info.totalItemsCount - 2
        }
    }
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty() && isNearBottom) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }
    Scaffold(
        containerColor = appColors.background,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column {
                            Text(
                                "المساعد الذكي",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = appColors.onBackground
                            )
                            Text(
                                text = if (isPremium) "نشط — مستشار المبيعات" else "وضع التجربة — مستشار المبيعات",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isPremium) LocalAppColors.current.success else appColors.onSurfaceMuted
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = appColors.onBackground)
                    }
                },
                actions = {
                    if (messages.isNotEmpty() && messages.last().first == "assistant") {
                        IconButton(onClick = {
                            // File/MediaStore IO off the main thread (was a
                            // synchronous write in the click handler).
                            scope.launch {
                                val markdown = messages.last().second
                                val saved = try {
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                                        val fileName = "Business_Plan_$timestamp.md"
                                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                                            val resolver = context.contentResolver
                                            val contentValues = android.content.ContentValues().apply {
                                                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                                                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/markdown")
                                                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                                            }
                                            val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                                            uri?.let {
                                                resolver.openOutputStream(it)?.use { out -> out.write(markdown.toByteArray()) }
                                                true
                                            } ?: false
                                        } else {
                                            @Suppress("DEPRECATION")
                                            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                                            if (!downloadsDir.exists()) downloadsDir.mkdirs()
                                            File(downloadsDir, fileName).writeText(markdown)
                                            true
                                        }
                                    }
                                } catch (_: Exception) {
                                    false
                                }
                                Toast.makeText(
                                    context,
                                    if (saved) "تم حفظ الخطة في التنزيلات" else "فشل الحفظ، حاول مرة أخرى",
                                    if (saved) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                                ).show()
                            }
                        }) {
                            Icon(Icons.Default.Download, contentDescription = "حفظ كـ MD", tint = BrandLight)
                        }
                    }
                    if (messages.isNotEmpty()) {
                        IconButton(onClick = { aiViewModel.clearCoachChat() }) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "مسح المحادثة", tint = appColors.onSurfaceMuted)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = appColors.background)
            )
        }
    ) { padding ->
        // AI assistant unlocked (owner request, to test the NVIDIA model
        // against his real store): the premium lock was client-only — the
        // backend salescoach endpoint serves any authenticated user
        // (quota-limited) and enriches context from the DB server-side.
        run {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (messages.isEmpty()) {
                        item {
                            WelcomeCard()
                        }
                    }
                    // The coach history is append-only, so the index is a stable
                    // key here and already delivered messages are never recomposed.
                    itemsIndexed(messages, key = { index, _ -> index }) { _, (role, content) ->
                        ChatBubble(
                            role = role,
                            content = content,
                            onApply = if (role != "user" && onApplySuggestion != null) {
                                { onApplySuggestion(content) }
                            } else null
                        )
                    }
                    if (isLoading) {
                        item {
                            TypingIndicator()
                        }
                    }
                }
                localError?.let { errorText ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = errorText,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                localError = null
                                sendPrompt(lastPrompt)
                            },
                            enabled = !isLoading && lastPrompt.isNotBlank()
                        ) { Text("إعادة المحاولة") }
                        IconButton(onClick = { localError = null }) {
                            Icon(Icons.Default.Close, contentDescription = "تجاهل", modifier = Modifier.size(18.dp))
                        }
                    }
                }
                // Suggestions stay until the first assistant reply lands,
                // not just until the first user message is sent.
                AnimatedVisibility(
                    visible = messages.none { it.first == "assistant" },
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    QuickSuggestionsRow { suggestion -> sendPrompt(suggestion) }
                }
                ChatInputBar(
                    value = inputText,
                    isLoading = isLoading,
                    onValueChange = { inputText = it },
                    onSend = {
                        val msg = inputText.trim()
                        if (msg.isNotEmpty()) {
                            inputText = ""
                            sendPrompt(msg)
                        }
                    }
                )
            }
        }
    }
}
@Composable
private fun WelcomeCard() {
    val appColors = LocalAppColors.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = appColors.surface)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier.size(56.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(28.dp)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                "مرحباً! أنا مساعدك الذكي",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = appColors.onBackground
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "يمكنني تحليل متجرك، إعطاءك نصائح للمبيعات والإجابة على أسئلتك بالعربية.",
                style = MaterialTheme.typography.bodySmall,
                color = appColors.onSurfaceMuted,
                textAlign = TextAlign.Center
            )
        }
    }
}
@Composable
@Suppress("DEPRECATION") // LocalClipboardManager still functional; LocalClipboard migration needs suspend clipboard API.
private fun ChatBubble(role: String, content: String, onApply: (() -> Unit)? = null) {
    val appColors = LocalAppColors.current
    val isUser = role == "user"
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current
    val cleaned = remember(content) { cleanMarkdownText(content) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (!isUser) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                    .align(Alignment.Bottom),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(14.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
        }
        Column(modifier = Modifier.widthIn(max = 280.dp)) {
            Card(
                modifier = Modifier.widthIn(max = 280.dp),
                shape = RoundedCornerShape(
                    topStart = 16.dp, topEnd = 16.dp,
                    bottomStart = if (isUser) 16.dp else 4.dp,
                    bottomEnd = if (isUser) 4.dp else 16.dp
                ),
                colors = CardDefaults.cardColors(
                    containerColor = if (isUser) MaterialTheme.colorScheme.primary else appColors.surfaceHigh
                )
            ) {
                val messageTextColor = if (isUser) MaterialTheme.colorScheme.onPrimary else appColors.onSurface
                SelectionContainer {
                    // Plain-text rendering (markdown library removed): strip the
                    // common markdown markers the assistant emits so replies read
                    // cleanly without a dedicated renderer dependency.
                    Text(
                        text = cleaned,
                        color = messageTextColor,
                        fontSize = 13.sp,
                        fontFamily = AppFontFamily,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
            if (!isUser) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(cleaned)) },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "نسخ الرد", modifier = Modifier.size(16.dp), tint = appColors.onSurfaceMuted)
                    }
                    if (onApply != null) {
                        TextButton(onClick = onApply) {
                            Text("تطبيق الاقتراح", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        if (isUser) {
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
                    .align(Alignment.Bottom),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Person,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}
@Composable
private fun TypingIndicator() {
    // Static dots (no frame-pushing animation on low-end devices) plus an
    // elapsed-seconds readout so a long generation doesn't read as frozen.
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            elapsedSeconds++
        }
    }
    val dotColor = MaterialTheme.colorScheme.primary
    Row(
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(28.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(14.dp)
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Card(
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 4.dp),
            colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surfaceHigh)
        ) {
            Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(3) { i ->
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(dotColor.copy(alpha = 1f - i * 0.2f), CircleShape)
                    )
                }
                if (elapsedSeconds >= 3) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "يُفكّر… ${elapsedSeconds}ث",
                        color = LocalAppColors.current.onSurfaceMuted,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}
@Composable
private fun QuickSuggestionsRow(onSuggestion: (String) -> Unit) {
    // Plain labels with meaningful icons — no decorative emoji.
    val suggestions = listOf(
        "حلل متجري" to Icons.AutoMirrored.Filled.TrendingUp,
        "نصائح الريلز" to Icons.Default.Videocam,
        "زيادة المبيعات" to Icons.Default.Lightbulb,
        "الميزات المميزة" to Icons.Default.WorkspacePremium
    )
    val fullTexts = listOf(
        "قدم لي تحليلاً شاملاً لأداء متجري الحالي",
        "ما هي أفضل النصائح لزيادة مشاهدات ريلزاتي؟",
        "كيف أزيد مبيعاتي هذا الشهر؟",
        "ما هي مزايا الاشتراك المميز؟"
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text("اسأل عن:", fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.padding(bottom = 6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            suggestions.take(2).forEachIndexed { i, (label, icon) ->
                AssistChip(
                    onClick = { onSuggestion(fullTexts[i]) },
                    label = {
                        Text(label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                    },
                    leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            suggestions.drop(2).forEachIndexed { i, (label, icon) ->
                AssistChip(
                    onClick = { onSuggestion(fullTexts[i + 2]) },
                    label = {
                        Text(label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                    },
                    leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
@Composable
private fun ChatInputBar(
    value: String,
    isLoading: Boolean,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(LocalAppColors.current.background)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text("اسألني أي شيء...", fontSize = 13.sp, fontFamily = AppFontFamily, color = LocalAppColors.current.onSurfaceMuted) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (!isLoading) onSend() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = BrandLight,
                unfocusedBorderColor = LocalAppColors.current.border,
                focusedContainerColor = LocalAppColors.current.surfaceHigh,
                unfocusedContainerColor = LocalAppColors.current.surfaceHigh,
                focusedTextColor = LocalAppColors.current.onSurface,
                unfocusedTextColor = LocalAppColors.current.onSurface
            ),
            shape = RoundedCornerShape(24.dp)
        )
        val canSend = !isLoading && value.isNotBlank()
        IconButton(
            onClick = onSend,
            enabled = canSend,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(
                    if (canSend) MaterialTheme.colorScheme.primary else LocalAppColors.current.surfaceVariant,
                    CircleShape
                )
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = "إرسال",
                    tint = if (canSend) MaterialTheme.colorScheme.onPrimary else LocalAppColors.current.onSurfaceDim,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
