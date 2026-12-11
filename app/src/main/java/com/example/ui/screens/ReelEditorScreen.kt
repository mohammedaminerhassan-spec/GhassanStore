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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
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
import com.example.data.media.ReelVideoTranscoder
import com.example.data.media.MediaStorage
import com.example.core.util.ConnectivityUtil
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.state.userErrorString
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ReelEditorScreen(
    viewModel: ShopViewModel,
    onPublishSuccess: (reelId: String) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val savedVideoUriString by viewModel.draftVideoUri.collectAsStateWithLifecycle()
    var selectedVideoUri by remember(savedVideoUriString) {
        mutableStateOf(savedVideoUriString?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) })
    }
    var videoFileName by rememberSaveable { mutableStateOf("") }
    var reelTitle by rememberSaveable { mutableStateOf("") }
    var reelDescription by rememberSaveable { mutableStateOf("") }
    var reelHashtags by rememberSaveable { mutableStateOf("") }
    var processingStep by remember { mutableIntStateOf(0) }
    // The publish-moderation verdict is tracked separately from the progress
    // state. The AI "generate a description" action also writes
    // `processingStep`, and it used to be able to turn a REJECTED reel back
    // into "approved" (step 3), which silently bypassed the safety gate.
    var moderationRejected by remember { mutableStateOf(false) }
    var isGeneratingDescription by remember { mutableStateOf(false) }
    var processingMessage by remember { mutableStateOf("") }
    var isPublishing by remember { mutableStateOf(false) }
    // No back-trap: publishing now hands off to the WorkManager outbox
    // (insertReel enqueues ReelUploadWorker), so leaving mid-upload is
    // safe and progress is followed on the tracking screen.
    var aiRejectionReason by remember { mutableStateOf("") }
    var showRejectionDialog by remember { mutableStateOf(false) }
    var compressProgress by remember { mutableFloatStateOf(0f) }
    var wasReencoded by remember { mutableStateOf(false) }
    var savedPercent by remember { mutableFloatStateOf(0f) }
    var probedInfo by remember { mutableStateOf<ReelVideoTranscoder.VideoProbe?>(null) }
    var isCompressing by remember { mutableStateOf(false) }
    var thumbnailUri by remember { mutableStateOf<String?>(null) }
    var selectedThumbnailIndex by remember { mutableIntStateOf(0) }
    var coverFrames by remember { mutableStateOf<List<java.io.File>>(emptyList()) }
    // Saveable URI strings: rotation/process death previously dropped the
    // chosen cover/audio while restoring the video and text.
    var customThumbnailUri by rememberSaveable { mutableStateOf<String?>(null) }
    var customAudioUri by rememberSaveable { mutableStateOf<String?>(null) }
    var linkedProductId by rememberSaveable { mutableStateOf("") }
    val sessionUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val sellerProductsFlow = remember(sessionUser?.id) {
        viewModel.productsForMerchant(sessionUser?.id.orEmpty())
    }
    val sellerProducts by sellerProductsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? -> uri?.let { customThumbnailUri = it.toString() } }
    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? -> uri?.let { customAudioUri = it.toString() } }
    // All pickers here are SAF (ActivityResultContracts.GetContent): they
    // grant per-file access and need no broad media permission, so picker
    // launches call the launchers directly.
    val reelUploadState by viewModel.reelUploadState.collectAsStateWithLifecycle()

    fun runPublishInspection(onAccepted: (() -> Unit)? = null) {
        viewModel.inspectContentForPublish(
            title = reelTitle.ifEmpty { "منتوج مميز" },
            category = sellerProducts.find { it.id == linkedProductId }?.category?.takeIf { it.isNotBlank() } ?: "ترفيه",
            desc = reelDescription
        ) { decision ->
            when (decision) {
                is ShopViewModel.PublishModerationDecision.Accepted -> {
                    // Fill only blank fields: the async verdict used to
                    // clobber whatever the merchant typed while it ran.
                    if (decision.generatedDescription.isNotBlank() && reelDescription.isBlank()) {
                        reelDescription = decision.generatedDescription
                    }
                    if (reelHashtags.isBlank()) {
                        reelHashtags = "#GhassanStore #المغرب #منتجات_مغربية #تسوق_اون_لاين"
                    }
                    moderationRejected = false
                    processingStep = 3
                    processingMessage = "المحتوى مقبول — سيتم الضغط عند النشر"
                    onAccepted?.invoke()
                }
                is ShopViewModel.PublishModerationDecision.Rejected -> {
                    moderationRejected = true
                    processingStep = 4
                    aiRejectionReason = decision.reason
                    showRejectionDialog = true
                    processingMessage = "المحتوى مرفوض"
                }
                ShopViewModel.PublishModerationDecision.OfflineSkipped -> {
                    if (reelHashtags.isBlank()) {
                        reelHashtags = "#GhassanStore #المغرب #منتجات_مغربية #تسوق_اون_لاين"
                    }
                    processingStep = 3
                    processingMessage = "وضع محلي — سيُحفظ الريلز على جهازك"
                    onAccepted?.invoke()
                }
            }
        }
    }

    // Editing title/description after a verdict was issued invalidates it:
    // the publish gate re-inspects before publishing.
    fun invalidateModerationVerdict() {
        if (processingStep == 3 || processingStep == 4) {
            processingStep = 0
            moderationRejected = false
            aiRejectionReason = ""
            processingMessage = "تم تعديل المحتوى — سيتم إعادة الفحص عند النشر"
        }
    }

    fun launchReelPublish() {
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
        val online = ConnectivityUtil.isOnline(context)
        isPublishing = true
        coroutineScope.launch {
            val reelId = "reel_${UUID.randomUUID()}"
            viewModel.startReelUpload(reelId)
            try {
                val user = sessionUser
                val finalDescription = reelDescription.ifBlank { reelTitle }
                val hashtagsSuffix = reelHashtags
                viewModel.updateReelUploadProgress(reelId, 0.05f)
                isCompressing = true
                processingMessage = "جارٍ ضغط الفيديو..."
                var lastProgressEmit = 0L
                val prepareResult = ReelVideoTranscoder.prepareReelVideo(
                    context = context,
                    inputUri = videoUriSnapshot,
                    forceNormalize = false,
                    onProgress = { p ->
                        val now = System.currentTimeMillis()
                        if (now - lastProgressEmit >= 200 || p >= 1f) {
                            lastProgressEmit = now
                            compressProgress = p
                            viewModel.updateReelUploadProgress(reelId, 0.05f + p * 0.4f)
                        }
                    }
                )
                isCompressing = false
                compressProgress = 1f
                if (prepareResult.isFailure) {
                    throw IllegalStateException("فشل ضغط الفيديو: ${prepareResult.exceptionOrNull()?.message}")
                }
                var prep = prepareResult.getOrThrow()
                if (prep.sizeAfter > 8L * 1024L * 1024L) {
                    processingMessage = "الفيديو كبير — ضغط إضافي 480p..."
                    val compactResult = ReelVideoTranscoder.prepareReelVideoCompact(
                        context = context,
                        inputUri = prep.outputUri,
                        onProgress = { p ->
                            compressProgress = p
                            viewModel.updateReelUploadProgress(reelId, 0.40f + p * 0.05f)
                        }
                    )
                    val compact = compactResult.getOrNull()
                    if (compact != null && compact.sizeAfter in 1 until prep.sizeAfter) {
                        runCatching {
                            val old = prep.outputUri
                            if (old.scheme == "file") {
                                val f = old.path?.let { java.io.File(it) }
                                if (f != null && f.exists()) f.delete()
                            }
                        }
                        prep = compact
                        Log.i("ReelEditorScreen", "Tier-2 compact applied: saved ${"%.0f".format(prep.compressionRatio)}%")
                    }
                }
                wasReencoded = prep.wasReencoded
                savedPercent = prep.compressionRatio
                processingMessage = "تم الضغط — جارٍ الحفظ..."
                Log.i("ReelEditorScreen", "Publish compress: ${prep.originalWidth}x${prep.originalHeight} → ${if (prep.sizeAfter > 0 && prep.sizeAfter <= 8L * 1024L * 1024L) "480p/720p" else "720p"}, saved ${"%.0f".format(prep.compressionRatio)}%")
                viewModel.updateReelUploadProgress(reelId, 0.5f)
                val (persistentVideo, persistentThumb, persistentAudio) = withContext(Dispatchers.IO) {
                    val pVideo = MediaStorage.copyUriToPersistent(context, prep.outputUri, "reel_video")
                    val thumbSource = customThumbnailUri?.let { Uri.parse(it) }
                    val pThumb = if (thumbSource != null) {
                        MediaStorage.copyUriToPersistent(context, thumbSource, "reel_thumb")
                    } else {
                        val small = ReelVideoTranscoder.generateThumbnailSmall(context, prep.outputUri).getOrNull()
                        if (small != null && small.exists() && small.length() > 0) {
                            val persisted = MediaStorage.copyUriToPersistent(
                                context, Uri.fromFile(small), "reel_thumb"
                            )
                            runCatching { if (small.exists()) small.delete() }
                            persisted.ifBlank { pVideo }
                        } else {
                            thumbnailUri?.takeIf { it.isNotBlank() && !it.startsWith("content://") } ?: pVideo
                        }
                    }
                    val audioSource = customAudioUri?.let { Uri.parse(it) }
                    val pAudio = if (audioSource != null) {
                        MediaStorage.copyUriToPersistent(context, audioSource, "reel_audio")
                    } else ""
                    Triple(pVideo, pThumb, pAudio)
                }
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
                    merchantAvatar = user?.avatarUri ?: "",
                    isVisible = false
                )
                // Hand off to the WorkManager outbox: insertReel created the
                // ReelOutboxEntity row and enqueued ReelUploadWorker (CDN
                // upload + moderation frames + server create, with retries
                // and a foreground notification). The old inline upload here
                // cancelled the moment the user left the screen, leaving an
                // inserted-but-never-uploaded invisible reel. Progress is
                // followed on ReelTrackingScreen via the upload tracker/outbox.
                // Cross-note (H): the worker currently generates its own
                // thumbnail at 1s and drops the custom cover/audio chosen
                // here — outbox/worker need thumb+audio fields to honor them.
                viewModel.repository.insertReel(newReel)
                com.example.data.sync.SyncManager(context).enqueueReelUpload(reelId, replace = true)
                viewModel.updateReelUploadProgress(reelId, 0.55f)
                viewModel.finishReelUpload()
                viewModel.setDraftVideoUri(null)
                delay(300)
                isPublishing = false
                Toast.makeText(
                    context,
                    if (online) {
                        "تم حفظ الريلز — جاري الرفع في الخلفية، تابع التقدم من شاشة المتابعة"
                    } else {
                        "تم الحفظ محلياً — سيُنشر تلقائياً عند الاتصال"
                    },
                    Toast.LENGTH_LONG
                ).show()
                onPublishSuccess(reelId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Leaving mid-compression cancels the scope: mark the tracker
                // failed (not stuck at spinning progress) and rethrow so
                // cancellation stays cancellation. The draft video URI is
                // still saved, so re-entering the editor can retry the tap.
                try { viewModel.failReelUpload() } catch (_: Exception) {}
                isPublishing = false
                throw e
            } catch (e: Throwable) {
                // Throwable, not Exception: an OutOfMemoryError during
                // frame extraction/compression must surface as a publish
                // failure toast, never kill the process at 100%.
                Log.e("ReelEditorScreen", "Reel publish failed", e)
                viewModel.failReelUpload()
                isPublishing = false
                isCompressing = false
                Toast.makeText(context, userErrorString(e, "فشل النشر، حاول مرة أخرى"), Toast.LENGTH_LONG).show()
            }
        }
    }
    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            selectedVideoUri = it
            viewModel.setDraftVideoUri(it.toString())
            videoFileName = it.lastPathSegment ?: "video.mp4"
            thumbnailUri = it.toString()
            coroutineScope.launch {
                processingStep = 1
                compressProgress = 0f
                processingMessage = "جارٍ تحليل الفيديو..."
                probedInfo = null
                wasReencoded = false
                val probe = ReelVideoTranscoder.probeVideo(context, it)
                if (probe.isFailure) {
                    processingMessage = "تعذر قراءة الفيديو"
                    Toast.makeText(
                        context,
                        "تعذر قراءة الفيديو: ${probe.exceptionOrNull()?.message}",
                        Toast.LENGTH_LONG
                    ).show()
                    processingStep = 0
                    return@launch
                }
                probedInfo = probe.getOrThrow()
                selectedVideoUri = it
                viewModel.setDraftVideoUri(it.toString())
                val thumbResult = ReelVideoTranscoder.generateThumbnail(context, it, 1f)
                thumbnailUri = if (thumbResult.isSuccess) {
                    Uri.fromFile(thumbResult.getOrThrow()).toString()
                } else {
                    it.toString()
                }
                // Cover strip: sample frames across the reel so the merchant
                // can pick the cover instead of the fixed 1s frame.
                val durationSec = probedInfo?.durationMs?.let { ms -> ms / 1000f } ?: 0f
                if (durationSec > 0.5f) {
                    val strip = mutableListOf<java.io.File>()
                    for (fraction in listOf(0.05f, 0.3f, 0.5f, 0.7f, 0.92f)) {
                        val r = ReelVideoTranscoder.generateThumbnailSmall(
                            context, it, (durationSec * fraction).coerceAtLeast(0.1f)
                        )
                        if (r.isSuccess) strip += r.getOrThrow()
                    }
                    coverFrames = strip
                    if (strip.isNotEmpty()) {
                        selectedThumbnailIndex = (strip.size / 2).coerceAtMost(strip.lastIndex)
                    }
                } else {
                    coverFrames = emptyList()
                }
                processingStep = 2
                processingMessage = "جارٍ فحص المحتوى..."
                runPublishInspection()
            }
        }
    }
    val scrollState = rememberScrollState()
    val reelFilledSteps = (if (selectedVideoUri != null) 1 else 0) +
        (if (reelTitle.isNotBlank()) 1 else 0) +
        (if (processingStep >= 3 && !moderationRejected) 1 else 0)
    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            ReelEditorTopBar(
                onBack = {
                    // Safe to leave at any time now: before publish the
                    // draft video persists; after insertReel the WorkManager
                    // outbox owns the upload. No back-trap.
                    onCancel()
                },
                filledSteps = reelFilledSteps,
                processingStep = processingStep
            )
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (isPublishing) {
                    // Local compression progress, inside the Scaffold's
                    // bottom bar where users look (the old strip was
                    // composed outside the Scaffold and landed at TopStart).
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(LocalAppColors.current.surface.copy(alpha = 0.95f))
                            .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                        ) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = processingMessage.ifBlank { "جاري النشر…" },
                                style = MaterialTheme.typography.labelMedium,
                                color = LocalAppColors.current.onBackground
                            )
                        }
                        val realProgress = reelUploadState?.progress?.coerceIn(0.02f, 1f) ?: 0.05f
                        LinearProgressIndicator(
                            progress = { realProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = LocalAppColors.current.border
                        )
                    }
                }
            ReelPublishBar(
                visible = selectedVideoUri != null,
                isLoading = isPublishing,
                onPublish = {
                    if (moderationRejected) {
                        Toast.makeText(context, "المحتوى مرفوض — يرجى تعديل العنوان أو الوصف", Toast.LENGTH_SHORT).show()
                        return@ReelPublishBar
                    }
                    if (isPublishing) return@ReelPublishBar
                    if (processingStep in 1..2) {
                        // Never publish while the verdict is still in flight.
                        Toast.makeText(context, "الفحص لا يزال جارياً — انتظر انتهاءه", Toast.LENGTH_SHORT).show()
                        return@ReelPublishBar
                    }
                    if (processingStep == 0) {
                        // Never inspected (or edited after inspection): inspect
                        // first, then publish automatically on acceptance.
                        processingStep = 2
                        processingMessage = "جارٍ فحص المحتوى..."
                        runPublishInspection(onAccepted = { launchReelPublish() })
                        return@ReelPublishBar
                    }
                    launchReelPublish()
                }
            )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                // No imePadding/navigationBarsPadding here: ReelPublishBar
                // (bottomBar slot) already applies both and `padding`
                // includes its keyboard-raised height (see AddProductScreen).
                .padding(padding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            ReelSectionCard(
                number = "1",
                title = "فيديو الريلز",
                subtitle = "MP4 / MOV — ضغط تلقائي 720p",
                index = 0
            ) {
                val previewUri = selectedVideoUri
                if (previewUri == null) {
                    VideoPickerCard(
                        onPickVideo = { videoPickerLauncher.launch("video/*") }
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.linearGradient(
                                    listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary)
                                ),
                                RoundedCornerShape(22.dp)
                            )
                            .padding(2.dp)
                    ) {
                    VideoPreviewCard(
                    videoUri = previewUri,
                    processingStep = processingStep,
                    processingMessage = processingMessage,
                    compressProgress = compressProgress,
                    isCompressing = isCompressing,
                    wasReencoded = wasReencoded,
                    savedPercent = savedPercent,
                    probedInfo = probedInfo,
                    selectedThumbnailIndex = selectedThumbnailIndex,
                    coverFrames = coverFrames,
                    onThumbnailSelected = { idx ->
                        selectedThumbnailIndex = idx
                        coverFrames.getOrNull(idx)?.let { f -> thumbnailUri = Uri.fromFile(f).toString() }
                    },
                    onChangeVideo = {
                        selectedVideoUri = null
                        viewModel.setDraftVideoUri(null)
                        processingStep = 0
                        processingMessage = ""
                        reelTitle = ""
                        reelDescription = ""
                        reelHashtags = ""
                        linkedProductId = ""
                        customThumbnailUri = null
                        customAudioUri = null
                        thumbnailUri = null
                        probedInfo = null
                        coverFrames = emptyList()
                        selectedThumbnailIndex = 0
                    }
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = selectedVideoUri != null && processingStep >= 1,
                enter = fadeIn() + slideInVertically(initialOffsetY = { it })
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    ReelSectionCard(
                        number = "2",
                        title = "التفاصيل",
                        subtitle = "العنوان والوصف والهاشتاقات",
                        index = 1
                    ) {
                    GsTextField(
                        value = reelTitle,
                        onValueChange = { reelTitle = it; invalidateModerationVerdict() },
                        label = "عنوان الريلز",
                        placeholder = "مثال: أجمل قفطان مغربي لموسم 2026",
                        leadingIcon = Icons.Default.Title
                    )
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
                            if (isGeneratingDescription) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        color = MaterialTheme.colorScheme.primary,
                                        strokeWidth = 2.dp
                                    )
                                    Text(
                                        text = "الذكاء الاصطناعي يكتب...",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                Text(
                                    text = "توليد بالذكاء الاصطناعي",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        if (reelTitle.isBlank()) {
                                            Toast.makeText(context, "اكتب العنوان أولاً", Toast.LENGTH_SHORT).show()
                                            return@clickable
                                        }
                                        coroutineScope.launch {
                                            isGeneratingDescription = true
                                            viewModel.inspectAndGenerateAd(
                                                title = reelTitle,
                                                category = "منتجات",
                                                desc = reelDescription
                                            ) { isSafe, reason, description ->
                                                if (isSafe && description.isNotBlank()) {
                                                    reelDescription = description
                                                    // AI-written text is new un-inspected
                                                    // content: invalidate any prior verdict
                                                    // so publish re-inspects it (step 0 path).
                                                    invalidateModerationVerdict()
                                                } else if (!isSafe) {
                                                    Toast.makeText(context, "تعذر التوليد: $reason", Toast.LENGTH_SHORT).show()
                                                }
                                                // This callback is a text
                                                // generator, not the publish
                                                // moderation. It must never
                                                // change the moderation
                                                // verdict.
                                                isGeneratingDescription = false
                                            }
                                        }
                                    }
                                )
                            }
                        }
                        OutlinedTextField(
                            value = reelDescription,
                            onValueChange = { reelDescription = it; invalidateModerationVerdict() },
                            placeholder = { Text("اكتب وصفاً جذاباً للريلز...", color = LocalAppColors.current.onSurfaceMuted) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp)
                                .bringIntoViewRequester(bringIntoViewRequester)
                                .onFocusEvent { if (it.isFocused) coroutineScope.launch { try { bringIntoViewRequester.bringIntoView() } catch (_: Exception) {} } },
                            shape = RoundedCornerShape(AppRadius.md),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = LocalAppColors.current.border,
                                focusedTextColor = LocalAppColors.current.onBackground,
                                unfocusedTextColor = LocalAppColors.current.onBackground,
                                cursorColor = MaterialTheme.colorScheme.primary,
                                focusedContainerColor = LocalAppColors.current.surface,
                                unfocusedContainerColor = LocalAppColors.current.surface
                            ),
                            maxLines = 6
                        )
                    }
                    GsTextField(
                        value = reelHashtags,
                        onValueChange = { reelHashtags = it },
                        label = "الهاشتاقات",
                        placeholder = "#GhassanStore #المغرب",
                        leadingIcon = Icons.Default.Tag
                    )
                    }
                    ReelSectionCard(
                        number = "3",
                        title = "الغلاف والربط",
                        subtitle = "صورة الغلاف والصوت والمنتج (اختياري)",
                        index = 2
                    ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(100.dp)
                                .clip(RoundedCornerShape(AppRadius.md))
                                .background(LocalAppColors.current.surfaceVariant)
                                .border(1.dp, if (customThumbnailUri != null) MaterialTheme.colorScheme.primary else LocalAppColors.current.border, RoundedCornerShape(AppRadius.md))
                                .clickable { imagePickerLauncher.launch("image/*") },
                            contentAlignment = Alignment.Center
                        ) {
                            if (customThumbnailUri != null) {
                                AsyncImage(
                                    model = customThumbnailUri,
                                    contentDescription = "صورة مصغّرة مخصّصة",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Text("صورة الغلاف", color = LocalAppColors.current.onSurfaceMuted, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(100.dp)
                                .clip(RoundedCornerShape(AppRadius.md))
                                .background(LocalAppColors.current.surfaceVariant)
                                .border(1.dp, if (customAudioUri != null) MaterialTheme.colorScheme.primary else LocalAppColors.current.border, RoundedCornerShape(AppRadius.md))
                                .clickable { audioPickerLauncher.launch("audio/*") },
                            contentAlignment = Alignment.Center
                        ) {
                            if (customAudioUri != null) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Default.LibraryMusic, contentDescription = null, tint = LocalAppColors.current.success)
                                    Text("تم إرفاق الصوت", color = LocalAppColors.current.success, style = MaterialTheme.typography.labelSmall)
                                }
                            } else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Default.Audiotrack, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Text("إرفاق صوت/موسيقى", color = LocalAppColors.current.onSurfaceMuted, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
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
                            leadingIcon = { Icon(Icons.Default.Link, null, tint = MaterialTheme.colorScheme.primary) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = productDropdownExpanded) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
                            shape = RoundedCornerShape(AppRadius.md),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = LocalAppColors.current.border,
                                focusedLabelColor = MaterialTheme.colorScheme.primary,
                                focusedTextColor = LocalAppColors.current.onBackground,
                                unfocusedTextColor = LocalAppColors.current.onBackground,
                                cursorColor = MaterialTheme.colorScheme.primary,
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
                                                Text(formatPrice(product.price, product.currency), color = MaterialTheme.colorScheme.primary, fontSize = 11.sp)
                                            }
                                        }
                                    },
                                    onClick = { linkedProductId = product.id; productDropdownExpanded = false }
                                )
                            }
                        }
                    }
                    }
                }
            }
            Spacer(modifier = Modifier.height(96.dp))
        }
    }
    if (showRejectionDialog) {
        AlertDialog(
            onDismissRequest = { showRejectionDialog = false },
            icon = {
                Icon(
                    Icons.Default.Block,
                    contentDescription = "تم رفض المحتوى",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    "تم رفض المحتوى",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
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
                        color = LocalAppColors.current.warning
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showRejectionDialog = false
                    // The user is editing the content, so the previous
                    // verdict no longer applies and the reel has to be
                    // re-checked.
                    moderationRejected = false
                    processingStep = 1
                    processingMessage = ""
                }) {
                    Text("تعديل وإعادة المحاولة", color = MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showRejectionDialog = false
                    try {
                        val uri = selectedVideoUri
                        if (uri != null) {
                            when (uri.scheme) {
                                "file" -> try { uri.path?.let { java.io.File(it).delete() } } catch (_: Exception) {}
                                "content" -> try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
                            }
                        }
                    } catch (_: Exception) {}
                    try { viewModel.setDraftVideoUri(null) } catch (_: Exception) {}
                    selectedVideoUri = null
                    thumbnailUri = null
                    reelTitle = ""
                    reelDescription = ""
                    aiRejectionReason = ""
                    moderationRejected = false
                    processingStep = 0
                    processingMessage = ""
                    onCancel()
                }) {
                    Text("حذف الفيديو والرجوع", color = MaterialTheme.colorScheme.error)
                }
            }
        )
    }
}
@Composable
private fun ReelEditorTopBar(onBack: () -> Unit, filledSteps: Int, processingStep: Int) {
    val steps = filledSteps.coerceIn(0, 3)
    val colors = LocalAppColors.current
    val statusText = when (processingStep) {
        1 -> "الذكاء الاصطناعي يجهز الفيديو..."
        2 -> "الذكاء الاصطناعي يفحص المحتوى..."
        3 -> "تمت الموافقة — جاهز للنشر"
        4 -> "المحتوى مرفوض — عدّل وحاول مجدداً"
        else -> "صوّر • حرّر • انشر بجودة عالية"
    }
    Surface(
        color = colors.surface,
        shadowElevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .background(colors.surfaceVariant, CircleShape)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        "رجوع",
                        tint = colors.onSurface
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "استوديو الريلز",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = colors.onSurface
                    )
                    Text(
                        statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (processingStep == 3) colors.success else colors.onSurfaceMuted,
                        maxLines = 1
                    )
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Brand.copy(alpha = 0.14f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.MovieCreation,
                            null,
                            tint = BrandLight,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            "$steps/3",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = BrandLight
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                repeat(3) { i ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (i < steps) Brush.horizontalGradient(listOf(Brand, BrandLight))
                                else Brush.horizontalGradient(listOf(colors.surfaceVariant, colors.surfaceVariant))
                            )
                    )
                }
            }
        }
    }
}
@Composable
private fun ReelPublishBar(visible: Boolean, isLoading: Boolean, onPublish: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
        exit = fadeOut() + slideOutVertically(targetOffsetY = { it })
    ) {
        Surface(
            color = LocalAppColors.current.background.copy(alpha = 0.96f),
            tonalElevation = 8.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Button(
                onClick = onPublish,
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .height(56.dp),
                shape = MaterialTheme.shapes.medium,
                enabled = !isLoading
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(22.dp)
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            "نشر الريلز",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }
    }
}
@Composable
private fun ReelSectionCard(
    number: String,
    title: String,
    subtitle: String,
    index: Int = 0,
    content: @Composable ColumnScope.() -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(index * 130L); visible = true }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(400)) + slideInVertically(tween(400)) { it / 4 }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(LocalAppColors.current.surface)
                .border(1.dp, LocalAppColors.current.border.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier.size(30.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(number, color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium)
                }
                Column {
                    Text(title, color = LocalAppColors.current.onBackground, fontWeight = FontWeight.Black, fontSize = 16.sp)
                    Text(subtitle, color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp)
                }
            }
            HorizontalDivider(color = LocalAppColors.current.border.copy(alpha = 0.5f), thickness = 0.5.dp)
            content()
        }
    }
}
@Composable
private fun VideoPickerCard(onPickVideo: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(270.dp)
            .clickable { onPickVideo() },
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF100E1B)),
        border = androidx.compose.foundation.BorderStroke(1.dp, BrandLight.copy(alpha = 0.35f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF1A1430), Color(0xFF0C0B12))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.padding(AppSpacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .background(Brush.linearGradient(listOf(Brand, BrandLight)), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.VideoLibrary,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(38.dp)
                    )
                }
                Spacer(modifier = Modifier.height(18.dp))
                Text(
                    text = "اختر فيديو الريلز",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "9:16 • MP4 / MOV • ضغط ذكي تلقائي 720p",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF9CA3AF),
                    textAlign = TextAlign.Center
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
    isCompressing: Boolean,
    wasReencoded: Boolean,
    savedPercent: Float,
    probedInfo: ReelVideoTranscoder.VideoProbe?,
    selectedThumbnailIndex: Int,
    onThumbnailSelected: (Int) -> Unit,
    onChangeVideo: () -> Unit,
    coverFrames: List<java.io.File> = emptyList()
) {
    // Pause the muted preview loop when it scrolls off-screen or the app
    // backgrounds — previously it decoded forever while editing below.
    var previewView by remember { mutableStateOf<android.widget.VideoView?>(null) }
    var previewVisible by remember { mutableStateOf(true) }
    val previewLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val windowInfo = androidx.compose.ui.platform.LocalWindowInfo.current
    DisposableEffect(previewLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
                runCatching { previewView?.pause() }
            } else if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && previewVisible) {
                runCatching { if (previewView?.isPlaying == false) previewView?.start() }
            }
        }
        previewLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { previewLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(previewVisible) {
        val view = previewView ?: return@LaunchedEffect
        runCatching {
            if (previewVisible) {
                if (!view.isPlaying) view.start()
            } else {
                view.pause()
            }
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AppRadius.xl),
        colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp)
                    .clip(RoundedCornerShape(topStart = AppRadius.xl, topEnd = AppRadius.xl))
                    .onGloballyPositioned { coordinates ->
                        // Visible while any part intersects the window bounds.
                        val rect = coordinates.boundsInWindow()
                        previewVisible = rect.bottom > 0f &&
                            rect.top < windowInfo.containerSize.height.toFloat()
                    }
            ) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { context ->
                        android.widget.VideoView(context).apply {
                            previewView = this
                            setVideoURI(videoUri)
                            setOnPreparedListener { mp ->
                                // No manual scale stretch: the old scaleX/scaleY
                                // math center-cropped 9:16 reels into the wide
                                // box, cutting off the subject. VideoView's
                                // default FIT_CENTER keeps the full frame.
                                mp.isLooping = true
                                mp.setVolume(0f, 0f)
                                if (previewVisible) start()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    update = { view ->
                        if (view.tag != videoUri) {
                            view.tag = videoUri
                            view.setVideoURI(videoUri)
                            view.start()
                        }
                    },
                    onRelease = { view ->
                        try {
                            view.stopPlayback()
                            view.suspend()
                        } catch (_: Exception) {}
                    }
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(AppSpacing.sm)
                        .heightIn(min = 48.dp)
                        .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(AppRadius.sm))
                        .clickable { onChangeVideo() }
                        .padding(horizontal = AppSpacing.sm, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "تغيير",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
                if (processingStep in 1..2) {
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
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = processingMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White
                            )
                        }
                        if (processingStep == 1 && !isCompressing) {
                            // Probe/analysis phase: indeterminate — a coerced
                            // determinate % here was fake progress.
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = Color.White.copy(alpha = 0.2f)
                            )
                        } else {
                            LinearProgressIndicator(
                                progress = { compressProgress.coerceIn(0.05f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = Color.White.copy(alpha = 0.2f)
                            )
                        }
                        if (isCompressing && compressProgress > 0f) {
                            Text(
                                text = "جاري الضغط: ${(compressProgress * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.9f)
                            )
                        }
                    }
                }
                if (processingStep >= 3) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(AppSpacing.sm)
                            .background(LocalAppColors.current.success.copy(alpha = 0.9f), RoundedCornerShape(AppRadius.xs))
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
                            imageVector = when {
                                wasReencoded -> Icons.Default.Compress
                                probedInfo != null -> Icons.Default.HourglassEmpty
                                else -> Icons.Default.CheckCircle
                            },
                            contentDescription = null,
                            tint = if (wasReencoded || probedInfo != null) MaterialTheme.colorScheme.primary else LocalAppColors.current.success,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (wasReencoded)
                                "تم الضغط عند النشر: 720p — وفّر ${savedPercent.toInt()}% من الحجم"
                            else {
                                val probe = probedInfo
                                if (probe != null) "بانتظار الضغط عند النشر (${probe.width}x${probe.height})"
                                else "اختر فيديو لعرض التفاصيل"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (wasReencoded || probedInfo != null) MaterialTheme.colorScheme.primary else LocalAppColors.current.success
                        )
                    }
                    probedInfo?.let { probe ->
                        if (probe.height > 0) {
                            val ratio = probe.width.toFloat() / probe.height.toFloat()
                            if (ratio < 0.45f || ratio > 0.65f) {
                                Text(
                                    text = "تنبيه: هذا الفيديو ليس بنسبة 9:16 — سيظهر بأشرطة أو يُقصّ عند النشر. للنتائج الأفضل صوّر عمودياً.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        if (probe.sizeBytes > 0) {
                            val sizeMb = probe.sizeBytes / (1024.0 * 1024.0)
                            Text(
                                text = "الحجم الحالي: %.1f MB — سيتم ضغطه إلى 720p عند النشر".format(java.util.Locale.US, sizeMb),
                                style = MaterialTheme.typography.labelSmall,
                                color = LocalAppColors.current.onSurfaceMuted
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(AppSpacing.sm))
                }
            }
            if (coverFrames.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                ) {
                    Text(
                        text = "غلاف الريلز",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = LocalAppColors.current.onBackground
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        coverFrames.forEachIndexed { idx, file ->
                            Box(
                                modifier = Modifier
                                    .padding(2.dp)
                                    .background(
                                        if (idx == selectedThumbnailIndex) MaterialTheme.colorScheme.primary
                                        else Color.Transparent,
                                        RoundedCornerShape(AppRadius.sm)
                                    )
                                    .padding(2.dp)
                                    .clip(RoundedCornerShape(AppRadius.sm))
                                    .clickable { onThumbnailSelected(idx) }
                            ) {
                                AsyncImage(
                                    model = file,
                                    contentDescription = "غلاف الريلز رقم ${idx + 1}",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.width(54.dp).height(96.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
