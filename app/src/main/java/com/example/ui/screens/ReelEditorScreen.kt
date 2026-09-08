package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.data.database.ReelEntity
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.ShopViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import com.example.data.media.FFmpegEngine
import com.example.data.media.MediaStorage

import androidx.lifecycle.compose.collectAsStateWithLifecycle
// ══════════════════════════════════════════════════════════
// REEL EDITOR SCREEN — Complete video picker + AI + publish
// ══════════════════════════════════════════════════════════

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReelEditorScreen(
    viewModel: ShopViewModel,
    onPublishSuccess: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    // P1 rotation survival: form fields use rememberSaveable (survive rotation);
    // the picked video URI string lives in ShopViewModel SavedStateHandle
    // (survives rotation + process death). reelUploadState is ViewModel-scoped
    // StateFlow (not composable remember) + WorkManager LiveData below.
    val savedVideoUriString by viewModel.draftVideoUri.collectAsStateWithLifecycle()
    // Video selection (URI restored from SavedStateHandle after rotation)
    var selectedVideoUri by remember(savedVideoUriString) {
        mutableStateOf(savedVideoUriString?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) })
    }
    var videoFileName by rememberSaveable { mutableStateOf("") }

    // Reel metadata fields
    var reelTitle by rememberSaveable { mutableStateOf("") }
    var reelDescription by rememberSaveable { mutableStateOf("") }
    var reelHashtags by rememberSaveable { mutableStateOf("") }

    // Processing states
    var processingStep by remember { mutableIntStateOf(0) }
    // 0=idle, 1=processing ffmpeg, 2=ai checking, 3=ai_approved, 4=ai_rejected
    var processingMessage by remember { mutableStateOf("") }
    var isPublishing by remember { mutableStateOf(false) }
    var aiRejectionReason by remember { mutableStateOf("") }  // shown when AI blocks publish
    var showRejectionDialog by remember { mutableStateOf(false) }
    var compressProgress by remember { mutableFloatStateOf(0f) }
    var wasReencoded by remember { mutableStateOf(false) }
    var savedPercent by remember { mutableFloatStateOf(0f) }

    // Thumbnail simulation (use video URI as placeholder)
    var thumbnailUri by remember { mutableStateOf<String?>(null) }
    var selectedThumbnailIndex by remember { mutableIntStateOf(0) }

    // Custom Attachments & Linking
    var customThumbnailUri by remember { mutableStateOf<Uri?>(null) }
    var customAudioUri by remember { mutableStateOf<Uri?>(null) }
    var linkedProductId by rememberSaveable { mutableStateOf("") }
    val allProducts by viewModel.allProducts.collectAsStateWithLifecycle()
    val sellerProducts = remember(allProducts, viewModel.currentUser.value) {
        allProducts.filter { it.merchantId == (viewModel.currentUser.value?.id ?: "") }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? -> uri?.let { customThumbnailUri = it } }
    
    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? -> uri?.let { customAudioUri = it } }

    // P0 FIX permissions: runtime launcher for READ_MEDIA_* (consistent with
    // existing CAMERA/RECORD_AUDIO launchers). Picker still works without, but
    // pre-grant avoids picker denial on API 33+.
    var hasMediaPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= 33) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }
        )
    }
    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        hasMediaPermission = perms.values.any { it }
        if (!hasMediaPermission) {
            Toast.makeText(context, "إذن الوسائط مطلوب لاختيار الفيديو", Toast.LENGTH_SHORT).show()
        }
    }
    fun ensureMediaPermission(onGranted: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            val hasVideo = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            val hasImages = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (hasVideo && hasImages && hasAudio) {
                hasMediaPermission = true
                onGranted()
            } else {
                mediaPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.READ_MEDIA_AUDIO
                    )
                )
                // Optimistic: still open picker (system picker doesn't require grant).
                onGranted()
            }
        } else {
            onGranted()
        }
    }

    // Real upload progress (P0 FIX: replaces fake 0.2/0.5/0.8 stages).
    val reelUploadState by viewModel.reelUploadState.collectAsStateWithLifecycle()
    // P1 rotation survival: also observe WorkManager by id when uploads move to
    // background workers — survives rotation even if the composable restarts.
    // Uses the Flow API (no extra livedata-compose dep) collected lifecycle-aware.
    val uploadWorkId by viewModel.uploadWorkId.collectAsStateWithLifecycle()
    val uploadWorkInfo by remember(uploadWorkId) {
        uploadWorkId?.let { androidx.work.WorkManager.getInstance(context).getWorkInfoByIdFlow(it) }
            ?: kotlinx.coroutines.flow.flowOf(null)
    }.collectAsStateWithLifecycle(initialValue = null)

    // P0 FIX reel publish wiring: keeps local Room row as queue, then uploads
    // video+thumb via uploadToCdn(type=product) + createReelOnServer(same id) on IO.
    // On success marks SYNCED (finishReelUpload); on failure shows real error + failReelUpload().
    fun launchReelPublish() {
        // P1 offline guard: block publish with toast when offline.
        if (!com.example.core.util.ConnectivityUtil.requireOnline(context) { _ ->
                Toast.makeText(context, "لا يوجد اتصال", Toast.LENGTH_SHORT).show()
            }) return
        if (reelTitle.isBlank()) {
            Toast.makeText(context, "الرجاء إدخال عنوان للريلز", Toast.LENGTH_SHORT).show()
            return
        }
        if (isPublishing) return
        val videoUriSnapshot = selectedVideoUri
        if (videoUriSnapshot == null) {
            Toast.makeText(context, "اختر فيديو أولاً", Toast.LENGTH_SHORT).show()
            return
        }
        isPublishing = true
        coroutineScope.launch {
            val reelId = "reel_${UUID.randomUUID()}"
            viewModel.startReelUpload(reelId)
            try {
                val user = viewModel.currentUser.value
                val finalDescription = reelDescription.ifBlank { reelTitle }
                val hashtagsSuffix = reelHashtags
                viewModel.updateReelUploadProgress(reelId, 0.05f)
                // Persistent copies (local queue files).
                val persistentVideo = MediaStorage.copyUriToPersistent(context, videoUriSnapshot, "reel_video")
                val thumbSource = customThumbnailUri
                val persistentThumb = if (thumbSource != null) {
                    MediaStorage.copyUriToPersistent(context, thumbSource, "reel_thumb")
                } else {
                    thumbnailUri?.takeIf { it.isNotBlank() && !it.startsWith("content://") } ?: persistentVideo
                }
                val audioSource = customAudioUri
                val persistentAudio = if (audioSource != null) {
                    MediaStorage.copyUriToPersistent(context, audioSource, "reel_audio")
                } else ""
                // Keep local Room row as queue (offline-first).
                val newReel = ReelEntity(
                    id = reelId,
                    productId = linkedProductId,
                    videoUri = persistentVideo,
                    thumbnailUri = persistentThumb,
                    audioUri = persistentAudio,
                    description = "$finalDescription\n$hashtagsSuffix".trim(),
                    viewsCount = 0,
                    likesCount = 0,
                    merchantId = user?.id ?: "",
                    merchantName = user?.name ?: "تاجر",
                    merchantAvatar = user?.avatarUri ?: ""
                )
                viewModel.repository.insertReel(newReel)
                // Server upload on IO with real progress 0.1..0.95 (CountingRequestBody).
                var remoteVideoForError = ""
                val serverOk = withContext(Dispatchers.IO) {
                    viewModel.updateReelUploadProgress(reelId, 0.1f)
                    // StateFlow is thread-safe — update directly from IO (no coroutine flood).
                    val rv = viewModel.repository.uploadToCdn(persistentVideo) { p ->
                        viewModel.updateReelUploadProgress(reelId, 0.1f + p * 0.6f)
                    }
                    remoteVideoForError = rv
                    if (rv.isBlank()) throw IllegalStateException("video upload failed (type=product)")
                    viewModel.updateReelUploadProgress(reelId, 0.75f)
                    val rt = if (persistentThumb != persistentVideo && persistentThumb.isNotBlank()) {
                        viewModel.repository.uploadToCdn(persistentThumb) { p ->
                            viewModel.updateReelUploadProgress(reelId, 0.75f + p * 0.1f)
                        }
                    } else rv
                    viewModel.updateReelUploadProgress(reelId, 0.88f)
                    val ra = if (persistentAudio.isNotBlank()) {
                        viewModel.repository.uploadToCdn(persistentAudio)
                    } else ""
                    val ok = viewModel.repository.createReelOnServer(
                        reelId = reelId,
                        productId = linkedProductId,
                        videoUrl = rv,
                        description = "$finalDescription\n$hashtagsSuffix".trim(),
                        thumbnailUrl = rt.ifBlank { rv },
                        audioUrl = ra
                    )
                    kotlinx.coroutines.delay(50)
                    viewModel.updateReelUploadProgress(reelId, 0.95f)
                    ok
                }
                if (!serverOk) throw IllegalStateException("server rejected reel ($remoteVideoForError)")
                viewModel.finishReelUpload()
                viewModel.setDraftVideoUri(null)
                delay(300)
                isPublishing = false
                Toast.makeText(context, "تم نشر الريلز بنجاح! ✓", Toast.LENGTH_SHORT).show()
                onPublishSuccess()
            } catch (e: Exception) {
                Log.e("ReelEditorScreen", "Reel publish failed", e)
                viewModel.failReelUpload()
                isPublishing = false
                Toast.makeText(context, "فشل النشر: ${e.message ?: "خطأ غير معروف"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // Video picker launcher
    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            selectedVideoUri = it
            viewModel.setDraftVideoUri(it.toString())
            videoFileName = it.lastPathSegment ?: "video.mp4"
            thumbnailUri = it.toString()

            // Start processing pipeline with real FFmpeg
            coroutineScope.launch {
                processingStep = 1
                compressProgress = 0f
                processingMessage = "جارٍ تحليل الفيديو..."

                val prepareResult = FFmpegEngine.prepareReelVideo(context, it) { p ->
                    compressProgress = p
                }
                val finalVideoUri = if (prepareResult.isSuccess) {
                    val prep = prepareResult.getOrThrow()
                    if (prep.wasReencoded) {
                        wasReencoded = true
                        savedPercent = prep.compressionRatio
                        processingMessage = "تم ضبط الجودة ✓ (720p @ ${prep.targetFps}fps)"
                        Log.i("ReelEditorScreen", "FFmpeg re-encode: ${prep.originalWidth}x${prep.originalHeight} ${prep.originalFps?.toInt()}fps → 720p@${prep.targetFps}fps, saved ${"%.0f".format(prep.compressionRatio)}%")
                    } else {
                        wasReencoded = false
                        savedPercent = 0f
                        processingMessage = "الفيديو جاهز — الجودة ممتازة كما هي ✓"
                        Log.i("ReelEditorScreen", "No re-encode needed: ${prep.originalWidth}x${prep.originalHeight} ${prep.originalFps?.toInt()}fps (≤720p/30fps)")
                    }
                    prep.outputUri
                } else {
                    Log.w("ReelEditorScreen", "FFmpeg compression fallback to original video: ${prepareResult.exceptionOrNull()?.message}")
                    processingMessage = "تعذر الضغط — سيتم استخدام الفيديو الأصلي"
                    it
                }
                selectedVideoUri = finalVideoUri
                viewModel.setDraftVideoUri(finalVideoUri.toString())

                // Generate thumbnail using FFmpeg if not set
                val thumbResult = FFmpegEngine.generateThumbnail(context, finalVideoUri, 1f)
                if (thumbResult.isSuccess) {
                    thumbnailUri = Uri.fromFile(thumbResult.getOrThrow()).toString()
                }

                processingMessage = "تم تجهيز الضغط بنجاح ✓"
                delay(300)

                // AI moderation + description generation (Gemini 2.5 Flash)
                processingStep = 2
                processingMessage = "🔍 جارٍ فحص المحتوى بالذكاء الاصطناعي..."
                viewModel.inspectAndGenerateAd(
                    title = reelTitle.ifEmpty { "منتوج مميز" },
                    category = "ترفيه",
                    desc = reelDescription
                ) { isSafe, reason, description ->
                    if (isSafe) {
                        if (description.isNotBlank()) {
                            reelDescription = description
                        }
                        reelHashtags = "#GhassanStore #المغرب #منتجات_مغربية #تسوق_اون_لاين"
                        processingStep = 3  // AI approved — can publish
                        processingMessage = "✅ المحتوى مقبول — يمكنك النشر الآن!"
                    } else {
                        // AI rejected — BLOCK publishing
                        processingStep = 4
                        aiRejectionReason = reason
                        showRejectionDialog = true
                        processingMessage = "❌ المحتوى مرفوض"
                    }
                }
            }
        }
    }

    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        // ── Top Bar (gradient premium) ─────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF1A0A3D), LocalAppColors.current.background)
                    )
                )
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.md),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            GsIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                onClick = onCancel,
                containerColor = LocalAppColors.current.surfaceVariant,
                tint = LocalAppColors.current.onBackground
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "نشر ريلز جديد",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Black,
                    color = Color.White
                )
                Text(
                    text = "اختر فيديو وحرر التفاصيل",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF9CA3AF)
                )
            }
            // Publish button in header (available once video is selected)
            // ── Rejection Dialog ─────────────────────────────────
            if (showRejectionDialog) {
                AlertDialog(
                    onDismissRequest = { showRejectionDialog = false },
                    icon = {
                        Icon(
                            Icons.Default.Block,
                            contentDescription = "تم رفض المحتوى",
                            tint = Error,
                            modifier = Modifier.size(32.dp)
                        )
                    },
                    title = {
                        Text(
                            "❌ تم رفض المحتوى",
                            fontWeight = FontWeight.Bold,
                            color = Error
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "لا يمكن نشر هذا الريلز لأن المحتوى لا يتوافق مع سياسة GhassanStore.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (aiRejectionReason.isNotBlank()) {
                                Text(
                                    text = "السبب: $aiRejectionReason",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = LocalAppColors.current.onSurfaceMuted
                                )
                            }
                            Text(
                                text = "يرجى تعديل العنوان أو الوصف والمحاولة مجدداً.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Warning
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            showRejectionDialog = false
                            // Reset so user can edit and retry
                            processingStep = 1
                            processingMessage = ""
                        }) {
                            Text("تعديل وإعادة المحاولة", color = BrandLight)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            showRejectionDialog = false
                            // ALGORITHM no: delete rejected video from editor + clear
                            // draft (SavedStateHandle) w rja3 l upload screen.
                            try {
                                val uri = selectedVideoUri
                                if (uri != null && uri.scheme == "file") {
                                    try { uri.path?.let { java.io.File(it).delete() } } catch (_: Exception) {}
                                }
                            } catch (_: Exception) {}
                            try { viewModel.setDraftVideoUri(null) } catch (_: Exception) {}
                            selectedVideoUri = null
                            thumbnailUri = null
                            reelTitle = ""
                            reelDescription = ""
                            aiRejectionReason = ""
                            processingStep = 0
                            processingMessage = ""
                            onCancel()
                        }) {
                            Text("حذف الفيديو والرجوع", color = Error)
                        }
                    }
                )
            }

            if (selectedVideoUri != null) {
                Box(
                    modifier = Modifier
                        .background(
                            // Grey out publish button if AI hasn't approved.
                            // P1 light-theme: disabled state uses theme muted (was Gray/DarkGray).
                            if (processingStep == 3) Brush.linearGradient(GradientBrand)
                            else Brush.linearGradient(listOf(LocalAppColors.current.onSurfaceMuted, LocalAppColors.current.border)),
                            RoundedCornerShape(AppRadius.sm)
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            // Only allow publish when AI has approved (step 3)
                            if (processingStep != 3) {
                                val msg = when (processingStep) {
                                    0, 1 -> "انتظر حتى يكتمل فحص المحتوى بالذكاء الاصطناعي"
                                    2 -> "جارٍ الفحص... يرجى الانتظار"
                                    4 -> "المحتوى مرفوض — يرجى التعديل أولاً"
                                    else -> "يرجى الانتظار"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                return@clickable
                            }
                            if (isPublishing) return@clickable
                            // P0 FIX: shared real publish (Room queue + CDN + server, real progress).
                            launchReelPublish()
                        }
                        .padding(horizontal = AppSpacing.md, vertical = AppSpacing.sm)
                ) {
                    Text(
                        text = "نشر",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            } else {
                Box(modifier = Modifier.width(60.dp)) // spacer
            }
        }

        GsDivider()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(AppSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.lg)
        ) {
            // ── Step 1: Video Picker ──────────────────────────────
            val previewUri = selectedVideoUri
            if (previewUri == null) {
                VideoPickerCard(
                    onPickVideo = { ensureMediaPermission { videoPickerLauncher.launch("video/*") } }
                )
            } else {
                // ── Video Preview Card ────────────────────────────
                VideoPreviewCard(
                    videoUri = previewUri,
                    processingStep = processingStep,
                    processingMessage = processingMessage,
                    compressProgress = compressProgress,
                    wasReencoded = wasReencoded,
                    savedPercent = savedPercent,
                    selectedThumbnailIndex = selectedThumbnailIndex,
                    onThumbnailSelected = { selectedThumbnailIndex = it },
                    onChangeVideo = {
                        selectedVideoUri = null
                        viewModel.setDraftVideoUri(null)
                        processingStep = 0
                        reelDescription = ""
                        selectedThumbnailIndex = 0
                    }
                )
            }

            // ── Reel Metadata Form (shown after video selection) ──
            AnimatedVisibility(
                visible = selectedVideoUri != null && processingStep >= 1,
                enter = fadeIn() + slideInVertically(initialOffsetY = { it })
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.lg)) {

                    // Title field
                    OutlinedTextField(
                        value = reelTitle,
                        onValueChange = { reelTitle = it },
                        label = { Text("عنوان الريلز") },
                        placeholder = { Text("مثال: أجمل قفطان مغربي لموسم 2026", color = LocalAppColors.current.onSurfaceMuted) },
                        leadingIcon = {
                            Icon(Icons.Default.Title, contentDescription = "أيقونة", tint = BrandLight)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(AppRadius.md),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = BrandLight,
                            unfocusedBorderColor = LocalAppColors.current.border,
                            focusedLabelColor = BrandLight,
                            focusedTextColor = LocalAppColors.current.onBackground,
                            unfocusedTextColor = LocalAppColors.current.onBackground,
                            cursorColor = BrandLight,
                            focusedContainerColor = LocalAppColors.current.surface,
                            unfocusedContainerColor = LocalAppColors.current.surface
                        ),
                        singleLine = true
                    )

                    // Description field
                    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "الوصف",
                                style = MaterialTheme.typography.labelMedium,
                                color = LocalAppColors.current.onSurfaceMuted
                            )
                            if (processingStep == 2) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        color = BrandLight,
                                        strokeWidth = 2.dp
                                    )
                                    Text(
                                        text = "الذكاء الاصطناعي يكتب...",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = BrandLight
                                    )
                                }
                            } else {
                                Text(
                                    text = "توليد بالذكاء الاصطناعي",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = BrandLight,
                                    modifier = Modifier.clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        if (reelTitle.isBlank()) {
                                            Toast.makeText(context, "اكتب العنوان أولاً", Toast.LENGTH_SHORT).show()
                                            return@clickable
                                        }
                                        coroutineScope.launch {
                                            processingStep = 2
                                            viewModel.inspectAndGenerateAd(
                                                title = reelTitle,
                                                category = "منتجات",
                                                desc = reelDescription
                                            ) { isSafe, _, description ->
                                                if (isSafe && description.isNotBlank()) {
                                                    reelDescription = description
                                                }
                                                processingStep = 3
                                            }
                                        }
                                    }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = reelDescription,
                            onValueChange = { reelDescription = it },
                            placeholder = { Text("اكتب وصفاً جذاباً للريلز...", color = LocalAppColors.current.onSurfaceMuted) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp),
                            shape = RoundedCornerShape(AppRadius.md),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = BrandLight,
                                unfocusedBorderColor = LocalAppColors.current.border,
                                focusedTextColor = LocalAppColors.current.onBackground,
                                unfocusedTextColor = LocalAppColors.current.onBackground,
                                cursorColor = BrandLight,
                                focusedContainerColor = LocalAppColors.current.surface,
                                unfocusedContainerColor = LocalAppColors.current.surface
                            ),
                            maxLines = 6
                        )
                    }

                    // Hashtags field
                    OutlinedTextField(
                        value = reelHashtags,
                        onValueChange = { reelHashtags = it },
                        label = { Text("الهاشتاقات") },
                        placeholder = { Text("#GhassanStore #المغرب", color = LocalAppColors.current.onSurfaceMuted) },
                        leadingIcon = {
                            Icon(Icons.Default.Tag, contentDescription = "أيقونة", tint = BrandLight)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(AppRadius.md),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = BrandLight,
                            unfocusedBorderColor = LocalAppColors.current.border,
                            focusedLabelColor = BrandLight,
                            focusedTextColor = LocalAppColors.current.onBackground,
                            unfocusedTextColor = LocalAppColors.current.onBackground,
                            cursorColor = BrandLight,
                            focusedContainerColor = LocalAppColors.current.surface,
                            unfocusedContainerColor = LocalAppColors.current.surface
                        ),
                        singleLine = true
                    )

                    // Custom Attachments Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                    ) {
                        // Thumbnail Attachment
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(100.dp)
                                .clip(RoundedCornerShape(AppRadius.md))
                                .background(LocalAppColors.current.surfaceVariant)
                                .border(1.dp, if (customThumbnailUri != null) BrandLight else LocalAppColors.current.border, RoundedCornerShape(AppRadius.md))
                                .clickable { ensureMediaPermission { imagePickerLauncher.launch("image/*") } },
                            contentAlignment = Alignment.Center
                        ) {
                            if (customThumbnailUri != null) {
                                AsyncImage(
                                    model = customThumbnailUri,
                                    contentDescription = "Custom Thumbnail",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = BrandLight)
                                    Text("صورة الغلاف", color = LocalAppColors.current.onSurfaceMuted, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }

                        // Audio Attachment
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(100.dp)
                                .clip(RoundedCornerShape(AppRadius.md))
                                .background(LocalAppColors.current.surfaceVariant)
                                .border(1.dp, if (customAudioUri != null) BrandLight else LocalAppColors.current.border, RoundedCornerShape(AppRadius.md))
                                .clickable { ensureMediaPermission { audioPickerLauncher.launch("audio/*") } },
                            contentAlignment = Alignment.Center
                        ) {
                            if (customAudioUri != null) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Default.LibraryMusic, contentDescription = null, tint = Success)
                                    Text("تم إرفاق الصوت", color = Success, style = MaterialTheme.typography.labelSmall)
                                }
                            } else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Default.Audiotrack, contentDescription = null, tint = BrandLight)
                                    Text("إرفاق صوت/موسيقى", color = LocalAppColors.current.onSurfaceMuted, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    // Product Linking Dropdown
                    var productDropdownExpanded by remember { mutableStateOf(false) }
                    val selectedProduct = sellerProducts.find { it.id == linkedProductId }
                    ExposedDropdownMenuBox(
                        expanded = productDropdownExpanded,
                        onExpandedChange = { productDropdownExpanded = it }
                    ) {
                        OutlinedTextField(
                            value = selectedProduct?.title ?: "بدون منتج (اضغط للاختيار)",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("ربط بمنتج (اختياري)") },
                            leadingIcon = { Icon(Icons.Default.Link, null, tint = BrandLight) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = productDropdownExpanded) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(),
                            shape = RoundedCornerShape(AppRadius.md),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = BrandLight,
                                unfocusedBorderColor = LocalAppColors.current.border,
                                focusedLabelColor = BrandLight,
                                focusedTextColor = LocalAppColors.current.onBackground,
                                unfocusedTextColor = LocalAppColors.current.onBackground,
                                cursorColor = BrandLight,
                                focusedContainerColor = LocalAppColors.current.surface,
                                unfocusedContainerColor = LocalAppColors.current.surface
                            )
                        )
                        ExposedDropdownMenu(
                            expanded = productDropdownExpanded,
                            onDismissRequest = { productDropdownExpanded = false },
                            containerColor = LocalAppColors.current.surfaceHigh
                        ) {
                            DropdownMenuItem(
                                text = { Text("بدون منتج", color = LocalAppColors.current.onBackground) },
                                onClick = { linkedProductId = ""; productDropdownExpanded = false }
                            )
                            sellerProducts.forEach { product ->
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            AsyncImage(
                                                model = product.logoUri.ifBlank { product.imagesUris.split(",").firstOrNull() },
                                                contentDescription = null,
                                                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(LocalAppColors.current.surfaceVariant),
                                                contentScale = ContentScale.Crop
                                            )
                                            Column {
                                                Text(product.title, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                                                Text("${product.price} ${product.currency}", color = BrandLight, fontSize = 11.sp)
                                            }
                                        }
                                    },
                                    onClick = { linkedProductId = product.id; productDropdownExpanded = false }
                                )
                            }
                        }
                    }

                    // ── Publish Button ────────────────────────────
                    AnimatedVisibility(visible = selectedVideoUri != null) {
                        PrimaryButton(
                            text = if (isPublishing) "جاري النشر..." else "نشر الريلز الآن",
                            onClick = {
                                // P0 FIX: shared real publish (Room queue + CDN + server, real progress).
                                launchReelPublish()
                            },
                            isLoading = isPublishing,
                            modifier = Modifier.fillMaxWidth(),
                            icon = Icons.AutoMirrored.Filled.Send
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(AppSpacing.xxxl))
        }
    }

    // Publishing overlay — thin, non-blocking
    if (isPublishing) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(LocalAppColors.current.surface.copy(alpha = 0.9f))
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                CircularProgressIndicator(
                    color = BrandLight,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "جاري النشر...",
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalAppColors.current.onBackground
                )
            }
            // P0 FIX: real upload progress (was hardcoded 0.8f). Compress progress
            // from FFmpeg stats stays separate in VideoPreviewCard.
            val realProgress = reelUploadState?.progress?.coerceIn(0.02f, 1f) ?: 0.05f
            LinearProgressIndicator(
                progress = { realProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = BrandLight,
                trackColor = LocalAppColors.current.border
            )
        }
    }
}

@Composable
private fun VideoPickerCard(onPickVideo: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(280.dp)
            .clickable { onPickVideo() },
        shape = RoundedCornerShape(AppRadius.xl),
        colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface),
        border = CardDefaults.outlinedCardBorder().copy(
            brush = Brush.linearGradient(
                listOf(LocalAppColors.current.borderBright, LocalAppColors.current.border)
            )
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(AppSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Animated gradient box
            Box(
                modifier = Modifier
                    .size(100.dp)
                    .background(
                        Brush.radialGradient(
                            listOf(BrandLight.copy(alpha = 0.3f), Color.Transparent)
                        ),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(LocalAppColors.current.surfaceVariant, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.VideoLibrary,
                        contentDescription = "أيقونة",
                        tint = BrandLight,
                        modifier = Modifier.size(36.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(AppSpacing.xl))

            Text(
                text = "اختر فيديو من هاتفك",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = LocalAppColors.current.onBackground
            )

            Spacer(modifier = Modifier.height(AppSpacing.sm))

            Text(
                text = "صيغ مدعومة: MP4, MOV, AVI\nسيتم ضغط الفيديو تلقائياً",
                style = MaterialTheme.typography.bodySmall,
                color = LocalAppColors.current.onSurfaceMuted,
                textAlign = TextAlign.Center,
                lineHeight = 18.sp
            )

            Spacer(modifier = Modifier.height(AppSpacing.xl))

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(AppRadius.lg))
                    .background(Brush.linearGradient(GradientBrand))
                    .padding(horizontal = AppSpacing.xl, vertical = AppSpacing.md)
            ) {
                Text(
                    text = "استعراض الملفات",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun VideoPreviewCard(
    videoUri: Uri,
    processingStep: Int,
    processingMessage: String,
    compressProgress: Float,
    wasReencoded: Boolean,
    savedPercent: Float,
    selectedThumbnailIndex: Int,
    onThumbnailSelected: (Int) -> Unit,
    onChangeVideo: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AppRadius.xl),
        colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface)
    ) {
        Column {
            // Video thumbnail preview
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .clip(RoundedCornerShape(topStart = AppRadius.xl, topEnd = AppRadius.xl))
            ) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { context ->
                        android.widget.VideoView(context).apply {
                            setVideoURI(videoUri)
                            setOnPreparedListener { mp ->
                                mp.isLooping = true
                                mp.setVolume(0f, 0f) // Mute preview
                                
                                // Center crop scaling
                                val videoRatio = mp.videoWidth.toFloat() / mp.videoHeight.toFloat()
                                val viewRatio = width.toFloat() / height.toFloat()
                                if (videoRatio > viewRatio) {
                                    scaleX = videoRatio / viewRatio
                                    scaleY = 1f
                                } else {
                                    scaleX = 1f
                                    scaleY = viewRatio / videoRatio
                                }
                                start()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    update = { view ->
                        // Root-cause fix: update() runs on EVERY recomposition —
                        // resetting the URI + start() each time made the preview
                        // stutter/restart constantly. Only reset when the URI
                        // actually changed.
                        if (view.tag != videoUri) {
                            view.tag = videoUri
                            view.setVideoURI(videoUri)
                            view.start()
                        }
                    },
                    // Root-cause fix: the looping preview player was never
                    // released when leaving the editor (leaked MediaPlayer).
                    onRelease = { view ->
                        try {
                            view.stopPlayback()
                            view.suspend()
                        } catch (_: Exception) {}
                    }
                )

                // Change video overlay
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(AppSpacing.sm)
                        .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(AppRadius.sm))
                        .clickable { onChangeVideo() }
                        .padding(horizontal = AppSpacing.sm, vertical = 4.dp)
                ) {
                    Text(
                        text = "تغيير",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }

                // Processing overlay
                if (processingStep in 1..2) {
                    // Thin, non-blocking processing indicator on top of the preview
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = AppSpacing.md, vertical = AppSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                color = BrandLight,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = processingMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White
                            )
                        }
                        LinearProgressIndicator(
                            progress = { compressProgress.coerceIn(0.05f, if (processingStep == 1) 0.98f else 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = BrandLight,
                            trackColor = Color.White.copy(alpha = 0.2f)
                        )
                        if (processingStep == 1 && compressProgress > 0f) {
                            Text(
                                text = "جاري الضغط: ${(compressProgress * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.9f)
                            )
                        }
                    }
                }

                // Success badge
                if (processingStep >= 3) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(AppSpacing.sm)
                            .background(Success.copy(alpha = 0.9f), RoundedCornerShape(AppRadius.xs))
                            .padding(horizontal = AppSpacing.sm, vertical = 4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "أيقونة",
                                tint = Color.White,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "جاهز للنشر",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            // Smart compression info (visible after processing)
            AnimatedVisibility(visible = processingStep >= 1) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.md)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                    ) {
                        Icon(
                            imageVector = if (wasReencoded) Icons.Default.Compress else Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = if (wasReencoded) BrandLight else Success,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (wasReencoded)
                                "تم ضبط الجودة تلقائياً: 720p @ 30fps — وفّر ${savedPercent.toInt()}% من الحجم"
                            else
                                "جودة أصلية (≤ 720p @ 30fps) — تم الحفظ بدون ضغط",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (wasReencoded) BrandLight else Success
                        )
                    }
                    Spacer(modifier = Modifier.height(AppSpacing.sm))
                }
            }
        }
    }
}
