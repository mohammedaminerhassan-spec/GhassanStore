package com.ghassanstore.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Publish
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.ghassanstore.app.data.database.ReelEntity
import com.ghassanstore.app.data.media.MediaStorage
import com.ghassanstore.app.data.media.ReelVideoCache
import com.ghassanstore.app.data.media.ReelVideoTranscoder
import com.ghassanstore.app.ui.components.GsTextField
import com.ghassanstore.app.ui.components.PrimaryButton
import com.ghassanstore.app.ui.theme.LocalAppColors
import com.ghassanstore.app.ui.viewmodel.ShopViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Reel editor: pick a video, compress it for real (Media3, 720p when
 * needed), upload it foreground with a true 0-70% compression /
 * 70-100% upload progress, then publish. Falls back to the local
 * outbox (background worker) when offline or when upload fails.
 */
@Composable
fun ReelEditorScreen(
    viewModel: ShopViewModel,
    onPublishSuccess: (reelId: String) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = LocalAppColors.current

    val sessionUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val sellerProductsFlow = remember(sessionUser?.id) {
        viewModel.productsForMerchant(sessionUser?.id.orEmpty())
    }
    val sellerProducts by sellerProductsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val draftVideoUri by viewModel.draftVideoUri.collectAsStateWithLifecycle()
    var selectedVideoUri by remember(draftVideoUri) {
        mutableStateOf(draftVideoUri?.takeIf { it.isNotBlank() }?.let { it.toUri() })
    }
    var probe by remember { mutableStateOf<ReelVideoTranscoder.VideoProbe?>(null) }
    var title by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var hashtags by rememberSaveable { mutableStateOf("") }
    var linkedProductId by rememberSaveable { mutableStateOf("") }
    var customThumbUri by rememberSaveable { mutableStateOf<String?>(null) }

    var publishing by remember { mutableStateOf(false) }
    var publishJob by remember { mutableStateOf<Job?>(null) }
    var stageLabel by remember { mutableStateOf("") }
    var overallProgress by remember { mutableFloatStateOf(0f) }
    var errorText by remember { mutableStateOf<String?>(null) }

    val player = remember(context) { ReelVideoCache.createReelPlayer(context) }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    LaunchedEffect(selectedVideoUri) {
        val uri = selectedVideoUri
        if (uri != null) {
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
        }
    }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            selectedVideoUri = uri
            viewModel.setDraftVideoUri(uri.toString())
            probe = null
            errorText = null
            scope.launch {
                val result = ReelVideoTranscoder.probeVideo(context, uri)
                result.onSuccess { probe = it }
                    .onFailure {
                        errorText = "تعذر قراءة الفيديو: ${it.message}"
                        selectedVideoUri = null
                        viewModel.setDraftVideoUri(null)
                    }
            }
        }
    }
    val thumbPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        customThumbUri = uri?.toString()
    }

    val isProfessional = sessionUser?.isProfessional == true
    val canPublish = selectedVideoUri != null && title.isNotBlank() && !publishing && isProfessional

    fun publish() {
        val uri = selectedVideoUri ?: return
        if (title.isBlank()) {
            Toast.makeText(context, "الرجاء إدخال عنوان للريلز", Toast.LENGTH_SHORT).show()
            return
        }
        if (publishing) return
        val user = sessionUser ?: return
        publishing = true
        errorText = null
        overallProgress = 0f
        val job = scope.launch {
            val reelId = "reel_${UUID.randomUUID()}"
            viewModel.startReelUpload(reelId)
            try {
                // Stage 1: real compression, mapped to 0..70% of the bar.
                stageLabel = "جارٍ ضغط الفيديو…"
                val prep = ReelVideoTranscoder.prepareReelVideo(
                    context = context,
                    inputUri = uri,
                    onProgress = { p ->
                        overallProgress = p * 0.7f
                        viewModel.updateReelUploadProgress(reelId, overallProgress)
                    }
                ).getOrElse { throw it }

                val (persistentVideo, persistentThumb) = withContext(Dispatchers.IO) {
                    val pVideo = MediaStorage.copyUriToPersistent(context, prep.outputUri, "reel_video")
                    val custom = customThumbUri?.let { it.toUri() }
                    val pThumb = if (custom != null) {
                        MediaStorage.copyUriToPersistent(context, custom, "reel_thumb")
                    } else {
                        val small = ReelVideoTranscoder.generateThumbnailSmall(context, prep.outputUri).getOrNull()
                        if (small != null && small.exists() && small.length() > 0) {
                            val persisted = MediaStorage.copyUriToPersistent(context, android.net.Uri.fromFile(small), "reel_thumb")
                            runCatching { small.delete() }
                            persisted.ifBlank { pVideo }
                        } else {
                            pVideo
                        }
                    }
                    pVideo to pThumb
                }

                val finalDescription = listOf(description.ifBlank { title.trim() }, hashtags.trim())
                    .filter { it.isNotBlank() }
                    .joinToString("\n")

                // Stage 2: foreground upload, mapped to 70..100% of the bar.
                stageLabel = "جارٍ رفع الفيديو…"
                val remoteVideo = viewModel.repository.uploadToCdn(
                    localUri = persistentVideo,
                    kind = "reel",
                    onProgress = { p ->
                        overallProgress = 0.7f + p * 0.3f
                        viewModel.updateReelUploadProgress(reelId, overallProgress)
                    }
                )

                var published = false
                if (remoteVideo.isNotBlank()) {
                    stageLabel = "جارٍ إنهاء النشر…"
                    val remoteThumb = viewModel.repository.uploadToCdn(
                        localUri = persistentThumb,
                        kind = "reel"
                    )
                    val (code, body) = viewModel.repository.createReelOnServerDetailed(
                        reelId = reelId,
                        productId = linkedProductId,
                        videoUrl = remoteVideo,
                        description = finalDescription,
                        thumbnailUrl = remoteThumb.ifBlank { remoteVideo },
                        audioUrl = "",
                        moderationFrameUrls = emptyList()
                    )
                    if (code in 200..299 && body != null) {
                        viewModel.repository.insertReel(
                            ReelEntity(
                                id = reelId,
                                productId = linkedProductId,
                                videoUri = body.videoUri.ifBlank { remoteVideo },
                                thumbnailUri = body.thumbnailUri.ifBlank { remoteThumb },
                                audioUri = body.audioUri,
                                description = finalDescription,
                                viewsCount = 0,
                                likesCount = 0,
                                merchantId = user.id,
                                merchantName = user.name,
                                merchantAvatar = user.avatarUri,
                                isVisible = body.isVisible
                            ).resolved()
                        )
                        published = true
                    }
                }

                if (published) {
                    Toast.makeText(context, "تم نشر الريلز", Toast.LENGTH_SHORT).show()
                } else {
                    // Offline / upload failure: keep locally; the outbox worker
                    // (created by insertReel for local videos) retries the upload.
                    viewModel.repository.insertReel(
                        ReelEntity(
                            id = reelId,
                            productId = linkedProductId,
                            videoUri = persistentVideo,
                            thumbnailUri = persistentThumb,
                            audioUri = "",
                            description = finalDescription,
                            viewsCount = 0,
                            likesCount = 0,
                            merchantId = user.id,
                            merchantName = user.name,
                            merchantAvatar = user.avatarUri,
                            isVisible = false
                        )
                    )
                    Toast.makeText(context, "تم الحفظ محلياً — سيُنشر تلقائياً عند توفر الاتصال", Toast.LENGTH_LONG).show()
                }

                overallProgress = 1f
                viewModel.finishReelUpload()
                viewModel.setDraftVideoUri(null)
                delay(300)
                onPublishSuccess(reelId)
            } catch (ce: CancellationException) {
                viewModel.failReelUpload()
                stageLabel = ""
                throw ce
            } catch (e: Throwable) {
                viewModel.failReelUpload()
                errorText = "فشل النشر: ${e.message}"
            } finally {
                publishing = false
            }
        }
        publishJob = job
    }

    Scaffold(
        containerColor = colors.background,
        topBar = {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onCancel) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = colors.onBackground)
                }
                Text(
                    "نشر ريلز",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.onBackground
                )
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (publishing) {
                    LinearProgressIndicator(
                        progress = { overallProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "$stageLabel ${(overallProgress * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceMuted,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { publishJob?.cancel() }) {
                            Text("إلغاء")
                        }
                    }
                }
                if (errorText != null) {
                    Text(
                        errorText.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                PrimaryButton(
                    text = "نشر الريلز",
                    onClick = { publish() },
                    enabled = canPublish,
                    icon = Icons.Filled.Publish,
                    isLoading = publishing,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Preview 9:16
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(9f / 16f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black)
                    .border(1.dp, colors.border, RoundedCornerShape(20.dp))
            ) {
                if (selectedVideoUri != null) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                this.player = player
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Filled.Videocam, contentDescription = null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("لم يتم اختيار فيديو بعد", color = Color.White.copy(alpha = 0.7f))
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = { videoPicker.launch("video/*") },
                    label = { Text(if (selectedVideoUri == null) "اختيار فيديو" else "تغيير الفيديو") },
                    leadingIcon = { Icon(Icons.Filled.Videocam, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    colors = AssistChipDefaults.assistChipColors(containerColor = colors.surfaceVariant)
                )
                AssistChip(
                    onClick = { thumbPicker.launch("image/*") },
                    label = { Text(if (customThumbUri == null) "صورة غلاف" else "تغيير الغلاف") },
                    leadingIcon = { Icon(Icons.Filled.Image, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    colors = AssistChipDefaults.assistChipColors(containerColor = colors.surfaceVariant)
                )
                if (probe != null) {
                    val p = probe!!
                    val dur = "%d:%02d".format(p.durationMs / 60000, (p.durationMs / 1000) % 60)
                    val mb = "%.1f MB".format(p.sizeBytes / (1024.0 * 1024.0))
                    Text(
                        "$dur • $mb • ${p.width}×${p.height}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceMuted,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
            }

            if (!isProfessional && sessionUser != null) {
                Text(
                    "النشر متاح للحسابات التجارية فقط. فعّل الوضع الاحترافي من الإعدادات لنشر الريلز.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }

            GsTextField(
                value = title,
                onValueChange = { title = it },
                label = "عنوان الريلز",
                placeholder = "عنوان قصير واضح",
                leadingIcon = Icons.Filled.Add
            )
            GsTextField(
                value = description,
                onValueChange = { description = it },
                label = "الوصف",
                placeholder = "اكتب وصف الريلز…",
                singleLine = false,
                maxLines = 5
            )
            GsTextField(
                value = hashtags,
                onValueChange = { hashtags = it },
                label = "هاشتاغ (اختياري)",
                placeholder = "#GhassanStore #المغرب"
            )

            Text(
                "منتج مرتبط (اختياري)",
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurfaceMuted
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = linkedProductId.isEmpty(),
                        onClick = { linkedProductId = "" },
                        label = { Text("بدون منتج") }
                    )
                }
                items(sellerProducts, key = { it.id }) { product ->
                    FilterChip(
                        selected = linkedProductId == product.id,
                        onClick = { linkedProductId = product.id },
                        label = { Text(product.title, maxLines = 1) }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
