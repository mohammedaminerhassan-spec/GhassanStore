package com.example.ui.screens
import android.Manifest
import android.annotation.SuppressLint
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.core.content.ContextCompat
import coil3.compose.AsyncImage
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import com.example.core.localization.AppLanguage
import com.example.core.localization.Localization
import com.example.core.util.GeoUtils
import com.example.ui.theme.LocalAppColors
import com.example.ui.components.LatLng
import com.example.ui.components.LightMapView
import com.example.ui.components.rememberThumbRequest
import com.example.ui.components.formatPrice
import com.example.ui.components.liquidGlass
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import com.example.data.media.VoiceRecorder
import com.example.data.websocket.ChatMessageDto
import com.example.data.websocket.ProductShareDto
import com.example.ui.viewmodel.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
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
    onVoiceCall: (String, String, String, String, String) -> Unit = { _, _, _, _, _ -> },
    onVideoCall: (String, String, String, String, String) -> Unit = { _, _, _, _, _ -> },
    onProductClick: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages by chatViewModel.messages.collectAsStateWithLifecycle()
    val isLoading by chatViewModel.isLoading.collectAsStateWithLifecycle()
    val connectionState by chatViewModel.connectionState.collectAsStateWithLifecycle()
    val conversations by chatViewModel.conversations.collectAsStateWithLifecycle()
    val typingUserId by chatViewModel.typingUserId.collectAsStateWithLifecycle()
    val chatError by chatViewModel.error.collectAsStateWithLifecycle()
    val chatSnackbar = remember { SnackbarHostState() }
    var textMessage by rememberSaveable { mutableStateOf("") }
    // Throttle typing events: only send on state change or every 3s while typing,
    // instead of firing a WebSocket event per keystroke.
    var typingSent by remember { mutableStateOf(false) }
    var lastTypingSentMs by remember { mutableStateOf(0L) }
    var pendingDraft by remember(conversationId) { mutableStateOf<String?>(null) }
    val failedSends = remember(conversationId) { mutableStateListOf<String>() }
    val uploadingFiles = remember(conversationId) { mutableStateListOf<String>() }
    var initialLoadError by remember(conversationId) { mutableStateOf<String?>(null) }
    // Draft recovery is driven by the send callback (see send sites), NOT by
    // matching Arabic substrings in error text — rewording a VM error string
    // must never silently lose the user's typed message.
    fun restoreDraftOnFailure() {
        pendingDraft?.let { draft ->
            if (draft !in failedSends) failedSends.add(0, draft)
            if (textMessage.isBlank()) textMessage = draft
            pendingDraft = null
        }
    }
    LaunchedEffect(chatError) {
        chatError?.let { errorText ->
            // Draft restore for failed text sends happens in the send callback;
            // here we only surface the snackbar + initial-load failure state.
            if (messages.isEmpty() && errorText.contains("تحميل الرسائل")) {
                initialLoadError = errorText
            }
            chatSnackbar.showSnackbar(errorText)
            chatViewModel.clearError()
        }
    }
    var showAttachmentSheet by remember { mutableStateOf(false) }
    var showProductPicker by remember { mutableStateOf(false) }
    var showLocationPicker by remember { mutableStateOf(false) }
    val scrollState = rememberSaveable(saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
        androidx.compose.foundation.lazy.LazyListState()
    }
    val voiceRecorder = remember { VoiceRecorder(context) }
    DisposableEffect(Unit) {
        onDispose {
            voiceRecorder.release()
            ChatVoicePlayerHolder.release()
        }
    }
    DisposableEffect(conversationId) {
        onDispose {
            chatViewModel.sendTyping(conversationId, false)
            chatViewModel.leaveConversation(conversationId)
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, conversationId) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
                chatViewModel.sendTyping(conversationId, false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var isRecording by remember { mutableStateOf(false) }
    var recorderDuration by remember { mutableIntStateOf(0) }
    var lastSendAtMs by remember { mutableLongStateOf(0L) }
    val emptyProductsFlow = remember { MutableStateFlow(emptyList<com.example.data.database.ProductEntity>()) }
    val allProductsState = productViewModel?.allProducts ?: emptyProductsFlow
    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            isRecording = true
            recorderDuration = 0
            voiceRecorder.startRecording()
        } else {
            android.widget.Toast.makeText(context, "يرجى السماح بالميكروفون لتسجيل الصوت", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    val takePictureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            uploadAndSendFile(
                conversationId, uri, context, chatViewModel, scope,
                onStarted = { uploadingFiles.add(it) },
                onFinished = { uploadingFiles.remove(it) }
            )
        } else if (!success) {
            // Delete the orphaned temp capture so failed shots don't pile up in cache.
            try { uri?.path?.let { java.io.File(it).delete() } } catch (_: Exception) {}
            android.widget.Toast.makeText(context, "تعذر التقاط الصورة", android.widget.Toast.LENGTH_SHORT).show()
        }
        pendingCameraUri = null
    }
    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            uploadAndSendFile(
                conversationId, it, context, chatViewModel, scope,
                onStarted = { name -> uploadingFiles.add(name) },
                onFinished = { name -> uploadingFiles.remove(name) }
            )
        }
    }
    val imagePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            uploadAndSendFile(
                conversationId, it, context, chatViewModel, scope,
                onStarted = { name -> uploadingFiles.add(name) },
                onFinished = { name -> uploadingFiles.remove(name) }
            )
        }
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
                if (recorderDuration >= 120) {
                    val file = voiceRecorder.stopRecording()
                    isRecording = false
                    if (file != null) {
                        uploadingFiles.add("رسالة صوتية")
                        uploadVoice(
                            file, conversationId, 120, context, chatViewModel,
                            onFinished = { uploadingFiles.remove("رسالة صوتية") }
                        )
                    }
                    break
                }
            }
        } else {
            recorderDuration = 0
        }
    }
    var pendingShareProduct by remember { mutableStateOf<com.example.data.database.ProductEntity?>(null) }
    pendingShareProduct?.let { product ->
        val imageUrl = product.logoUri.ifBlank { product.imagesUris }
        AlertDialog(
            onDismissRequest = { pendingShareProduct = null },
            title = { Text("مشاركة المنتج") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (imageUrl.isNotBlank() && imageUrl != "default_logo") {
                        AsyncImage(
                            model = rememberThumbRequest(imageUrl, 480),
                            contentDescription = product.title,
                            modifier = Modifier.fillMaxWidth().height(140.dp).clip(RoundedCornerShape(10.dp)),
                            contentScale = ContentScale.Crop
                        )
                    }
                    Text(product.title, fontWeight = FontWeight.Bold)
                    Text(
                        formatPrice(product.price, product.currency),
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    Text("سيظهر هذا المنتج للطرف الآخر كما هو.", color = LocalAppColors.current.onSurfaceMuted, fontSize = 13.sp)
                }
            },
            confirmButton = {
                Button(onClick = {
                    pendingShareProduct = null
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
                }) { Text("إرسال") }
            },
            dismissButton = {
                TextButton(onClick = { pendingShareProduct = null }) { Text("إلغاء") }
            }
        )
    }
    if (showProductPicker) {
        val allProducts by allProductsState.collectAsStateWithLifecycle()
        var productSearchQuery by remember { mutableStateOf("") }
        val myUserId = chatViewModel.currentUserId
        val visibleProducts = remember(allProducts, productSearchQuery, myUserId) {
            val queried = if (productSearchQuery.isBlank()) {
                allProducts
            } else {
                allProducts.filter { it.title.contains(productSearchQuery, ignoreCase = true) }
            }
            queried.filter { it.merchantId == myUserId } + queried.filter { it.merchantId != myUserId }
        }
        ModalBottomSheet(
            onDismissRequest = { showProductPicker = false },
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = LocalAppColors.current.onSurface
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "مشاركة منتج من المتجر",
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = LocalAppColors.current.onSurface
                    )
                    Text(
                        "${visibleProducts.size} منتج",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                OutlinedTextField(
                    value = productSearchQuery,
                    onValueChange = { productSearchQuery = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    placeholder = { Text("ابحث عن منتج…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = "بحث") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )
                if (visibleProducts.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("لا توجد منتجات مسجلة للمشاركة حالياً", color = LocalAppColors.current.onSurfaceMuted, fontSize = 14.sp)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        gridItems(visibleProducts, key = { it.id }) { product ->
                            val imageUrl = product.logoUri.ifBlank { product.imagesUris }
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
                                    .semantics {
                                        role = Role.Button
                                        contentDescription = "مشاركة ${product.title}"
                                    }
                                    .clickable {
                                        showProductPicker = false
                                        pendingShareProduct = product
                                    }
                                    .padding(8.dp)
                            ) {
                                if (imageUrl.isNotBlank() && imageUrl != "default_logo") {
                                    AsyncImage(
                                        model = rememberThumbRequest(imageUrl, 240),
                                        contentDescription = product.title,
                                        modifier = Modifier.fillMaxWidth().height(76.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().height(76.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.Storefront, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    product.title,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = LocalAppColors.current.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    formatPrice(product.price, product.currency),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (showAttachmentSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAttachmentSheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = LocalAppColors.current.onSurface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            ) {
                Text(
                    "مشاركة محتوى",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onSurface,
                    modifier = Modifier.padding(bottom = 16.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceAround
                ) {
                    ChatAttachmentItem(
                        icon = Icons.Default.Image,
                        label = "المعرض",
                        bgColor = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showAttachmentSheet = false
                            imagePickerLauncher.launch("image/*")
                        }
                    )
                    ChatAttachmentItem(
                        icon = Icons.Default.CameraAlt,
                        label = "الكاميرا",
                        bgColor = MaterialTheme.colorScheme.secondary,
                        onClick = {
                            showAttachmentSheet = false
                            try {
                                val file = File(context.cacheDir, "chat_cam_${System.currentTimeMillis()}.jpg")
                                val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                                pendingCameraUri = uri
                                takePictureLauncher.launch(uri)
                            } catch (_: Exception) {
                                imagePickerLauncher.launch("image/*")
                            }
                        }
                    )
                    ChatAttachmentItem(
                        icon = Icons.Default.Storefront,
                        label = "منتج",
                        bgColor = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showAttachmentSheet = false
                            showProductPicker = true
                        }
                    )
                }
                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceAround
                ) {
                    ChatAttachmentItem(
                        icon = Icons.AutoMirrored.Filled.InsertDriveFile,
                        label = "مستند",
                        bgColor = MaterialTheme.colorScheme.tertiary,
                        onClick = {
                            showAttachmentSheet = false
                            filePickerLauncher.launch("*/*")
                        }
                    )
                    ChatAttachmentItem(
                        icon = Icons.Default.Audiotrack,
                        label = "صوتيات",
                        bgColor = LocalAppColors.current.warning,
                        onClick = {
                            showAttachmentSheet = false
                            filePickerLauncher.launch("audio/*")
                        }
                    )
                    ChatAttachmentItem(
                        icon = Icons.Default.LocationOn,
                        label = "الموقع",
                        bgColor = LocalAppColors.current.success,
                        onClick = {
                            showAttachmentSheet = false
                            showLocationPicker = true
                        }
                    )
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
    if (showLocationPicker) {
        LocationPickerSheet(
            onDismiss = { showLocationPicker = false },
            onConfirm = { lat, lng, address, name ->
                showLocationPicker = false
                chatViewModel.sendLocationMessage(conversationId, lat, lng, address, name)
            }
        )
    }
    Scaffold(
        containerColor = LocalAppColors.current.background,
        snackbarHost = { SnackbarHost(chatSnackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                role = androidx.compose.ui.semantics.Role.Button
                                contentDescription = "ملف $otherUserName"
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onProfile(otherUserId) }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (otherUserAvatar.isNotBlank()) {
                                AsyncImage(
                                    model = rememberThumbRequest(otherUserAvatar, 128),
                                    contentDescription = otherUserName,
                                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Text(
                                    text = otherUserName.take(1).uppercase(),
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                otherUserName,
                                fontWeight = FontWeight.SemiBold,
                                color = LocalAppColors.current.onSurface,
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val peerTyping = typingUserId != null &&
                                typingUserId == otherUserId &&
                                typingUserId != chatViewModel.currentUserId
                            val peerOnline = conversations.find { it.id == conversationId }?.otherUserOnline == true
                            if (peerTyping) {
                                Text(
                                    Localization.getString("chat_typing", lang),
                                    color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, fontWeight = FontWeight.Medium
                                )
                            } else if (!connectionState) {
                                Text(
                                    Localization.getString("chat_reconnecting", lang),
                                    color = LocalAppColors.current.warning, fontSize = 11.sp
                                )
                            } else if (peerOnline) {
                                Text(
                                    Localization.getString("online", lang),
                                    color = MaterialTheme.colorScheme.primary, fontSize = 12.sp
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = Localization.getString("back", lang),
                            tint = LocalAppColors.current.onSurface
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            scope.launch {
                                val call = chatViewModel.createCall(otherUserId, "voice")
                                if (call != null) {
                                    onVoiceCall(otherUserId, otherUserName, otherUserName.take(1).uppercase(), call.id.toString(), call.channel)
                                } else {
                                    android.widget.Toast.makeText(context, Localization.getString("error_network", lang), android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        enabled = connectionState
                    ) {
                        Icon(Icons.Default.Phone, contentDescription = Localization.getString("voice_call", lang), tint = LocalAppColors.current.onSurface)
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                val call = chatViewModel.createCall(otherUserId, "video")
                                if (call != null) {
                                    onVideoCall(otherUserId, otherUserName, otherUserName.take(1).uppercase(), call.id.toString(), call.channel)
                                } else {
                                    android.widget.Toast.makeText(context, Localization.getString("error_network", lang), android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        enabled = connectionState
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = Localization.getString("video_call", lang), tint = LocalAppColors.current.onSurface)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(LocalAppColors.current.background)
        ) {
            val isChatOffline by com.example.ui.components.rememberIsOffline()
            com.example.ui.components.OfflineBanner(
                isOffline = isChatOffline,
                onRetry = { chatViewModel.fetchMessages(conversationId) }
            )
            val isHistoryReached by remember {
                derivedStateOf {
                    val info = scrollState.layoutInfo
                    val lastIdx = info.visibleItemsInfo.lastOrNull()?.index
                    val total = info.totalItemsCount
                    total > 0 && lastIdx != null && lastIdx >= total - 1
                }
            }
            val isNearLatest by remember {
                derivedStateOf {
                    val info = scrollState.layoutInfo
                    val lastIdx = info.visibleItemsInfo.lastOrNull()?.index
                    val total = info.totalItemsCount
                    lastIdx != null && total > 0 && lastIdx >= total - 3
                }
            }
            LaunchedEffect(messages.firstOrNull()?.id) {
                if (messages.isNotEmpty() && isNearLatest) {
                    try { scrollState.animateScrollToItem(0) } catch (_: Exception) {}
                }
            }
            LaunchedEffect(isHistoryReached) {
                if (isHistoryReached) {
                    chatViewModel.loadOlderMessages(conversationId)
                }
            }
            if (messages.isEmpty() && isLoading && failedSends.isEmpty() && uploadingFiles.isEmpty()) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    repeat(6) { i ->
                        Box(
                            modifier = Modifier
                                .align(if (i % 2 == 0) Alignment.End else Alignment.Start)
                                .widthIn(max = 220.dp)
                                .fillMaxWidth(if (i % 2 == 0) 0.55f else 0.7f)
                                .height(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        )
                    }
                }
            } else if (messages.isEmpty() && initialLoadError != null && failedSends.isEmpty() && uploadingFiles.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(32.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = initialLoadError ?: "",
                            color = LocalAppColors.current.onSurface,
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center
                        )
                        Button(onClick = {
                            initialLoadError = null
                            chatViewModel.fetchMessages(conversationId)
                        }) { Text("إعادة المحاولة") }
                    }
                }
            } else if (messages.isEmpty() && failedSends.isEmpty() && uploadingFiles.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(32.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            "اتصال مشفر وآمن",
                            color = LocalAppColors.current.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "ابدأ محادثتك التجارية أو شارك منتجاتك مع $otherUserName",
                            color = LocalAppColors.current.onSurfaceMuted,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = scrollState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    reverseLayout = true
                ) {
                    itemsIndexed(
                        failedSends,
                        key = { _, text -> "failed_$text" }
                    ) { idx, text ->
                        FailedSendBubble(
                            text = text,
                            onRetry = {
                                failedSends.removeAt(idx)
                                pendingDraft = text
                                chatViewModel.sendTextMessage(conversationId, text) { sentOk ->
                                    if (sentOk) pendingDraft = null else restoreDraftOnFailure()
                                }
                            },
                            onDismiss = { failedSends.removeAt(idx) },
                            lang = lang
                        )
                    }
                    itemsIndexed(uploadingFiles, key = { index, _ -> "upload_$index" }) { _, name ->
                        UploadingSendBubble(fileName = name, lang = lang)
                    }
                    items(messages, key = { it.id }) { msg ->
                        ChatMessageBubble(msg, otherUserId, chatViewModel.currentUserId, onProductClick, lang = lang)
                    }
                    item(key = "__history_loader__") {
                        if (isHistoryReached) {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                androidx.compose.material3.CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp,
                                    color = LocalAppColors.current.onSurfaceMuted
                                )
                            }
                        } else {
                            androidx.compose.foundation.layout.Spacer(Modifier.height(1.dp))
                        }
                    }
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth().imePadding(),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isRecording) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .liquidGlass(RoundedCornerShape(24.dp), LocalAppColors.current.glassFillSubtle)
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.error)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                "تسجيل... ${recorderDuration}s / 120s",
                                color = if (recorderDuration >= 105) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            IconButton(onClick = {
                                val cancelled = voiceRecorder.stopRecording()
                                isRecording = false
                                try { cancelled?.delete() } catch (_: Exception) {}
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = "إلغاء", tint = LocalAppColors.current.onSurfaceMuted)
                            }
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(contentAlignment = Alignment.Center) {
                            // Pulsing halo while recording — transform+alpha only,
                            // stays cheap at 120fps on weak devices.
                            val pulseTransition = rememberInfiniteTransition(label = "recPulse")
                            val pulseScale by pulseTransition.animateFloat(
                                initialValue = 1f,
                                targetValue = 1.35f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(1100, easing = FastOutSlowInEasing),
                                    repeatMode = RepeatMode.Reverse
                                ),
                                label = "recPulseScale"
                            )
                            val pulseAlpha by pulseTransition.animateFloat(
                                initialValue = 0.55f,
                                targetValue = 0.08f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(1100, easing = FastOutSlowInEasing),
                                    repeatMode = RepeatMode.Reverse
                                ),
                                label = "recPulseAlpha"
                            )
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .graphicsLayer {
                                        scaleX = pulseScale
                                        scaleY = pulseScale
                                        alpha = pulseAlpha
                                    }
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .liquidGlass(CircleShape, LocalAppColors.current.glassFillStrong)
                                    .clickable {
                                        val dur = recorderDuration
                                    val file = voiceRecorder.stopRecording()
                                    isRecording = false
                                    if (file != null && dur >= 1) {
                                        uploadingFiles.add("رسالة صوتية")
                                        uploadVoice(
                                            file, conversationId, dur, context, chatViewModel,
                                            onFinished = { uploadingFiles.remove("رسالة صوتية") }
                                        )
                                    } else {
                                        try { file?.delete() } catch (_: Exception) {}
                                        android.widget.Toast.makeText(context, "التسجيل قصير جداً — تم تجاهله", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "إرسال", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { showAttachmentSheet = true },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Default.AttachFile, contentDescription = "إرفاق", tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(22.dp))
                            }
                            OutlinedTextField(
                                value = textMessage,
                                onValueChange = { newText ->
                                    textMessage = newText
                                    val typing = newText.isNotEmpty()
                                    val nowMs = System.currentTimeMillis()
                                    if (typing != typingSent || (typing && nowMs - lastTypingSentMs >= 3000L)) {
                                        typingSent = typing
                                        lastTypingSentMs = nowMs
                                        chatViewModel.sendTyping(conversationId, typing)
                                    }
                                },
                                placeholder = { Text("اكتب رسالة...", color = LocalAppColors.current.onSurfaceMuted, fontSize = 14.sp) },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Color.Transparent,
                                    unfocusedBorderColor = Color.Transparent,
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    cursorColor = MaterialTheme.colorScheme.primary,
                                    focusedTextColor = LocalAppColors.current.onSurface,
                                    unfocusedTextColor = LocalAppColors.current.onSurface
                                ),
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = {
                                    if (textMessage.isNotBlank()) {
                                        pendingDraft = textMessage.trim()
                                        chatViewModel.sendTextMessage(conversationId, textMessage) { sentOk ->
                                            if (sentOk) pendingDraft = null else restoreDraftOnFailure()
                                        }
                                        chatViewModel.sendTyping(conversationId, false)
                                        textMessage = ""
                                        lastSendAtMs = System.currentTimeMillis()
                                    }
                                })
                            )
                            IconButton(
                                onClick = {
                                    try {
                                        val file = File(context.cacheDir, "chat_cam_${System.currentTimeMillis()}.jpg")
                                        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                                        pendingCameraUri = uri
                                        takePictureLauncher.launch(uri)
                                    } catch (_: Exception) {
                                        imagePickerLauncher.launch("image/*")
                                    }
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Default.CameraAlt, contentDescription = "الكاميرا", tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(22.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        val hasText = textMessage.isNotBlank()
                        val micInteractionSource = remember { MutableInteractionSource() }
                        val micPressed by micInteractionSource.collectIsPressedAsState()
                        val micScale by animateFloatAsState(
                            targetValue = if (micPressed) 0.92f else 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMedium
                            ),
                            label = "micScale"
                        )
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .graphicsLayer {
                                    scaleX = micScale
                                    scaleY = micScale
                                }
                                .clip(CircleShape)
                                .then(
                                    if (hasText) Modifier.background(MaterialTheme.colorScheme.primary, CircleShape)
                                    else Modifier.liquidGlass(CircleShape, LocalAppColors.current.glassFillStrong)
                                )
                                .clickable(interactionSource = micInteractionSource, indication = null) {
                                    if (hasText) {
                                        pendingDraft = textMessage.trim()
                                        chatViewModel.sendTextMessage(conversationId, textMessage) { sentOk ->
                                            if (sentOk) pendingDraft = null else restoreDraftOnFailure()
                                        }
                                        chatViewModel.sendTyping(conversationId, false)
                                        textMessage = ""
                                        lastSendAtMs = System.currentTimeMillis()
                                    } else if (System.currentTimeMillis() - lastSendAtMs >= 700L) {
                                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                            recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        } else {
                                            val started = try { voiceRecorder.startRecording(); true } catch (_: Exception) { false }
                                            if (started) {
                                                isRecording = true
                                                recorderDuration = 0
                                            } else {
                                                android.widget.Toast.makeText(context, "تعذر بدء التسجيل", android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (hasText) Icons.AutoMirrored.Filled.Send else Icons.Default.Mic,
                                contentDescription = if (hasText) "إرسال" else "تسجيل",
                                tint = if (hasText) Color.White else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
private fun chatTimeLabel(createdAt: String): String =
    if (createdAt.length <= 5) createdAt else createdAt.takeLast(5)

@Composable
private fun ChatBubbleFooter(
    msg: ChatMessageDto,
    isMine: Boolean,
    topPadding: androidx.compose.ui.unit.Dp = 0.dp,
    lang: AppLanguage = AppLanguage.ARABIC
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = topPadding),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            chatTimeLabel(msg.createdAt),
            color = LocalAppColors.current.onSurfaceMuted,
            fontSize = 11.sp
        )
        if (isMine) {
            Spacer(Modifier.width(4.dp))
            if (msg.id.startsWith("temp_")) {
                Icon(
                    Icons.Default.Schedule,
                    contentDescription = Localization.getString("chat_sending", lang),
                    tint = LocalAppColors.current.onSurfaceDim,
                    modifier = Modifier.size(14.dp)
                )
            } else {
                Icon(
                    if (msg.isRead) Icons.Default.DoneAll else Icons.Default.Done,
                    contentDescription = if (msg.isRead) {
                        Localization.getString("chat_seen", lang)
                    } else {
                        Localization.getString("chat_delivered", lang)
                    },
                    tint = if (msg.isRead) MaterialTheme.colorScheme.primary else LocalAppColors.current.onSurfaceDim,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
private fun FailedSendBubble(
    text: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    lang: AppLanguage = AppLanguage.ARABIC
) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Row(
            modifier = Modifier
                .widthIn(min = 180.dp, max = 290.dp)
                .clip(RoundedCornerShape(14.dp, 4.dp, 14.dp, 14.dp))
                .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f))
                .padding(start = 12.dp, top = 8.dp, end = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text, color = LocalAppColors.current.onSurface, fontSize = 15.sp, lineHeight = 21.sp)
                Text(
                    Localization.getString("chat_send_failed", lang),
                    color = MaterialTheme.colorScheme.error, fontSize = 11.sp
                )
            }
            IconButton(onClick = onRetry, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = Localization.getString("chat_retry", lang),
                    tint = MaterialTheme.colorScheme.error
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = Localization.getString("chat_delete_failed_message", lang),
                    tint = LocalAppColors.current.onSurfaceMuted
                )
            }
        }
    }
}

@Composable
private fun UploadingSendBubble(fileName: String, lang: AppLanguage = AppLanguage.ARABIC) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Row(
            modifier = Modifier
                .widthIn(min = 180.dp, max = 290.dp)
                .clip(RoundedCornerShape(14.dp, 4.dp, 14.dp, 14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(fileName, color = LocalAppColors.current.onSurface, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    Localization.getString("chat_uploading", lang),
                    color = LocalAppColors.current.onSurfaceMuted, fontSize = 11.sp
                )
            }
            Icon(
                Icons.Default.Schedule,
                contentDescription = Localization.getString("chat_uploading", lang),
                tint = LocalAppColors.current.onSurfaceDim,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: ChatMessageDto,
    otherUserId: String,
    myId: String,
    onProductClick: ((String) -> Unit)? = null,
    lang: AppLanguage = AppLanguage.ARABIC
) {
    val isMine = message.isMine || (myId.isNotBlank() && message.senderId == myId)
    val bubbleColor = if (isMine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    val shape = if (isMine) RoundedCornerShape(14.dp, 4.dp, 14.dp, 14.dp)
    else RoundedCornerShape(4.dp, 14.dp, 14.dp, 14.dp)
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = if (isMine) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        when (message.messageType) {
            "product" -> ChatProductBubble(message, bubbleColor, shape, isMine, onProductClick, lang)
            "location" -> ChatLocationBubble(message, bubbleColor, shape, isMine)
            "voice" -> ChatVoiceBubble(message, bubbleColor, shape, isMine, lang)
            "file" -> ChatFileBubble(message, bubbleColor, shape, isMine, lang)
            "image" -> ChatFileBubble(message, bubbleColor, shape, isMine, lang)
            else -> ChatTextBubble(message, bubbleColor, shape, isMine, lang)
        }
    }
}
@Composable
private fun ChatTextBubble(
    msg: ChatMessageDto,
    bubbleColor: Color,
    shape: RoundedCornerShape,
    isMine: Boolean,
    lang: AppLanguage = AppLanguage.ARABIC
) {
    Box(
        modifier = Modifier
            .widthIn(min = 80.dp, max = 290.dp)
            .clip(shape)
            .background(bubbleColor)
            .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 6.dp)
    ) {
        Column {
            Text(
                msg.text,
                color = LocalAppColors.current.onSurface,
                fontSize = 15.sp,
                lineHeight = 21.sp
            )
            Spacer(Modifier.height(3.dp))
            ChatBubbleFooter(msg, isMine, lang = lang)
        }
    }
}
@Composable
private fun ChatProductBubble(
    msg: ChatMessageDto,
    bubbleColor: Color,
    shape: RoundedCornerShape,
    isMine: Boolean,
    onProductClick: ((String) -> Unit)? = null,
    lang: AppLanguage = AppLanguage.ARABIC
) {
    val productId = msg.product?.id ?: msg.text.removePrefix("Product: ").trim()
    Box(
        modifier = Modifier
            .width(230.dp)
            .clip(shape)
            .background(bubbleColor)
            .then(
                if (onProductClick != null && productId.isNotBlank()) Modifier
                    .semantics {
                        role = Role.Button
                        contentDescription = "عرض المنتج ${msg.product?.title ?: ""}"
                    }
                    .clickable { onProductClick(productId) }
                else Modifier
            )
    ) {
        Column {
            if (msg.product?.image?.isNotEmpty() == true) {
                AsyncImage(
                    model = rememberThumbRequest(msg.product.image, 480),
                    contentDescription = null,
                    modifier = Modifier.fillMaxWidth().height(130.dp).clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)),
                    contentScale = ContentScale.Crop
                )
            }
            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    msg.product?.title ?: "منتج",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = LocalAppColors.current.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                val productPrice = msg.product?.price
                if (productPrice != null && productPrice > 0) {
                    Text(
                        "$productPrice ${msg.product.currency}",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("عرض المنتج", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(4.dp))
                ChatBubbleFooter(msg, isMine, lang = lang)
            }
        }
    }
}
@Composable
private fun ChatVoiceBubble(
    msg: ChatMessageDto,
    bubbleColor: Color,
    shape: RoundedCornerShape,
    isMine: Boolean,
    lang: AppLanguage = AppLanguage.ARABIC
) {
    val context = LocalContext.current
    var isPlaying by remember(msg.id) { mutableStateOf(false) }
    var progress by remember(msg.id) { mutableFloatStateOf(0f) }
    var playError by remember(msg.id) { mutableStateOf(false) }
    val audioManager = remember {
        context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
    }
    var focusRequest by remember(msg.id) { mutableStateOf<android.media.AudioFocusRequest?>(null) }
    fun abandonVoiceFocus() {
        val req = focusRequest
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && req != null) {
            runCatching { audioManager?.abandonAudioFocusRequest(req) }
        }
        focusRequest = null
    }
    fun requestVoiceFocus() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val attributes = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { change ->
                    if (change == android.media.AudioManager.AUDIOFOCUS_LOSS ||
                        change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        isPlaying = false
                    }
                }
                .build()
            focusRequest = req
            runCatching { audioManager?.requestAudioFocus(req) }
        }
    }
    DisposableEffect(msg.id) {
        val onActiveChanged: (String?) -> Unit = { activeId ->
            if (activeId != msg.id && isPlaying) {
                isPlaying = false
                progress = 0f
            }
        }
        ChatVoiceManager.observe(onActiveChanged)
        onDispose {
            ChatVoiceManager.unobserve(onActiveChanged)
            ChatVoicePlayerHolder.stopIfPreparedFor(msg.id)
            abandonVoiceFocus()
            ChatVoiceManager.stopIfActive(msg.id)
        }
    }
    LaunchedEffect(isPlaying) {
        val mp = ChatVoicePlayerHolder.acquire()
        if (!isPlaying) {
            if (ChatVoicePlayerHolder.preparedId == msg.id) {
                runCatching { if (mp.isPlaying) mp.pause() }
            }
            abandonVoiceFocus()
            return@LaunchedEffect
        }
        requestVoiceFocus()
        val needsPrepare = ChatVoicePlayerHolder.preparedId != msg.id
        val localAudioPath: String? = if (needsPrepare && msg.mediaUrl.startsWith("http")) {
            downloadVoiceToCache(context, msg)
        } else null
        val prepared = if (!needsPrepare) {
            true
        } else {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                try {
                    mp.reset()
                    val uri = Uri.parse(msg.mediaUrl)
                    if (localAudioPath != null) {
                        mp.setDataSource(localAudioPath)
                    } else if (msg.mediaUrl.startsWith("content://") || msg.mediaUrl.startsWith("file://")) {
                        mp.setDataSource(context.applicationContext, uri)
                    } else if (msg.mediaUrl.startsWith("http")) {
                        val apiHost = runCatching { java.net.URI(com.example.BuildConfig.BASE_URL).host }.getOrNull()
                        val isApiHost = apiHost != null && uri.host.equals(apiHost, ignoreCase = true)
                        val token = if (isApiHost) try { com.example.core.security.TokenStore.getToken() } catch (_: Exception) { null } else null
                        if (!token.isNullOrBlank()) {
                            mp.setDataSource(context.applicationContext, uri, mapOf("Authorization" to "Bearer $token"))
                        } else {
                            mp.setDataSource(msg.mediaUrl)
                        }
                    } else {
                        mp.setDataSource(msg.mediaUrl)
                    }
                    mp.setOnPreparedListener { if (cont.isActive) cont.resume(true) }
                    mp.setOnErrorListener { _, _, _ ->
                        if (cont.isActive) cont.resume(false)
                        true
                    }
                    mp.prepareAsync()
                    cont.invokeOnCancellation { runCatching { mp.reset() } }
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        }
        if (!prepared) {
            ChatVoicePlayerHolder.preparedId = null
            abandonVoiceFocus()
            playError = true
            isPlaying = false
            progress = 0f
            return@LaunchedEffect
        }
        ChatVoicePlayerHolder.preparedId = msg.id
        ChatVoiceManager.claim(msg.id, mp)
        mp.setOnCompletionListener {
            playError = false
            isPlaying = false
            progress = 0f
            abandonVoiceFocus()
        }
        val started = runCatching { mp.start() }.isSuccess
        if (!started) {
            abandonVoiceFocus()
            playError = true
            isPlaying = false
            return@LaunchedEffect
        }
        while (isActive && isPlaying) {
            val playing = runCatching { mp.isPlaying }.getOrDefault(false)
            if (!playing) break
            val d = runCatching { mp.duration }.getOrDefault(0).coerceAtLeast(1)
            val p = runCatching { mp.currentPosition }.getOrDefault(0)
            progress = (p.toFloat() / d.toFloat()).coerceIn(0f, 1f)
            delay(100)
        }
        if (!isPlaying && ChatVoicePlayerHolder.preparedId == msg.id) {
            runCatching { if (mp.isPlaying) mp.pause() }
            abandonVoiceFocus()
        }
    }
    Box(
        modifier = Modifier
            .widthIn(min = 180.dp, max = 260.dp)
            .clip(shape)
            .background(bubbleColor)
            .padding(10.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .semantics {
                            role = Role.Button
                            contentDescription = if (isPlaying) "إيقاف مؤقت" else "تشغيل الرسالة الصوتية"
                        }
                        .clickable { isPlaying = !isPlaying },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    val barHeights = remember(msg.id) {
                        val seed = msg.id.hashCode()
                        List(26) { i ->
                            val v = kotlin.math.abs(kotlin.math.sin(i * 1.7 + (seed % 97)))
                            (6f + v * 15f).dp
                        }
                    }
                    Row(
                        modifier = Modifier.height(26.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        barHeights.forEachIndexed { index, barHeight ->
                            val playedCount = ((if (progress.isNaN()) 0f else progress) * barHeights.lastIndex).toInt()
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(barHeight)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(
                                        if (index <= playedCount) MaterialTheme.colorScheme.primary
                                        else Color.White.copy(alpha = 0.35f)
                                    )
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${msg.durationSeconds}s",
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
            ChatBubbleFooter(msg, isMine, topPadding = 2.dp, lang = lang)
        }
    }
}
@Composable
private fun ChatFileBubble(
    msg: ChatMessageDto,
    bubbleColor: Color,
    shape: RoundedCornerShape,
    isMine: Boolean,
    lang: AppLanguage = AppLanguage.ARABIC
) {
    val context = LocalContext.current
    val isImage = msg.mimeType.startsWith("image") ||
            msg.fileName.lowercase().endsWith(".jpg") ||
            msg.fileName.lowercase().endsWith(".png") ||
            msg.fileName.lowercase().endsWith(".jpeg") ||
            msg.mediaUrl.contains(".jpg") ||
            msg.mediaUrl.contains(".png")
    var showFull by remember { mutableStateOf(false) }
    if (isImage && msg.mediaUrl.isNotBlank()) {
        Box(
            modifier = Modifier
                .widthIn(min = 180.dp, max = 260.dp)
                    .clip(shape)
                .background(bubbleColor)
                .clickable { showFull = true }
        ) {
            Column {
                AsyncImage(
                    model = rememberThumbRequest(msg.mediaUrl, 520),
                    contentDescription = msg.fileName,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 240.dp),
                    contentScale = ContentScale.Crop
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        msg.fileName.ifBlank { "صورة" },
                        color = LocalAppColors.current.onSurface,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(chatTimeLabel(msg.createdAt), color = LocalAppColors.current.onSurfaceMuted, fontSize = 11.sp)
                        if (isMine) {
                            Spacer(Modifier.width(4.dp))
                            if (msg.id.startsWith("temp_")) {
                                Icon(
                                    Icons.Default.Schedule,
                                    contentDescription = Localization.getString("chat_sending", lang),
                                    tint = LocalAppColors.current.onSurfaceDim,
                                    modifier = Modifier.size(14.dp)
                                )
                            } else {
                                Icon(
                                    if (msg.isRead) Icons.Default.DoneAll else Icons.Default.Done,
                                    contentDescription = if (msg.isRead) {
                                        Localization.getString("chat_seen", lang)
                                    } else {
                                        Localization.getString("chat_delivered", lang)
                                    },
                                    tint = if (msg.isRead) MaterialTheme.colorScheme.primary else LocalAppColors.current.onSurfaceDim,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        if (showFull) {
            androidx.compose.ui.window.Dialog(onDismissRequest = { showFull = false }) {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.94f)).clickable { showFull = false },
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = rememberThumbRequest(msg.mediaUrl, 1080),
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
        Box(
            modifier = Modifier
                .widthIn(min = 180.dp, max = 260.dp)
                    .clip(shape)
                .background(bubbleColor)
                .padding(10.dp)
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(msg.fileName.ifBlank { "ملف" }, fontSize = 14.sp, color = LocalAppColors.current.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(formatFileSize(msg.fileSize), fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted)
                    }
                    if (msg.mediaUrl.isNotBlank()) {
                        IconButton(onClick = {
                            try {
                                val parsed = Uri.parse(msg.mediaUrl)
                                if (parsed.scheme != "https" && parsed.scheme != "content") {
                                    android.widget.Toast.makeText(context, "رابط غير صالح", android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, parsed)
                                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    context.startActivity(intent)
                                }
                            } catch (_: Exception) {
                                android.widget.Toast.makeText(context, "تعذر فتح الملف", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "فتح", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        }
                    }
                }
                ChatBubbleFooter(msg, isMine, topPadding = 4.dp, lang = lang)
            }
        }
    }
}
@Composable
private fun ChatAttachmentItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    bgColor: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .semantics {
                role = Role.Button
                contentDescription = label
            }
            .clickable { onClick() }
            .padding(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(bgColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(26.dp))
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(label, fontSize = 12.sp, color = LocalAppColors.current.onSurface, fontWeight = FontWeight.Medium)
    }
}
/**
 * Downloads a remote voice note into the app cache with auth + tunnel headers.
 * MediaPlayer's own HTTP stack cannot send the ngrok skip-warning header, so
 * tunnel-hosted files otherwise arrive as an HTML interstitial and fail to
 * prepare. Cached by message id; returns the local path or null on failure.
 */
private const val VOICE_CACHE_MAX_FILES = 100
private const val VOICE_CACHE_MAX_BYTES = 50L * 1024L * 1024L

private val voiceHttpClient: okhttp3.OkHttpClient by lazy {
    okhttp3.OkHttpClient.Builder()
        .protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .apply { com.example.core.di.CertPinning.build()?.let { certificatePinner(it) } }
        .build()
}

private fun pruneVoiceCache(dir: java.io.File) {
    val files = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
    var totalBytes = 0L
    files.forEachIndexed { index, file ->
        totalBytes += file.length()
        if (index >= VOICE_CACHE_MAX_FILES || totalBytes > VOICE_CACHE_MAX_BYTES) {
            runCatching { file.delete() }
        }
    }
}

private suspend fun downloadVoiceToCache(
    context: android.content.Context,
    msg: ChatMessageDto
): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    var tmpFile: java.io.File? = null
    try {
        val dir = java.io.File(context.cacheDir, "voice_cache").apply { mkdirs() }
        val safeId = msg.id.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val out = java.io.File(dir, "$safeId.m4a")
        if (out.exists() && out.length() > 0L) {
            runCatching { out.setLastModified(System.currentTimeMillis()) }
            return@withContext out.absolutePath
        }
        val reqBuilder = okhttp3.Request.Builder()
            .url(msg.mediaUrl)
            .header("Accept", "audio/*")
        val apiHost = runCatching { java.net.URI(com.example.BuildConfig.BASE_URL).host }.getOrNull()
        val urlHost = runCatching { java.net.URI(msg.mediaUrl).host }.getOrNull()
        if (apiHost != null && urlHost.equals(apiHost, ignoreCase = true)) {
            val token = try { com.example.core.security.TokenStore.getToken() } catch (_: Exception) { null }
            if (!token.isNullOrBlank()) reqBuilder.header("Authorization", "Bearer $token")
        }
        com.example.core.di.TunnelHeaders.apply(reqBuilder, urlHost)
        voiceHttpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) return@withContext null
            val body = response.body ?: return@withContext null
            tmpFile = java.io.File(dir, "$safeId.m4a.tmp")
            body.byteStream().use { input ->
                tmpFile!!.outputStream().use { output -> input.copyTo(output) }
            }
        }
        val downloaded = tmpFile ?: return@withContext null
        if (downloaded.length() <= 0L) {
            downloaded.delete()
            return@withContext null
        }
        if (!downloaded.renameTo(out)) {
            downloaded.copyTo(out, overwrite = true)
            downloaded.delete()
        }
        pruneVoiceCache(dir)
        out.absolutePath
    } catch (e: kotlinx.coroutines.CancellationException) {
        tmpFile?.delete()
        throw e
    } catch (_: Exception) {
        tmpFile?.delete()
        null
    }
}

private object ChatVoicePlayerHolder {
    @Volatile private var shared: android.media.MediaPlayer? = null
    @Volatile var preparedId: String? = null
    @Synchronized fun acquire(): android.media.MediaPlayer {
        shared?.let { return it }
        val created = android.media.MediaPlayer()
        shared = created
        return created
    }
    @Synchronized fun stopIfPreparedFor(id: String) {
        if (preparedId != id) return
        val mp = shared ?: return
        runCatching { if (mp.isPlaying) mp.stop() }
        runCatching { mp.reset() }
        preparedId = null
    }
    @Synchronized fun release() {
        val mp = shared ?: return
        runCatching { if (mp.isPlaying) mp.stop() }
        runCatching { mp.reset() }
        runCatching { mp.release() }
        shared = null
        preparedId = null
    }
}
private object ChatVoiceManager {
    @Volatile
    private var currentId: String? = null
    @Volatile
    private var activePlayer: android.media.MediaPlayer? = null
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<(String?) -> Unit>()
    fun claim(id: String, player: android.media.MediaPlayer) {
        if (currentId != null && currentId != id) {
            runCatching { if (activePlayer?.isPlaying == true) activePlayer?.pause() }
        }
        currentId = id
        activePlayer = player
        listeners.forEach { runCatching { it(currentId) } }
    }
    fun stopIfActive(id: String) {
        if (currentId == id) {
            runCatching { if (activePlayer?.isPlaying == true) activePlayer?.pause() }
            currentId = null
            activePlayer = null
            listeners.forEach { runCatching { it(null) } }
        }
    }
    fun current(): String? = currentId
    fun observe(onChange: (String?) -> Unit) {
        listeners.add(onChange)
        onChange(currentId)
    }
    fun unobserve(onChange: (String?) -> Unit) {
        listeners.remove(onChange)
    }
}
private fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> "${"%.1f".format(bytes.toDouble() / (1024 * 1024))} MB"
    }
}
private fun resolveChatFileName(context: android.content.Context, uri: Uri): String {
    try {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (i != -1) {
                        val n = c.getString(i)
                        if (!n.isNullOrBlank()) return n.take(255)
                    }
                }
            }
        }
    } catch (_: Exception) {}
    val seg = uri.lastPathSegment?.substringAfterLast("/")?.takeIf { it.isNotBlank() } ?: ""
    if (seg.isNotBlank() && !seg.startsWith("image:") && !seg.startsWith("video:") && !seg.startsWith("audio:")) return seg.take(255)
    return "file_${System.currentTimeMillis()}"
}
private fun uploadAndSendFile(
    conversationId: String,
    uri: Uri,
    context: android.content.Context,
    chatViewModel: ChatViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    onStarted: ((String) -> Unit)? = null,
    onFinished: ((String) -> Unit)? = null,
) {
    scope.launch {
        val (fileName, mimeType, size) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val name = resolveChatFileName(context, uri)
            val mime = try { context.contentResolver.getType(uri) } catch (_: Exception) { null }
                ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
            var sz = 0L
            try { context.contentResolver.openFileDescriptor(uri, "r")?.use { sz = it.statSize } } catch (_: Exception) {}
            Triple(name, mime, sz)
        }
        if (size > 16L * 1024L * 1024L) {
            android.widget.Toast.makeText(context, "الملف كبير جداً — الحد الأقصى 16MB", android.widget.Toast.LENGTH_LONG).show()
            return@launch
        }
        onStarted?.invoke(fileName)
        chatViewModel.uploadMedia(uri.toString(), mimeType, privateMedia = true) { cdnUrl ->
            onFinished?.invoke(fileName)
            if (cdnUrl.isNullOrBlank()) {
                android.widget.Toast.makeText(context, "فشل رفع الملف", android.widget.Toast.LENGTH_SHORT).show()
                return@uploadMedia
            }
            chatViewModel.sendFileMessage(conversationId, cdnUrl, fileName, size, mimeType.take(128))
        }
    }
}
private fun uploadVoice(
    file: File,
    conversationId: String,
    duration: Int,
    context: android.content.Context,
    chatViewModel: ChatViewModel,
    onFinished: (() -> Unit)? = null
) {
    val uri = try {
        androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
    } catch (_: Exception) {
        try { Uri.fromFile(file) } catch (_: Exception) { onFinished?.invoke(); return }
    }
    chatViewModel.uploadMedia(uri.toString(), "audio/mp4", privateMedia = true) { cdnUrl ->
        onFinished?.invoke()
        if (cdnUrl.isNullOrBlank()) {
            android.widget.Toast.makeText(context, "فشل رفع الرسالة الصوتية", android.widget.Toast.LENGTH_SHORT).show()
            return@uploadMedia
        }
        chatViewModel.sendVoiceMessage(conversationId, cdnUrl, duration.coerceIn(1, 120))
    }
}
@Composable
private fun LocationPickerSheet(
    onDismiss: () -> Unit,
    onConfirm: (Double, Double, String, String) -> Unit
) {
    val context = LocalContext.current
    var myGps by remember { mutableStateOf<android.location.Location?>(null) }
    var picked by remember { mutableStateOf<LatLng?>(null) }
    var address by remember { mutableStateOf("") }
    var locating by remember { mutableStateOf(true) }
    var resolving by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }
    var locateTick by remember { mutableIntStateOf(0) }
    @SuppressLint("MissingPermission")
    suspend fun locateOnce(): android.location.Location? {
        if (!GeoUtils.hasLocationPermission(context)) return null
        runCatching { GeoUtils.getCurrentLocation(context) }.getOrNull()?.let { return it }
        return try {
            val client = LocationServices.getFusedLocationProviderClient(context)
            val src = CancellationTokenSource()
            withTimeoutOrNull(8000L) {
                suspendCancellableCoroutine<android.location.Location?> { cont ->
                    client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, src.token)
                        .addOnSuccessListener { cont.resume(it) }
                        .addOnFailureListener { cont.resume(null) }
                    cont.invokeOnCancellation { src.cancel() }
                }
            }
        } catch (_: Exception) { null }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { locateTick++ }
    LaunchedEffect(locateTick) {
        locating = true
        if (!GeoUtils.hasLocationPermission(context)) {
            if (locateTick == 0) {
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            } else {
                permissionDenied = true
            }
            locating = false
            return@LaunchedEffect
        }
        permissionDenied = false
        val loc = locateOnce()
        myGps = loc
        if (loc != null) picked = LatLng(loc.latitude, loc.longitude)
        locating = false
    }
    val viewCenter = picked ?: LatLng(33.5731, -7.5898)
    LaunchedEffect(picked?.latitude, picked?.longitude) {
        val t = picked
        if (t != null) {
            resolving = true
            address = GeoUtils.reverseGeocode(t.latitude, t.longitude).orEmpty()
            resolving = false
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "اختر الموقع",
                        color = LocalAppColors.current.onSurface,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        if (GeoUtils.hasLocationPermission(context)) {
                            locateTick++
                        } else {
                            permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        }
                    }) {
                        Icon(
                            Icons.Default.GpsFixed,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (permissionDenied) {
                    Text(
                        text = "تم رفض إذن الموقع. فعّله من إعدادات التطبيق لاستخدام موقعك الحالي، أو اختر الموقع يدوياً على الخريطة.",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(280.dp)
                        .clip(RoundedCornerShape(14.dp))
                ) {
                    LightMapView(
                        center = viewCenter,
                        markers = picked?.let { listOf(it) } ?: emptyList(),
                        onTap = { picked = it },
                        myLocation = myGps?.let { LatLng(it.latitude, it.longitude) },
                        zoom = 16.0,
                        recenterKey = "${viewCenter.latitude},${viewCenter.longitude}"
                    )
                    if (locating) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = address.ifBlank {
                            if (resolving) "..." else if (locating) "..." else "لم يتم تحديد الموقع بعد"
                        },
                        color = LocalAppColors.current.onSurface,
                        fontSize = 13.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("الغاء", color = LocalAppColors.current.onSurfaceMuted)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val p = picked ?: return@Button
                            val a = address.ifBlank { "${p.latitude}, ${p.longitude}" }
                            onConfirm(p.latitude, p.longitude, a, a)
                        },
                        enabled = picked != null,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                    ) {
                        Text("ارسال", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
@Composable
private fun ChatLocationBubble(
    msg: ChatMessageDto,
    bubbleColor: Color,
    shape: RoundedCornerShape,
    isMine: Boolean
) {
    val loc = msg.location
    val point = remember(loc?.lat, loc?.lng) {
        if (loc != null) LatLng(loc.lat, loc.lng) else null
    }
    var openFull by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .width(250.dp)
            .clip(shape)
            .background(bubbleColor)
    ) {
        if (point != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { openFull = true },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.clickable { openFull = true }
                ) {
                    Icon(
                        Icons.Default.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "موقع",
                        color = LocalAppColors.current.onSurfaceMuted,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${point.latitude}, ${point.longitude}",
                        color = LocalAppColors.current.onSurface,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.LocationOn,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = (loc?.name?.takeIf { it.isNotBlank() } ?: loc?.address).orEmpty()
                        .ifBlank { msg.text },
                    color = LocalAppColors.current.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!loc?.address.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = loc?.address.orEmpty(),
                    color = LocalAppColors.current.onSurfaceMuted,
                    fontSize = 12.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (openFull && point != null) {
            Dialog(onDismissRequest = { openFull = false }) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(Modifier.padding(12.dp)) {
                        LightMapView(
                            center = point,
                            markers = listOf(point),
                            zoom = 16.0,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(420.dp)
                                .clip(RoundedCornerShape(14.dp)),
                            recenterKey = "full:${point.latitude},${point.longitude}"
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = (loc?.name?.takeIf { it.isNotBlank() } ?: loc?.address).orEmpty()
                                .ifBlank { msg.text },
                            color = LocalAppColors.current.onSurface,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
