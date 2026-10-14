package com.example.ui.screens

import com.example.BuildConfig
import com.example.core.common.DemoConfig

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
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.foundation.text.selection.SelectionContainer
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.example.ui.viewmodel.ProductViewModel
import com.example.ui.viewmodel.ReelViewModel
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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiChatScreen(
    aiViewModel: AIViewModel = hiltViewModel(),
    authViewModel: AuthViewModel = hiltViewModel(),
    productViewModel: ProductViewModel = hiltViewModel(),
    reelViewModel: ReelViewModel = hiltViewModel(),
    onBack: () -> Unit,
    onNavigateToSubscription: () -> Unit
) {
    val isPremium by authViewModel.isPremium.collectAsStateWithLifecycle()
    val messages by aiViewModel.coachMessages.collectAsStateWithLifecycle()
    val isLoading by aiViewModel.isCoachLoading.collectAsStateWithLifecycle()

    val allProductsState by productViewModel.allProducts.collectAsStateWithLifecycle()
    val allReelsState by reelViewModel.reels.collectAsStateWithLifecycle()
    val currentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val appLanguage by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val userProducts = remember(allProductsState, currentUser) {
        allProductsState.filter { it.merchantId == currentUser?.id }.map {
            ProductContextDto(it.id, it.title, it.description, it.price, it.currency, it.category, it.logoUri)
        }
    }

    val userReels = remember(allReelsState, currentUser) {
        allReelsState.filter { it.merchantId == currentUser?.id }.map {
            ReelContextDto(it.id, it.description, it.viewsCount, it.likesCount, it.thumbnailUri)
        }
    }

    val totalViews = remember(userReels) { userReels.sumOf { it.views } }
    val totalLikes = remember(userReels) { userReels.sumOf { it.likes } }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var inputText by remember { mutableStateOf("") }
    val appColors = LocalAppColors.current

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            scope.launch { listState.animateScrollToItem(messages.size - 1) }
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
                                .size(32.dp)
                                .background(Brush.linearGradient(GradientBrand), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        }
                        Column {

                            Text("المساعد الذكي", fontWeight = FontWeight.Bold, color = appColors.onBackground, fontSize = 15.sp)
                            Text(
                                text = if (isPremium) "● نشط — Sales Coach" else "● وضع التجربة — Sales Coach",
                                fontSize = 11.sp,
                                color = if (isPremium) Color(0xFF4CAF50) else appColors.onSurfaceMuted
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
                    if (isPremium && messages.isNotEmpty() && messages.last().first == "assistant") {
                        IconButton(onClick = {
                            try {
                                val markdown = messages.last().second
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
                                        Toast.makeText(context, "تم حفظ الخطة في التنزيلات", Toast.LENGTH_LONG).show()
                                    } ?: Toast.makeText(context, "فشل الحفظ", Toast.LENGTH_SHORT).show()
                                } else {
                                    @Suppress("DEPRECATION")
                                    val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                                    if (!downloadsDir.exists()) downloadsDir.mkdirs()
                                    val file = File(downloadsDir, fileName)
                                    file.writeText(markdown)
                                    Toast.makeText(context, "تم حفظ الخطة في التنزيلات", Toast.LENGTH_LONG).show()
                                }
                            } catch (e: Exception) {
                                Toast.makeText(context, "فشل الحفظ: ${e.message}", Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Icon(Icons.Default.Download, contentDescription = "حفظ كـ MD", tint = BrandLight)
                        }
                    }
                    if (isPremium && messages.isNotEmpty()) {
                        IconButton(onClick = { aiViewModel.clearCoachChat() }) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "مسح المحادثة", tint = appColors.onSurfaceMuted)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = appColors.background)
            )
        }
    ) { padding ->

        val aiTestUnlocked = BuildConfig.DEBUG && DemoConfig.isDemoAllowed()
        if (!isPremium && !aiTestUnlocked) {

            LockedAiScreen(
                modifier = Modifier.padding(padding),
                onSubscribeClick = onNavigateToSubscription
            )
        } else {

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

                    itemsIndexed(messages) { index, (role, content) ->

                        ChatBubble(role = role, content = content)
                    }

                    if (isLoading) {
                        item {
                            TypingIndicator()
                        }
                    }
                }

                AnimatedVisibility(visible = messages.isEmpty(), enter = fadeIn(), exit = fadeOut()) {
                    QuickSuggestionsRow { suggestion ->
                        aiViewModel.sendCoachMessage(
                            suggestion,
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
                }

                ChatInputBar(
                    value = inputText,
                    isLoading = isLoading,
                    onValueChange = { inputText = it },
                    onSend = {
                        val msg = inputText.trim()
                        if (msg.isNotEmpty()) {
                            inputText = ""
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
                    }
                )
            }
        }
    }
}

@Composable
private fun LockedAiScreen(
    modifier: Modifier = Modifier,
    onSubscribeClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )

    val appColorsLocked = LocalAppColors.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(appColorsLocked.background)
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(100.dp)
                .scale(pulseScale)
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0xFF6D28D9).copy(alpha = 0.4f), Color.Transparent)
                    ), CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .background(Brush.linearGradient(GradientBrand), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(32.dp))
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = "المساعد الذكي مقفل",
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold,
            color = appColorsLocked.onBackground
        )

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "فعّل الاشتراك المميز للوصول إلى مساعد AI\nمدعوم بـ Groq — أسرع AI في العالم.",
            fontSize = 14.sp,
            color = appColorsLocked.onSurfaceMuted,
            textAlign = TextAlign.Center,
            lineHeight = 22.sp
        )

        Spacer(modifier = Modifier.height(32.dp))

        val features = listOf(
            "تحليل مبيعاتك ومنتجاتك يومياً" to Icons.AutoMirrored.Filled.TrendingUp,
            "نصائح لزيادة انتشار ريلزاتك" to Icons.Default.Videocam,
            "ردود فورية بالعربية الدارجة" to Icons.AutoMirrored.Filled.Chat,
            "تحليل ريلزاتك ومنتجاتك مباشرة" to Icons.Default.Psychology
        )
        features.forEach { (label, icon) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(icon, contentDescription = null, tint = BrandLight, modifier = Modifier.size(18.dp))
                Text(label, color = appColorsLocked.onSurface, fontSize = 14.sp)
            }
        }

        Spacer(modifier = Modifier.height(32.dp))

        Button(
            onClick = onSubscribeClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C3AED)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Icon(Icons.Default.WorkspacePremium, contentDescription = null, tint = GoldLight, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("اشترك الآن وافتح المساعد الذكي", fontWeight = FontWeight.Bold, color = Color.White)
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
                modifier = Modifier
                    .size(56.dp)
                    .background(Brush.linearGradient(GradientBrand), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text("مرحباً! أنا مساعدك الذكي", fontWeight = FontWeight.Bold, color = appColors.onBackground, fontSize = 16.sp)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "يمكنني تحليل متجرك، إعطاءك نصائح للمبيعات\nوالإجابة على جميع أسئلتك بالعربية.",
                fontSize = 12.sp, color = appColors.onSurfaceMuted, textAlign = TextAlign.Center, lineHeight = 18.sp
            )
        }
    }
}

@Composable
private fun ChatBubble(role: String, content: String) {
    val appColors = LocalAppColors.current
    val isUser = role == "user"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (!isUser) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(Brush.linearGradient(GradientBrand), CircleShape)
                    .align(Alignment.Bottom),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
            Spacer(modifier = Modifier.width(6.dp))
        }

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
                Markdown(
                    content = content,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    colors = markdownColor(text = messageTextColor),
                    typography = markdownTypography(
                        text = androidx.compose.ui.text.TextStyle(
                            color = messageTextColor,
                            fontSize = 13.sp,
                            fontFamily = AppFontFamily
                        ),
                        paragraph = androidx.compose.ui.text.TextStyle(
                            color = messageTextColor,
                            fontSize = 13.sp,
                            fontFamily = AppFontFamily
                        )
                    )
                )
            }
        }

        if (isUser) {
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(appColors.border, CircleShape)
                    .align(Alignment.Bottom),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Person, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }
    }
}

@Composable
private fun TypingIndicator() {
    val infiniteTransition = rememberInfiniteTransition(label = "typing")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 0.3f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "dot_alpha"
    )
    Row(
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .background(Brush.linearGradient(GradientBrand), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
        }
        Spacer(modifier = Modifier.width(6.dp))
        Card(
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 4.dp),
            colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surfaceHigh)
        ) {
            Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(3) { i ->
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(BrandLight.copy(alpha = if (i == 0) alpha else if (i == 1) (alpha * 0.8f) else (alpha * 0.6f)), CircleShape)
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickSuggestionsRow(onSuggestion: (String) -> Unit) {
    val suggestions = listOf(
        "📊 حلل متجري",
        "🎬 نصائح الريلز",
        "💡 زيادة المبيعات",
        "⭐ ما الميزات المميزة؟"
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
            suggestions.take(2).forEachIndexed { i, label ->
                AssistChip(
                    onClick = { onSuggestion(fullTexts[i]) },
                    label = {
                        Text(label, fontSize = 11.sp, fontFamily = AppFontFamily, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            suggestions.drop(2).forEachIndexed { i, label ->
                AssistChip(
                    onClick = { onSuggestion(fullTexts[i + 2]) },
                    label = {
                        Text(label, fontSize = 11.sp, fontFamily = AppFontFamily, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    },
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

        Box(
            modifier = Modifier
                .size(48.dp)
                .background(
                    brush = if (isLoading || value.isBlank()) SolidColor(LocalAppColors.current.surfaceVariant)
                    else Brush.linearGradient(GradientBrand),
                    shape = CircleShape
                )
                .clickable(enabled = !isLoading && value.isNotBlank()) { onSend() },
            contentAlignment = Alignment.Center
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    color = Color.White,
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp
                )
            } else {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "إرسال", tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}
