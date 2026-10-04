package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction

import androidx.core.content.ContextCompat
import coil3.compose.AsyncImage
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.data.database.ProductEntity
import com.example.data.media.VoiceRecorder
import com.example.ui.theme.*
import com.example.data.websocket.ChatMessageDto
import com.example.data.websocket.ProductShareDto
import com.example.ui.viewmodel.ChatViewModel
import com.example.ui.theme.BrandLight
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    conversationId: String,
    chatViewModel: ChatViewModel,
    productViewModel: com.example.ui.viewmodel.ProductViewModel? = null,
    otherUserId: String,
    otherUserName: String,
    otherUserAvatar: String,
    lang: AppLanguage,
    onBack: () -> Unit,
    onProfile: (String) -> Unit,
    onVoiceCall: (String, String, String, String) -> Unit,
    onVideoCall: (String, String, String, String) -> Unit,
    onProductClick: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages by chatViewModel.messages.collectAsStateWithLifecycle()
    val isLoading by chatViewModel.isLoading.collectAsStateWithLifecycle()
    val connectionState by chatViewModel.connectionState.collectAsStateWithLifecycle()
    val typingUserId by chatViewModel.typingUserId.collectAsStateWithLifecycle()

    var textMessage by remember { mutableStateOf("") }
    var showPlusMenu by remember { mutableStateOf(false) }
    var showProductPicker by remember { mutableStateOf(false) }
    val scrollState = rememberLazyListState()
    val voiceRecorder = remember { VoiceRecorder(context) }
    DisposableEffect(Unit) {
        onDispose { voiceRecorder.release() }
    }
    var isRecording by remember { mutableStateOf(false) }
    var recordingFile by remember { mutableStateOf<File?>(null) }
    var recorderDuration by remember { mutableIntStateOf(0) }

    val allProductsState = productViewModel?.allProducts?.collectAsStateWithLifecycle()?.value ?: emptyList()
    val allProducts = remember(allProductsState) { allProductsState }

    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { uploadAndSendFile(conversationId, it, context, chatViewModel) }
    }

    val chatMediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->  }
    fun ensureChatMediaPermission(mime: String, onGranted: () -> Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val needed = when {
                mime.startsWith("image") -> Manifest.permission.READ_MEDIA_IMAGES
                mime.startsWith("video") -> Manifest.permission.READ_MEDIA_VIDEO
                mime.startsWith("audio") -> Manifest.permission.READ_MEDIA_AUDIO
                else -> null
            }
            val missing = listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            ).filter {
                androidx.core.content.ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
            }
            if (needed != null && missing.isNotEmpty()) {
                chatMediaPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.READ_MEDIA_AUDIO
                    )
                )
            }
        }
        onGranted()
    }

    LaunchedEffect(conversationId) {
        chatViewModel.ensureConnected()
        chatViewModel.subscribe(conversationId)
        chatViewModel.fetchMessages(conversationId)
    }

    LaunchedEffect(isRecording) {
        if (isRecording) {
            while (isRecording) {
                delay(1000)
                recorderDuration++
            }
        } else {
            recorderDuration = 0
        }
    }

    if (showProductPicker) {
        ModalBottomSheet(
            onDismissRequest = { showProductPicker = false },
            containerColor = LocalAppColors.current.surface,
            contentColor = LocalAppColors.current.onSurface
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                Text(
                    "شارك منتجاً",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = LocalAppColors.current.onSurface,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                if (allProducts.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("لا توجد منتجات للمشاركة", color = Color(0xFF6B7280), fontSize = 13.sp)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        gridItems(allProducts, key = { it.id }) { product ->
                            val imageUrl = product.logoUri.ifBlank { product.imagesUris }
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(LocalAppColors.current.surfaceVariant)
                                    .clickable {
                                        showProductPicker = false
                                        chatViewModel.sendProductMessage(
                                            conversationId,
                                            ProductShareDto(
                                                id = product.id,
                                                title = product.title,
                                                price = product.price,
                                                currency = product.currency,
                                                image = imageUrl
                                            )
                                        )
                                    }
                                    .padding(6.dp)
                            ) {
                                if (imageUrl.isNotBlank() && imageUrl != "default_logo") {
                                    AsyncImage(
                                        model = imageUrl,
                                        contentDescription = product.title,
                                        modifier = Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(8.dp)).background(BrandLight.copy(alpha = 0.2f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.Storefront, contentDescription = null, tint = BrandLight, modifier = Modifier.size(24.dp))
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    product.title,
                                    fontSize = 10.sp,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${product.price} ${product.currency}",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BrandLight
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    Scaffold(

        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { onProfile(otherUserId) }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.linearGradient(listOf(BrandLight, Color(0xFF6366F1))),
                                    CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (otherUserAvatar.isNotBlank()) {
                                AsyncImage(
                                    model = otherUserAvatar,
                                    contentDescription = otherUserName,
                                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Text(text = otherUserName.take(1).uppercase(), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(otherUserName, fontWeight = FontWeight.Bold, color = LocalAppColors.current.onSurface, fontSize = 16.sp)

                            if (!connectionState) {
                                Text("جارٍ إعادة الاتصال…", color = Warning, fontSize = 11.sp)
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = Color.White)
                    }
                },
                actions = {
                    IconButton(onClick = {
                        onVoiceCall(otherUserId, otherUserName, otherUserName.take(1).uppercase(), conversationId)
                    }) {
                        Icon(Icons.Default.Phone, contentDescription = "مكالمة صوتية", tint = BrandLight)
                    }
                    IconButton(onClick = {
                        onVideoCall(otherUserId, otherUserName, otherUserName.take(1).uppercase(), conversationId)
                    }) {
                        Icon(Icons.Default.Videocam, contentDescription = "مكالمة فيديو", tint = BrandLight)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.surface)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {

            val isChatOffline by produceState(initialValue = !com.example.core.util.ConnectivityUtil.isOnline(context)) {
                val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: android.net.Network) { value = false }
                    override fun onLost(n: android.net.Network) { value = !com.example.core.util.ConnectivityUtil.isOnline(context) }
                }
                try { cm.registerDefaultNetworkCallback(cb) } catch (_: Exception) {}
                awaitDispose { try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {} }
            }
            com.example.ui.components.OfflineBanner(
                isOffline = isChatOffline,
                onRetry = {  }
            )

            LaunchedEffect(messages.firstOrNull()?.id) {
                if (messages.isNotEmpty()) {
                    try { scrollState.animateScrollToItem(0) } catch (_: Exception) {}
                }
            }

            if (messages.isEmpty() && !isLoading) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, tint = BrandLight.copy(alpha = 0.5f), modifier = Modifier.size(48.dp))
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("ابدأ المحادثة", color = Color(0xFF9CA3AF), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text("أرسل رسالة أو منتج", color = Color(0xFF6B7280), fontSize = 13.sp)
                    }
                }
            } else {
                LazyColumn(
                    state = scrollState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    reverseLayout = true
                ) {
                    items(messages, key = { it.id }) { msg ->
                        MessageBubble(msg, otherUserId, otherUserName, onProductClick)
                    }
                }
            }

            AnimatedVisibility(visible = typingUserId != null) {
                Text("يكتب...", color = Color(0xFF6B7280), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }

            AnimatedVisibility(visible = showPlusMenu) {
                Box(
                    modifier = Modifier.fillMaxWidth().background(LocalAppColors.current.surface).padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {

                        PlusMenuItem(
                            icon = Icons.Default.AttachFile,
                            label = "إرفاق ملف",
                            color = Color(0xFF3B82F6),
                            onClick = {
                                showPlusMenu = false
                                ensureChatMediaPermission("*/*") { filePickerLauncher.launch("*/*") }
                            }
                        )

                        PlusMenuItem(
                            icon = Icons.Default.Image,
                            label = "صورة",
                            color = Color(0xFF2563EB),
                            onClick = {
                                showPlusMenu = false
                                ensureChatMediaPermission("image/*") { filePickerLauncher.launch("image/*") }
                            }
                        )

                        PlusMenuItem(
                            icon = Icons.Default.Storefront,
                            label = "منتج",
                            color = Color(0xFF10B981),
                            onClick = {
                                showPlusMenu = false
                                showProductPicker = true
                            }
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth().imePadding(),
                color = LocalAppColors.current.surface,
                tonalElevation = 4.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {

                    IconButton(onClick = { showPlusMenu = !showPlusMenu }) {
                        Icon(Icons.Default.Add, contentDescription = "إضافة", tint = BrandLight)
                    }

                    if (isRecording) {

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(Color(0xFFEF4444).copy(alpha = 0.2f))
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFEF4444)))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("تسجيل... ${recorderDuration}s", color = Color(0xFFEF4444), fontSize = 14.sp)
                            }
                        }

                        IconButton(onClick = {
                            val file = voiceRecorder.stopRecording()
                            isRecording = false
                            file?.let { uploadVoice(it, conversationId, recorderDuration, context, chatViewModel) }
                        }) {
                            Icon(Icons.Default.Stop, contentDescription = "إيقاف", tint = Color(0xFFEF4444))
                        }

                        IconButton(onClick = {
                            voiceRecorder.stopRecording()
                            isRecording = false
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "إلغاء", tint = LocalAppColors.current.onSurfaceMuted)
                        }
                    } else {

                        OutlinedTextField(
                            value = textMessage,
                            onValueChange = {
                                textMessage = it
                                chatViewModel.sendTyping(conversationId, it.isNotEmpty())
                                if (it.isEmpty()) chatViewModel.sendTyping(conversationId, false)
                            },
                            placeholder = { Text("اكتب رسالة...", color = LocalAppColors.current.onSurfaceMuted) },
                            modifier = Modifier.weight(1f).height(48.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent,
                                focusedContainerColor = LocalAppColors.current.surfaceVariant,
                                unfocusedContainerColor = LocalAppColors.current.surfaceVariant,
                                cursorColor = BrandLight,
                                focusedTextColor = LocalAppColors.current.onSurface,
                                unfocusedTextColor = LocalAppColors.current.onSurface
                            ),
                            shape = RoundedCornerShape(24.dp),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = {
                                if (textMessage.isNotBlank()) {

                                    val online = com.example.core.util.ConnectivityUtil.requireOnline(context) { _ ->
                                        android.widget.Toast.makeText(context, "لا يوجد اتصال", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                    if (online) {
                                        chatViewModel.sendTextMessage(conversationId, textMessage)
                                        textMessage = ""
                                    }
                                }
                            })
                        )

                        IconButton(onClick = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                isRecording = true
                                voiceRecorder.startRecording()
                            }
                        }) {
                            Icon(Icons.Default.Mic, contentDescription = "تسجيل صوتي", tint = BrandLight)
                        }

                        IconButton(
                            onClick = {
                                if (textMessage.isNotBlank()) {

                                    if (!com.example.core.util.ConnectivityUtil.requireOnline(context) { _ ->
                                            android.widget.Toast.makeText(context, "لا يوجد اتصال", android.widget.Toast.LENGTH_SHORT).show()
                                        }) return@IconButton
                                    chatViewModel.sendTextMessage(conversationId, textMessage)
                                    textMessage = ""
                                }
                            },
                            enabled = textMessage.isNotBlank()
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "إرسال", tint = if (textMessage.isNotBlank()) BrandLight else LocalAppColors.current.onSurfaceMuted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(message: ChatMessageDto, otherUserId: String, otherUserName: String, onProductClick: ((String) -> Unit)? = null) {

    val isMine = message.senderId != otherUserId && message.senderId.isNotBlank()
    val textColor = if (isMine) Color.White else LocalAppColors.current.onSurface
    val shape = if (isMine) RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
    else RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
    val bubbleColor = if (isMine) Brand else LocalAppColors.current.surfaceVariant

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = if (isMine) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(horizontalAlignment = if (isMine) Alignment.End else Alignment.Start) {
            when (message.messageType) {
                "product" -> ProductBubble(message, bubbleColor, shape, onProductClick)
                "voice" -> VoiceBubble(message, bubbleColor, shape, textColor)
                "file" -> FileBubble(message, bubbleColor, shape, textColor)
                else -> TextBubble(message, shape, textColor, isMine, bubbleColor)
            }

            if (isMine) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp, end = 4.dp)) {
                    Icon(
                        if (message.isRead) Icons.Default.DoneAll else Icons.Default.Done,
                        contentDescription = null,
                        tint = if (message.isRead) Color(0xFF53BDEB) else Color(0xFF8696A0),
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        message.createdAt.takeLast(5),
                        color = Color(0xFF8696A0),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            } else {
                Text(message.createdAt.takeLast(5), color = Color(0xFF8696A0), fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp, start = 4.dp))
            }
        }
    }
}

@Composable
private fun TextBubble(msg: ChatMessageDto, shape: RoundedCornerShape, textColor: Color, isMine: Boolean, bubbleColor: Color) {
    Box(
        modifier = Modifier
            .widthIn(max = 280.dp)
            .shadow(1.dp, shape, spotColor = Color.Black.copy(alpha = 0.2f))
            .clip(shape)
            .background(bubbleColor)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(msg.text, color = textColor, fontSize = 15.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun ProductBubble(msg: ChatMessageDto, color: Color, shape: RoundedCornerShape, onProductClick: ((String) -> Unit)? = null) {
    val productId = msg.product?.id ?: msg.text.removePrefix("Product: ").trim()
    Box(
        modifier = Modifier
            .width(220.dp)
            .shadow(1.dp, shape, spotColor = Color.Black.copy(alpha = 0.2f))
            .clip(shape)
            .background(color)
            .then(if (onProductClick != null && productId.isNotBlank()) Modifier.clickable { onProductClick(productId) } else Modifier)
    ) {
        Column {
            if (msg.product?.image?.isNotEmpty() == true) {
                AsyncImage(model = msg.product.image, contentDescription = null,
                    modifier = Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)),
                    contentScale = ContentScale.Crop)
            }
            Column(modifier = Modifier.padding(10.dp)) {
                Text(msg.product?.title ?: "", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(modifier = Modifier.height(2.dp))
                val productPrice = msg.product?.price
                if (productPrice != null && productPrice > 0) {
                    Text("$productPrice ${msg.product?.currency ?: ""}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.8f))
                } else {
                    Text("🛍️ منتج", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = BrandLight)
                }
            }
        }
    }
}

private object VoicePlayerManager {
    var player: android.media.MediaPlayer? = null
    var currentId: String? = null
    fun obtain(): android.media.MediaPlayer {
        val p = player ?: android.media.MediaPlayer().also { player = it }
        return p
    }
    fun stopAll() {
        try { player?.let { if (it.isPlaying) it.stop() } } catch (_: Exception) {}
        try { player?.reset() } catch (_: Exception) {}
        currentId = null
    }
}

@Composable
private fun VoiceBubble(msg: ChatMessageDto, color: Color, shape: RoundedCornerShape, textColor: Color) {
    val context = LocalContext.current
    var isPlaying by remember(msg.id) { mutableStateOf(false) }
    var progress by remember(msg.id) { mutableFloatStateOf(0f) }

    LaunchedEffect(VoicePlayerManager.currentId) {
        if (VoicePlayerManager.currentId != null && VoicePlayerManager.currentId != msg.id && isPlaying) {
            isPlaying = false
            progress = 0f
        }
    }

    DisposableEffect(msg.id) {
        onDispose {

            if (VoicePlayerManager.currentId == msg.id) {
                try { VoicePlayerManager.player?.let { if (it.isPlaying) it.pause() } } catch (_: Exception) {}
            }
        }
    }

    LaunchedEffect(isPlaying, msg.mediaUrl) {
        if (isPlaying) {
            try {
                val mediaPlayer = VoicePlayerManager.obtain()

                VoicePlayerManager.currentId = msg.id

                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    mediaPlayer.reset()
                    try {

                        val uri = android.net.Uri.parse(msg.mediaUrl)
                        if (msg.mediaUrl.startsWith("content://") || msg.mediaUrl.startsWith("file://")) {
                            mediaPlayer.setDataSource(context, uri)
                        } else {
                            mediaPlayer.setDataSource(msg.mediaUrl)
                        }
                        mediaPlayer.prepare()
                    } catch (e: Exception) {

                        mediaPlayer.reset()
                        mediaPlayer.setDataSource(msg.mediaUrl)
                        mediaPlayer.prepare()
                    }
                }
                mediaPlayer.setOnCompletionListener {
                    isPlaying = false
                    progress = 0f
                    if (VoicePlayerManager.currentId == msg.id) VoicePlayerManager.currentId = null
                }
                mediaPlayer.start()
                while (mediaPlayer.isPlaying && isPlaying && VoicePlayerManager.currentId == msg.id) {
                    val duration = mediaPlayer.duration.takeIf { it > 0 } ?: 1
                    progress = (mediaPlayer.currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                    delay(100)
                }
                if (!mediaPlayer.isPlaying) {
                    isPlaying = false
                    progress = 0f
                }
            } catch (e: Exception) {
                isPlaying = false
                progress = 0f
            }
        } else {
            try {

                if (VoicePlayerManager.currentId == msg.id)
                    VoicePlayerManager.player?.let { if (it.isPlaying) it.pause() }
            } catch (_: Exception) {}
        }
    }

    Row(
        modifier = Modifier.widthIn(max = 240.dp)
            .shadow(1.dp, shape, spotColor = Color.Black.copy(alpha = 0.2f))
            .clip(shape).background(color).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = { isPlaying = !isPlaying },
            modifier = Modifier.size(36.dp).clip(CircleShape).background(BrandLight)
        ) {
            Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "تشغيل", tint = Color.White, modifier = Modifier.size(24.dp))
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Box(modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.3f))) {
                Box(modifier = Modifier.fillMaxWidth(if (progress.isNaN()) 0f else progress).height(4.dp).clip(RoundedCornerShape(2.dp)).background(BrandLight))
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text("${msg.durationSeconds}s", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
    }
}

@Composable
private fun FileBubble(msg: ChatMessageDto, color: Color, shape: RoundedCornerShape, textColor: Color) {
    val isImage = msg.mimeType.startsWith("image") || msg.fileName.lowercase().endsWith(".jpg") || msg.fileName.lowercase().endsWith(".png") || msg.fileName.lowercase().endsWith(".jpeg") || msg.mediaUrl.contains(".jpg") || msg.mediaUrl.contains(".png")
    var showFull by remember { mutableStateOf(false) }
    if (isImage && msg.mediaUrl.isNotBlank()) {

        Box(
            modifier = Modifier.widthIn(max = 240.dp)
                .shadow(1.dp, shape, spotColor = Color.Black.copy(alpha = 0.2f))
                .clip(shape)
                .background(color)
                .clickable { showFull = true }
        ) {
            AsyncImage(
                model = msg.mediaUrl,
                contentDescription = msg.fileName,
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 220.dp),
                contentScale = ContentScale.Crop
            )

            Box(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text(msg.fileName.ifBlank { "صورة" }, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (showFull) {
            androidx.compose.ui.window.Dialog(onDismissRequest = { showFull = false }) {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.92f)).clickable { showFull = false },
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = msg.mediaUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxWidth().padding(16.dp).clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Fit
                    )
                    IconButton(
                        onClick = { showFull = false },
                        modifier = Modifier.align(Alignment.TopEnd).padding(16.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = Color.White)
                    }
                }
            }
        }
    } else {
        Row(
            modifier = Modifier.widthIn(max = 240.dp)
                .shadow(1.dp, shape, spotColor = Color.Black.copy(alpha = 0.2f))
                .clip(shape).background(color).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(msg.fileName.ifBlank { "ملف" }, fontSize = 14.sp, color = textColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(formatFileSize(msg.fileSize), fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun PlusMenuItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, color: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onClick() }) {
        Box(modifier = Modifier.size(52.dp).shadow(3.dp, RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.7f))), RoundedCornerShape(14.dp)).padding(14.dp),
            contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.fillMaxSize())
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(label, fontSize = 11.sp, color = Color(0xFF9CA3AF), fontWeight = FontWeight.Medium)
    }
}

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> "${"%.1f".format(bytes.toDouble() / (1024 * 1024))} MB"
    }
}

private fun uploadAndSendFile(conversationId: String, uri: Uri, context: android.content.Context, chatViewModel: ChatViewModel) {
    val fileName = uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "file_${System.currentTimeMillis()}"
    val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
    chatViewModel.uploadMedia(uri.toString(), mimeType, privateMedia = true) { cdnUrl ->

        if (cdnUrl.isNullOrBlank()) {
            android.widget.Toast.makeText(context, "فشل رفع الملف", android.widget.Toast.LENGTH_SHORT).show()
            return@uploadMedia
        }

        var size = 0L
        try { context.contentResolver.openFileDescriptor(uri, "r")?.use { size = it.statSize } } catch (_: Exception) {}
        chatViewModel.sendFileMessage(conversationId, cdnUrl, fileName, size, mimeType)
    }
}

private fun uploadVoice(file: File, conversationId: String, duration: Int, context: android.content.Context, chatViewModel: ChatViewModel) {
    chatViewModel.uploadMedia(Uri.fromFile(file).toString(), "audio/mp4", privateMedia = true) { cdnUrl ->

        if (cdnUrl.isNullOrBlank()) {
            android.widget.Toast.makeText(context, "فشل رفع الرسالة الصوتية", android.widget.Toast.LENGTH_SHORT).show()
            return@uploadMedia
        }
        chatViewModel.sendVoiceMessage(conversationId, cdnUrl, duration)
    }
}
