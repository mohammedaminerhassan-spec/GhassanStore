package com.example.ui.screens
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.res.painterResource
import com.example.ui.components.AppRadius
import com.example.ui.theme.*
import com.example.ui.viewmodel.ShopViewModel
import androidx.compose.ui.graphics.StrokeCap
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
private fun formatCommentTime(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    val diff = System.currentTimeMillis() - timestamp
    return when {
        diff < 60_000 -> "الآن"
        diff < 3_600_000 -> "${diff / 60_000} دقيقة"
        diff < 86_400_000 -> "${diff / 3_600_000} ساعة"
        diff < 604_800_000 -> "${diff / 86_400_000} يوم"
        else -> java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault()).format(java.util.Date(timestamp))
    }
}
private fun formatCount(count: Int): String = when {
    count >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fم", count / 1_000_000.0)
    count >= 1_000 -> String.format(java.util.Locale.US, "%.1fك", count / 1_000.0)
    else -> count.toString()
}
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    viewModel: ShopViewModel,
    modifier: Modifier = Modifier,
    lang: com.example.core.localization.AppLanguage? = null,
    onNavigateToProfile: ((String) -> Unit)? = null,
    onProductClick: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    var retryTrigger by remember { mutableIntStateOf(0) }
    val isReelsOnline by produceState(initialValue = com.example.core.util.ConnectivityUtil.isOnline(context), retryTrigger) {
        val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        value = com.example.core.util.ConnectivityUtil.isOnline(context)
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { value = true }
            override fun onLost(network: android.net.Network) {
                value = com.example.core.util.ConnectivityUtil.isOnline(context)
            }
        }
        try { cm.registerDefaultNetworkCallback(cb) } catch (_: Exception) {}
        awaitDispose { try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {} }
    }
    val fallbackLang by viewModel.appLanguage.collectAsStateWithLifecycle()
    val effectiveLang = lang ?: fallbackLang
    val reels = viewModel.pagedReels.collectAsLazyPagingItems()
    val likedReelIds by viewModel.likedReelIds.collectAsStateWithLifecycle()
    val savedReelIds by viewModel.savedReelIds.collectAsStateWithLifecycle()
    val reelReactions by viewModel.reelReactions.collectAsStateWithLifecycle()
    val reelsLoading by viewModel.reelsLoading.collectAsStateWithLifecycle()
    var showCommentsForReelId by remember { mutableStateOf<String?>(null) }
    var sharePayload by remember { mutableStateOf<com.example.ui.components.SharePayload?>(null) }
    var skeletonTimeout by remember { mutableStateOf(false) }
    LaunchedEffect(reelsLoading, reels.itemCount) {
        if (reelsLoading && reels.itemCount == 0) {
            // Reset first: the flag was only ever set to true, so once the
            // skeleton timed out it never appeared again for the rest of the
            // screen's life.
            skeletonTimeout = false
            kotlinx.coroutines.delay(3000)
            skeletonTimeout = true
        } else {
            skeletonTimeout = false
        }
    }
    // Hoisted to the Box scope: the header shows the position in the feed,
    // which lives outside the `when` branch that owns the pager.
    val reelCount = reels.itemCount
    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { reelCount.coerceAtLeast(1) }
    )
    val activePage by remember(pagerState) { derivedStateOf { pagerState.currentPage } }
    // Infinite scroll for the reels feed: the next page is requested only
    // when the user gets close to the last reel. The app never downloads
    // the whole reels feed at once.
    LaunchedEffect(activePage, reelCount) {
        if (reelCount > 0 && activePage >= reelCount - 3) {
            viewModel.loadMoreReels()
        }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (!isReelsOnline) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 42.dp, start = 12.dp, end = 12.dp)
                    .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(18.dp))
                    .clickable { retryTrigger++ }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.WifiOff, contentDescription = null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(16.dp))
                Text(
                    "غير متصل — يعرض التطبيق المحتوى المحفوظ",
                    color = Color.White,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
        }
        when {
            reels.itemCount == 0 && reelsLoading && !skeletonTimeout -> {
                ReelSkeletonLoader()
            }
            reels.itemCount == 0 -> {
                ReelsEmptyState(onRefresh = { viewModel.refreshReels() })
            }
            else -> {
                val activeReelId = remember(reelCount, activePage) {
                    if (reelCount > 0 && activePage < reelCount) reels.peek(activePage)?.id ?: "" else ""
                }
                // The repository returns a NEW Room Flow on every call, so
                // collecting it directly restarted the query on every
                // recomposition of the pager. The flow is now remembered per
                // reel id.
                val activeCommentsFlow = remember(activeReelId) {
                    viewModel.getCommentsForReel(activeReelId)
                }
                val activeReelComments by activeCommentsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
                val followingIds by viewModel.followingIds.collectAsStateWithLifecycle()
                VerticalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    key = { pageIndex -> reels.peek(pageIndex)?.id ?: pageIndex },
                    beyondViewportPageCount = 1,
                    pageSpacing = 0.dp
                ) { pageIndex ->
                    // The reel list comes from Room and is rewritten by the
                    // server sync (a reel can disappear, become invisible or
                    // be soft deleted). The pager keeps its current page for
                    // one more frame after the list shrank, so indexing
                    // blindly threw IndexOutOfBoundsException and killed the
                    // app - online only, because offline the table never
                    // changes.
                    val reel = reels[pageIndex] ?: return@VerticalPager
                    key(reel.id) {
                        ReelFullScreenItem(
                            reel = reel,
                            isActive = activePage == pageIndex,
                            isLiked = likedReelIds.contains(reel.id),
                            onLikeToggle = { viewModel.toggleReelLike(reel.id, reel.productId) },
                            isSaved = savedReelIds.contains(reel.id),
                            onSaveToggle = { viewModel.toggleSavedReel(reel.id) },
                            lang = effectiveLang,
                            onNavigateToProfile = onNavigateToProfile,
                            viewModel = viewModel,
                            isFollowingMerchant = followingIds.contains(reel.merchantId),
                            onCommentsClick = { reelId -> showCommentsForReelId = reelId },
                            onProductClick = onProductClick,
                            onShareClick = { sharePayload = it },
                            // -1 hides the count on non-active pages instead of
                            // fabricating a "0" that was never measured.
                            commentCount = if (pageIndex == activePage) activeReelComments.size else -1
                        )
                    }
                }
            }
        }
        if (reels.itemCount > 0 && reelsLoading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter),
                color = Brand,
                trackColor = Color.Transparent
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.75f),
                            Color.Transparent
                        ),
                        endY = 220f
                    )
                )
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            // The decorative search icon announced "search" to a screen
            // reader but had no onClick and no search UI behind it: a false
            // affordance. It is replaced by the position in the feed, which
            // is genuinely useful in a vertical pager.
            Text(
                text = if (reelCount > 0) "${(activePage + 1).coerceAtMost(reelCount)} / $reelCount" else "",
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.75f),
                modifier = Modifier.align(Alignment.CenterStart)
            )
            Text(
                text = "ريلز",
                fontWeight = FontWeight.ExtraBold,
                fontSize = 22.sp,
                color = Color.White,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        val uploadState by viewModel.reelUploadState.collectAsStateWithLifecycle()
        var showUploadAlert by remember { mutableStateOf(false) }
        val currentUpload = uploadState
        if (currentUpload != null) {
            val progress = currentUpload.progress
            val hasFailed = currentUpload.hasFailed
            val isDone = currentUpload.isDone
            val statusColor = when {
                hasFailed -> Error
                isDone -> Success
                else -> Success
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
            ) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = statusColor,
                    trackColor = Color.White.copy(alpha = 0.2f),
                    strokeCap = StrokeCap.Round
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 10.dp, end = 16.dp)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.7f))
                    .clickable { showUploadAlert = true },
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxSize().padding(2.dp),
                    color = statusColor,
                    trackColor = Color.White.copy(alpha = 0.2f),
                    strokeWidth = 3.dp
                )
                Icon(
                    imageVector = if (hasFailed) Icons.Default.CloudOff else Icons.Default.CloudUpload,
                    contentDescription = if (hasFailed) "فشل التحميل" else "جارٍ التحميل",
                    tint = if (hasFailed) Error else Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
            if (showUploadAlert) {
                AlertDialog(
                    onDismissRequest = { showUploadAlert = false },
                    icon = {
                        Icon(
                            imageVector = if (hasFailed) Icons.Default.CloudOff else Icons.Default.CloudUpload,
                            contentDescription = null,
                            tint = if (hasFailed) Error else Success,
                            modifier = Modifier.size(36.dp)
                        )
                    },
                    title = {
                        Text(
                            text = if (hasFailed) "فشل نشر الريلز" else if (isDone) "تم النشر بنجاح!" else "جارٍ التحميل والنشر",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = Color.White
                        )
                    },
                    text = {
                        Text(
                            text = if (hasFailed) {
                                "تعذر رفع ملف الفيديو أو استجابة الخادم بخطأ.\nيرجى التأكد من جودة الاتصال وتنسيق الفيديو (MP4 أقصى حد 16MB) والمحاولة مجدداً."
                            } else if (isDone) {
                                "تم اكتمال نشر الريلز بنجاح على غسان ستور! ✓"
                            } else {
                                "يتم الآن معالجة وضغط الريلز ونشره على غسان ستور...\nيرجى عدم إغلاق التطبيق لضمان اكتمال التحميل."
                            },
                            fontSize = 14.sp,
                            color = Color(0xFFD1D5DB),
                            textAlign = TextAlign.Center
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { showUploadAlert = false }) {
                            Text("موافق", color = statusColor, fontWeight = FontWeight.Bold)
                        }
                    },
                    containerColor = Color(0xFF1F2937)
                )
            }
        }
        val commentsReelId = showCommentsForReelId
        if (commentsReelId != null) {
            ReelCommentsSheet(
                reelId = commentsReelId,
                viewModel = viewModel,
                onDismiss = { showCommentsForReelId = null }
            )
        }
        val activeShare = sharePayload
        if (activeShare != null) {
            com.example.ui.components.ShareSheetModal(
                payload = activeShare,
                onDismiss = { sharePayload = null },
                shopViewModel = viewModel
            )
        }
    }
}
@Composable
private fun ReelsEmptyState(onRefresh: (() -> Unit)? = null) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A12)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.padding(40.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(120.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Brand.copy(alpha = 0.35f),
                                Color.Transparent
                            )
                        ),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .background(
                            Brush.linearGradient(listOf(Brand, Color(0xFF4F46E5))),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Videocam,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                        tint = Color.White
                    )
                }
            }
            Text(
                text = "لا توجد ريلز حالياً",
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
            Text(
                text = "اكتشف أحدث العروض والمنتجات بمجرد أن يقوم التجار بنشرها هنا.",
                fontSize = 14.sp,
                color = Color(0xFF9CA3AF),
                textAlign = TextAlign.Center,
                lineHeight = 22.sp
            )
            if (onRefresh != null) {
                Button(
                    onClick = onRefresh,
                    colors = ButtonDefaults.buttonColors(containerColor = Brand),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color.White)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("تحديث الريلز", color = Color.White)
                }
            }
        }
    }
}
@Composable
fun ReelFullScreenItem(
    reel: com.example.data.database.ReelEntity,
    isActive: Boolean,
    isLiked: Boolean,
    onLikeToggle: () -> Unit,
    lang: com.example.core.localization.AppLanguage,
    onNavigateToProfile: ((String) -> Unit)? = null,
    viewModel: ShopViewModel,
    isFollowingMerchant: Boolean = false,
    onCommentsClick: (String) -> Unit,
    onProductClick: ((String) -> Unit)? = null,
    commentCount: Int = 0,
    isSaved: Boolean = false,
    onSaveToggle: () -> Unit = {},
    onShareClick: ((com.example.ui.components.SharePayload) -> Unit)? = null
) {
    val context = LocalContext.current
    // Observe only this reel's linked product by primary key. Do not hold the
    // entire product catalogue in memory just to render one compact product card.
    val associatedProductFlow = remember(reel.productId) {
        viewModel.observeProductById(reel.productId)
    }
    val observedProduct by associatedProductFlow.collectAsStateWithLifecycle(initialValue = null)
    // A stable local snapshot permits Kotlin's smart-cast inside click lambdas.
    val associatedProduct = observedProduct
    val rawPhone = associatedProduct?.merchantPhone ?: com.example.core.common.SupportContact.WHATSAPP_NUMBER
    val merchantPhone = remember(rawPhone) {
        rawPhone.replace("\\s|-|\\+".toRegex(), "").let {
            if (it.startsWith("0")) "212" + it.substring(1)
            else if (!it.startsWith("212") && it.length == 9) "212" + it
            else it
        }
    }
    // VerticalPager recycles composition slots. Key playback state by reel so a
    // paused or failed previous reel cannot poison the next reel in the same slot.
    var isLocalPlaying by remember(reel.id, isActive) { mutableStateOf(isActive) }
    val isPlaying = isActive && isLocalPlaying
    // Keyed by the reel: VerticalPager reuses the composition slot, so an
    // unkeyed remember carried the mute state from one reel to the next.
    var isMuted by remember(reel.id) { mutableStateOf(false) }
    var videoError by remember(reel.id, reel.videoUri) { mutableStateOf(false) }
    var budgetRetry by remember(reel.id) { mutableIntStateOf(0) }
    var waitingForBudget by remember(reel.id) { mutableStateOf(false) }
    // A transient player error must not disable the reel forever: when the
    // reel becomes active again, clear the error so the player is recreated.
    LaunchedEffect(isActive, reel.id) {
        if (isActive) videoError = false
    }
    LaunchedEffect(isActive, reel.id) {
        if (!isActive) return@LaunchedEffect
        kotlinx.coroutines.delay(3000)
        if (!isActive) return@LaunchedEffect
        try { viewModel.reportReelViewOncePerDay(reel.id) } catch (_: Exception) {}
    }
    var exoPlayer by remember { mutableStateOf<androidx.media3.exoplayer.ExoPlayer?>(null) }
    var isPrepared by remember(reel.id, reel.videoUri) { mutableStateOf(false) }
    var currentPosition by remember(reel.id, reel.videoUri) { mutableFloatStateOf(0f) }
    var duration by remember(reel.id, reel.videoUri) { mutableFloatStateOf(1f) }
    var videoAspectRatio by remember(reel.id, reel.videoUri) { mutableFloatStateOf(0f) }
    val hasValidVideo = remember(reel.videoUri) {
        reel.videoUri.isNotBlank() && !reel.videoUri.equals("null", ignoreCase = true)
    }
    // A fatal player error changes videoError, which must dispose the old
    // ExoPlayer and return its global permit immediately.
    DisposableEffect(reel.id, reel.videoUri, budgetRetry, videoError) {
        var player: androidx.media3.exoplayer.ExoPlayer? = null
        var holdsBudget = false
        if (hasValidVideo && !videoError) {
            holdsBudget = com.example.data.media.ReelPlayerBudget.tryAcquire()
            waitingForBudget = !holdsBudget && isActive
        }
        if (hasValidVideo && !videoError && holdsBudget) {
            try {
                val resolvedVideoUrl = com.example.core.util.MediaUtils.resolveMediaUrl(reel.videoUri)
                val cache = com.example.data.media.ExoPlayerCache.shared(context)
                val cacheFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(
                        androidx.media3.datasource.DefaultDataSource.Factory(context)
                    )
                val sourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context)
                    .setDataSourceFactory(cacheFactory)
                // Assign the player before configuration/prepare so the catch
                // block can release native resources if any setup step fails.
                val createdPlayer = androidx.media3.exoplayer.ExoPlayer.Builder(context)
                    .setMediaSourceFactory(sourceFactory)
                    // Reel-tuned buffering: defaults (2.5s/5s) stall constantly
                    // on variable mobile links. 15s min / 60s max with an 8s
                    // rebuffer target keeps playback smooth; target bytes
                    // cap RAM per player (<=3 concurrent via ReelPlayerBudget).
                    .setLoadControl(
                        androidx.media3.exoplayer.DefaultLoadControl.Builder()
                            .setBufferDurationsMs(15_000, 60_000, 2_500, 8_000)
                            .setTargetBufferBytes(16 * 1024 * 1024)
                            .build()
                    )
                    .build()
                player = createdPlayer
                createdPlayer.apply {
                    setMediaItem(androidx.media3.common.MediaItem.fromUri(Uri.parse(resolvedVideoUrl)))
                    repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                    volume = if (isMuted) 0f else 1f
                    addListener(object : androidx.media3.common.Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) {
                            if (state == androidx.media3.common.Player.STATE_READY) isPrepared = true
                        }
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            videoError = true
                        }
                        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                            if (videoSize.width > 0 && videoSize.height > 0) {
                                videoAspectRatio = videoSize.width.toFloat() / videoSize.height.toFloat()
                            }
                        }
                    })
                    prepare()
                    playWhenReady = isActive
                }
            } catch (_: Exception) {
                videoError = true
                // Release a partially configured player as well as its permit.
                try { player?.release() } catch (_: Exception) {}
                player = null
                if (holdsBudget) {
                    try { com.example.data.media.ReelPlayerBudget.release() } catch (_: Exception) {}
                    holdsBudget = false
                }
            }
        }
        exoPlayer = player
        onDispose {
            try { player?.release() } catch (_: Exception) {}
            if (holdsBudget) {
                try { com.example.data.media.ReelPlayerBudget.release() } catch (_: Exception) {}
            }
            if (exoPlayer === player) exoPlayer = null
        }
    }
    // FIX #7: replaced the 30-iteration busy-wait polling loop (delay(80) * 30)
    // with a direct suspending acquire(). The old code:
    //   1. Woke up every 80 ms burning CPU regardless of whether a permit was free.
    //   2. Acquired the permit then IMMEDIATELY released it just to increment
    //      budgetRetry and trigger a DisposableEffect restart — logic inversion.
    //   3. Caused dropped frames on mid-range devices during fast reel scrolling.
    // Now: the coroutine suspends with zero CPU cost until ReelPlayerBudget has a
    // free slot, then releases and lets the DisposableEffect re-run with tryAcquire().
    LaunchedEffect(waitingForBudget, reel.videoUri) {
        if (!waitingForBudget) return@LaunchedEffect
        try {
            // Suspends (no spin-loop) until another reel frees its player slot.
            com.example.data.media.ReelPlayerBudget.acquire()
            // We only needed the signal — the DisposableEffect will tryAcquire() itself.
            com.example.data.media.ReelPlayerBudget.release()
            waitingForBudget = false
            budgetRetry++
        } catch (_: kotlinx.coroutines.CancellationException) {
            // LaunchedEffect cancelled because reel scrolled away — no action needed.
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val latestIsActive by rememberUpdatedState(isActive)
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE || event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                isLocalPlaying = false
                try { exoPlayer?.playWhenReady = false } catch (_: Exception) {}
            } else if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                if (latestIsActive) {
                    isLocalPlaying = true
                    try { exoPlayer?.playWhenReady = true } catch (_: Exception) {}
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    LaunchedEffect(isActive) {
        if (!isActive) {
            try {
                exoPlayer?.playWhenReady = false
            } catch (_: Exception) {}
        } else {
            isLocalPlaying = true
            if (exoPlayer == null && hasValidVideo && !videoError) {
                waitingForBudget = false
                budgetRetry++
            } else {
                try {
                    exoPlayer?.playWhenReady = true
                } catch (_: Exception) {}
            }
        }
    }
    LaunchedEffect(isPlaying, isPrepared, isMuted) {
        try { exoPlayer?.playWhenReady = isPlaying } catch (_: Exception) {}
        try { exoPlayer?.volume = if (isMuted) 0f else 1f } catch (_: Exception) {}
        if (isPlaying && isPrepared) {
            while (true) {
                val mp = exoPlayer
                if (mp == null || !mp.isPlaying) break
                currentPosition = mp.currentPosition.toFloat()
                duration = mp.duration.coerceAtLeast(1L).toFloat()
                kotlinx.coroutines.delay(250)
            }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { isLocalPlaying = !isLocalPlaying }
    ) {
        if (hasValidVideo && !videoError && exoPlayer != null) {
            val player = exoPlayer
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { ctx ->
                        androidx.media3.ui.PlayerView(ctx).apply {
                            this.player = player
                            useController = false
                            resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        }
                    },
                    update = { view -> if (view.player !== player) view.player = player },
                    onRelease = { view -> try { view.player = null } catch (_: Exception) {} },
                    modifier = Modifier.fillMaxSize()
                )
            }
        } else {
            if (waitingForBudget && isActive) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.size(40.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                        strokeWidth = 3.dp
                    )
                }
            } else {
                val posterUri = reel.thumbnailUri.ifBlank { associatedProduct?.logoUri ?: "" }
                if (posterUri.isNotBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(posterUri)
                            .crossfade(true)
                            .size(480, 480)
                            .build(),
                        placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                        error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                        contentDescription = "ريل",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color(0xFF1C1B2E), Color(0xFF0F0E17))
                                )
                            )
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.55f)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.92f))
                    )
                )
        )
        if (!isPlaying && isActive) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "تشغيل",
                        modifier = Modifier.size(44.dp),
                        tint = Color.White
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 60.dp, end = 16.dp)
                .size(36.dp)
                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { isMuted = !isMuted },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = "كتم",
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth(0.75f)
                .align(Alignment.BottomStart)
                .padding(start = 16.dp, bottom = 80.dp, end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onNavigateToProfile?.invoke(reel.merchantId) }
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(associatedProduct?.logoUri?.takeIf { it.isNotBlank() } ?: "")
                        .crossfade(true)
                        .size(128, 128)
                        .build(),
                    placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                    error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                    contentDescription = "الصورة الشخصية",
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, Color.White.copy(alpha = 0.8f), CircleShape),
                    contentScale = ContentScale.Crop
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "@${reel.merchantName.lowercase().replace(" ", "")}",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val isFollowingReel = isFollowingMerchant
                Box(
                    modifier = Modifier
                        .background(if (isFollowingReel) Color.White.copy(alpha = 0.2f) else Color.Transparent, RoundedCornerShape(6.dp))
                        .border(1.5.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(6.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { viewModel.toggleFollow(reel.merchantId) }
                        .padding(horizontal = 14.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (isFollowingReel) "متابَع ✓" else "متابعة",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            val displayText = reel.description.ifBlank { associatedProduct?.title ?: "" }
            if (displayText.isNotBlank() && displayText != associatedProduct?.title) {
                Text(
                    text = displayText,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (associatedProduct != null) {
                Row(
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                        .border(
                            width = 0.5.dp,
                            color = Color.White.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(14.dp)
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            onProductClick?.invoke(associatedProduct.id)
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(associatedProduct.logoUri.takeIf { it.isNotBlank() } ?: "")
                            .crossfade(true)
                            .size(200, 200)
                            .build(),
                        placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                        error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                        contentDescription = "صورة المنتج",
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Crop
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = associatedProduct.title,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${associatedProduct.price} ${associatedProduct.currency}",
                            color = Color(0xFFC5A862),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    Surface(
                        onClick = { onProductClick?.invoke(associatedProduct.id) },
                        shape = RoundedCornerShape(AppRadius.sm),
                        color = Brand,
                        modifier = Modifier
                    ) {
                        Text(
                            text = "تسوق الآن",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Default.MusicNote, null, tint = Color.White, modifier = Modifier.size(11.dp))
                Text(
                    text = "الأغنية الأصلية · ${reel.merchantName}",
                    color = Color.White,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                AudioEqualizerSimulator(isPlaying = isPlaying)
            }
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 14.dp, bottom = 80.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            val likeScale by animateFloatAsState(
                targetValue = if (isLiked) 1.25f else 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow
                ),
                label = "like_scale"
            )
            ReelActionButton(
                icon = if (isLiked) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                tint = if (isLiked) Color(0xFFFF3B5C) else Color.White,
                label = formatCount(reel.likesCount),
                actionLabel = "إعجاب",
                onClick = onLikeToggle,
                scale = likeScale,
                testTag = "reel_like_button"
            )
            ReelActionButton(
                icon = Icons.Outlined.ChatBubbleOutline,
                tint = Color.White,
                label = if (commentCount >= 0) formatCount(commentCount) else "",
                actionLabel = "التعليقات",
                onClick = { onCommentsClick(reel.id) },
                testTag = "reel_comments_button_${reel.id}"
            )
            val saveScale by animateFloatAsState(
                targetValue = if (isSaved) 1.25f else 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow
                ),
                label = "save_scale"
            )
            ReelActionButton(
                icon = if (isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                tint = if (isSaved) Color(0xFFFFD700) else Color.White,
                label = if (isSaved) "محفوظ" else "حفظ",
                actionLabel = if (isSaved) "إزالة من المحفوظات" else "حفظ",
                onClick = onSaveToggle,
                scale = saveScale,
                testTag = "reel_save_button_${reel.id}"
            )
            ReelActionButton(
                icon = Icons.AutoMirrored.Filled.Reply,
                tint = Color.White,
                label = "مشاركة",
                actionLabel = "مشاركة",
                onClick = {
                    val productTitle = associatedProduct?.title ?: reel.description
                    val productPrice = associatedProduct?.price ?: 0.0
                    val productCurrency = associatedProduct?.currency ?: ""
                    val shareUrl = "https://ghassanstore.ma/reel/${reel.id}"
                    val shareText = buildString {
                        append("شاهد هذا الريلز: \"$productTitle\"")
                        if (productPrice > 0) append(" بسعر $productPrice $productCurrency")
                        if (reel.description.isNotBlank()) append("\n${reel.description}")
                        append("\n\n$shareUrl")
                    }
                    val payload = com.example.ui.components.SharePayload(
                        title = productTitle.ifBlank { "ريلز من Ghassanstore" },
                        shareUrl = shareUrl,
                        shareText = shareText,
                        productShare = associatedProduct?.let { p ->
                            com.example.data.websocket.ProductShareDto(
                                id = p.id,
                                title = p.title,
                                price = p.price,
                                currency = p.currency,
                                image = com.example.core.util.MediaUtils.resolveMediaUrl(p.logoUri)
                            )
                        }
                    )
                    if (onShareClick != null) {
                        onShareClick(payload)
                    } else {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, productTitle)
                            putExtra(Intent.EXTRA_TEXT, shareText)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "مشاركة الريلز"))
                    }
                }
            )
        }
        if (isActive) {
            LinearProgressIndicator(
                progress = { if (isPrepared) currentPosition / duration else 0f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .align(Alignment.BottomCenter),
                color = BrandLight,
                trackColor = Color.White.copy(alpha = 0.2f),
                strokeCap = StrokeCap.Round
            )
        }
    }
}
@Composable
private fun ReelActionButton(
    icon: ImageVector,
    tint: Color,
    label: String,
    onClick: () -> Unit,
    scale: Float = 1f,
    testTag: String = "",
    actionLabel: String = label
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .scale(scale)
                .background(Color.Black.copy(alpha = 0.38f), CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick
                )
                .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                // The content description used to be the COUNT, so a screen
                // reader announced "1.2K" for the like button. The action is
                // announced instead and the count stays a separate label.
                contentDescription = actionLabel,
                tint = tint,
                modifier = Modifier.size(26.dp)
            )
        }
        if (label.isNotEmpty()) {
            Text(
                text = label,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                style = androidx.compose.ui.text.TextStyle(
                    shadow = androidx.compose.ui.graphics.Shadow(
                        color = Color.Black.copy(alpha = 0.75f),
                        offset = androidx.compose.ui.geometry.Offset(0f, 2f),
                        blurRadius = 4f
                    )
                )
            )
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ReelCommentsSheet(
    reelId: String,
    viewModel: ShopViewModel,
    onDismiss: () -> Unit
) {
    val commentsFlow = remember(reelId) { viewModel.getCommentsForReel(reelId) }
    val comments by commentsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val sessionUser by viewModel.currentUser.collectAsStateWithLifecycle()
    var commentText by remember { mutableStateOf("") }
    var attachedImageUri by remember { mutableStateOf<Uri?>(null) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ) { uri -> attachedImageUri = uri }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val focusManager = LocalFocusManager.current
    val sheetContext = LocalContext.current
    val commentFocusRequester = remember { FocusRequester() }
    val commentBringIntoView = remember { BringIntoViewRequester() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(reelId) { viewModel.syncCommentsFromServer(reelId) }
    LaunchedEffect(comments.size) {
        if (comments.isNotEmpty()) {
            listState.animateScrollToItem(comments.size - 1)
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LocalAppColors.current.surface,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .background(LocalAppColors.current.border, RoundedCornerShape(2.dp))
            )
        },
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "التعليقات",
                    color = LocalAppColors.current.onSurface,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    modifier = Modifier.align(Alignment.Center)
                )
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "إغلاق",
                    tint = LocalAppColors.current.onSurfaceMuted,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(24.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onDismiss() }
                )
            }
            HorizontalDivider(color = LocalAppColors.current.border, thickness = 0.5.dp)
            if (comments.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ChatBubbleOutline,
                            contentDescription = null,
                            tint = LocalAppColors.current.border,
                            modifier = Modifier.size(52.dp)
                        )
                        Text(
                            text = "لا توجد تعليقات بعد",
                            color = LocalAppColors.current.onSurfaceMuted,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "كن أول من يعلق!",
                            color = LocalAppColors.current.onSurfaceDim,
                            fontSize = 13.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    items(comments, key = { it.id }) { comment ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(comment.merchantAvatar.ifEmpty { "" })
                                    .crossfade(true)
                                    .size(128, 128)
                                    .build(),
                                placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                                error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                                contentDescription = "الصورة الشخصية",
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape),
                                contentScale = ContentScale.Crop
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = comment.merchantName,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp,
                                        color = LocalAppColors.current.onSurface
                                    )
                                    val isMine = comment.merchantId == sessionUser?.id
                                    if (isMine) {
                                        // 48dp touch target (was a bare 14dp icon:
                                        // routinely mis-tapped next to the text).
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null
                                                ) { viewModel.deleteCommentFromReel(comment.id) },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "حذف",
                                                tint = Error.copy(alpha = 0.7f),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = comment.commentText,
                                    fontSize = 14.sp,
                                    color = LocalAppColors.current.onSurface,
                                    lineHeight = 20.sp
                                )
                                if (comment.imageUrl.isNotBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                    AsyncImage(
                                        model = ImageRequest.Builder(LocalContext.current)
                                            .data(com.example.core.util.MediaUtils.resolveMediaUrl(comment.imageUrl))
                                            .crossfade(true)
                                            .size(480, 480)
                                            .build(),
                                        placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                                        error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                                        contentDescription = "صورة التعليق",
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 200.dp)
                                            .clip(RoundedCornerShape(12.dp)),
                                        contentScale = ContentScale.Crop
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                // Real relative time from the entity timestamp.
                                // (Was a hardcoded "قبل لحظات" on every comment,
                                // plus dead إعجاب/رد affordances with no backend.)
                                Text(
                                    text = formatCommentTime(comment.timestamp),
                                    fontSize = 11.sp,
                                    color = LocalAppColors.current.onSurfaceDim
                                )
                            }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.FavoriteBorder,
                                    contentDescription = "إعجاب بالتعليق",
                                    tint = LocalAppColors.current.onSurfaceDim,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = LocalAppColors.current.border, thickness = 0.5.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
            ) {
            if (attachedImageUri != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(LocalAppColors.current.surface)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Box(modifier = Modifier.align(Alignment.Center)) {
                        AsyncImage(
                            model = attachedImageUri,
                            contentDescription = "صورة مرفقة",
                            modifier = Modifier
                                .size(80.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop
                        )
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "إزالة",
                            tint = LocalAppColors.current.onSurface,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(20.dp)
                                .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { attachedImageUri = null }
                                .padding(2.dp)
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LocalAppColors.current.surface)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .navigationBarsPadding(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(sessionUser?.avatarUri?.takeIf { it.isNotBlank() } ?: "")
                        .crossfade(true)
                        .size(128, 128)
                        .build(),
                    placeholder = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                    error = painterResource(id = com.example.R.drawable.ic_image_placeholder),
                    contentDescription = "أنا",
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape),
                    contentScale = ContentScale.Crop
                )
                IconButton(
                    onClick = {
                        launcher.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = if (attachedImageUri != null) Icons.Default.Image else Icons.Outlined.Image,
                        contentDescription = "إرفاق صورة",
                        tint = if (attachedImageUri != null) Brand else LocalAppColors.current.onSurfaceMuted
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(LocalAppColors.current.surfaceVariant, RoundedCornerShape(24.dp))
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = commentText,
                        onValueChange = { newVal -> commentText = newVal },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(commentFocusRequester)
                            .bringIntoViewRequester(commentBringIntoView)
                            .onFocusChanged {
                                if (it.isFocused) {
                                    scope.launch {
                                        kotlinx.coroutines.delay(300)
                                        try { commentBringIntoView.bringIntoView() } catch (_: Exception) {}
                                    }
                                }
                            },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = LocalAppColors.current.onSurface,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Start
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (commentText.trim().isNotEmpty()) {
                                    val online = com.example.core.util.ConnectivityUtil.requireOnline(sheetContext) { _ ->
                                        android.widget.Toast.makeText(sheetContext, "لا يوجد اتصال", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                    if (online) {
                                        val text = commentText.trim()
                                        val img = attachedImageUri
                                        focusManager.clearFocus()
                                        // Clear BEFORE sending: clearing only in
                                        // onComplete let a fast second tap/IME-send
                                        // duplicate the same comment.
                                        commentText = ""
                                        attachedImageUri = null
                                        viewModel.addCommentToReel(reelId, text, img)
                                    }
                                }
                            }
                        ),
                        singleLine = false,
                        maxLines = 4,
                        decorationBox = { innerTextField ->
                            Box {
                                if (commentText.isEmpty()) {
                                    Text(
                                        text = "أضف تعليقاً...",
                                        color = LocalAppColors.current.onSurfaceDim,
                                        fontSize = 14.sp
                                    )
                                }
                                innerTextField()
                            }
                        }
                    )
                }
                if (commentText.trim().isNotEmpty() || attachedImageUri != null) {
                    Text(
                        text = "نشر",
                        color = Brand,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            val text = commentText.trim()
                            val img = attachedImageUri
                            focusManager.clearFocus()
                            commentText = ""
                            attachedImageUri = null
                            viewModel.addCommentToReel(reelId, text, img)
                        }
                    )
                }
            }
            }
        }
    }
}
@Composable
fun AudioEqualizerSimulator(isPlaying: Boolean) {
    if (!isPlaying) {
        Canvas(
            modifier = Modifier
                .width(20.dp)
                .height(12.dp)
        ) {
            val barWidth = size.width / 8f
            val gap = barWidth
            val values = floatArrayOf(0.2f, 0.2f, 0.2f, 0.2f)
            values.forEachIndexed { index, value ->
                val barHeight = size.height * value
                drawRoundRect(
                    color = BrandLight.copy(alpha = 0.5f),
                    topLeft = androidx.compose.ui.geometry.Offset(index * (barWidth + gap), size.height - barHeight),
                    size = androidx.compose.ui.geometry.Size(barWidth, barHeight),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(1f, 1f)
                )
            }
        }
        return
    }
    val transition = rememberInfiniteTransition(label = "eq")
    val scale0 by transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 0.4f,
        animationSpec = infiniteRepeatable(
            animation = tween(350, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar_0"
    )
    val scale1 by transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(450, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar_1"
    )
    val scale2 by transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 0.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(550, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar_2"
    )
    val scale3 by transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 0.8f,
        animationSpec = infiniteRepeatable(
            animation = tween(650, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar_3"
    )
    Canvas(
        modifier = Modifier
            .width(20.dp)
            .height(12.dp)
    ) {
        val barWidth = size.width / 8f
        val gap = barWidth
        val values = floatArrayOf(scale0, scale1, scale2, scale3)
        values.forEachIndexed { index, value ->
            val barHeight = size.height * value
            drawRoundRect(
                color = BrandLight,
                topLeft = androidx.compose.ui.geometry.Offset(index * (barWidth + gap), size.height - barHeight),
                size = androidx.compose.ui.geometry.Size(barWidth, barHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(1f, 1f)
            )
        }
    }
}
@Composable
private fun ReelSkeletonLoader() {
    val shimmerTransition = rememberInfiniteTransition(label = "shimmer")
    val shimmerAlpha by shimmerTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 0.7f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "shimmer_alpha"
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F0F13))
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(bottom = 80.dp, end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            repeat(4) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .background(Color.White.copy(alpha = shimmerAlpha), CircleShape)
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth(0.7f)
                .align(Alignment.BottomStart)
                .padding(start = 16.dp, bottom = 80.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(Color.White.copy(alpha = shimmerAlpha), CircleShape)
                )
                Box(
                    modifier = Modifier
                        .size(width = 120.dp, height = 16.dp)
                        .background(Color.White.copy(alpha = shimmerAlpha), RoundedCornerShape(8.dp))
                )
            }
            Box(
                modifier = Modifier
                    .size(width = 200.dp, height = 18.dp)
                    .background(Color.White.copy(alpha = shimmerAlpha), RoundedCornerShape(8.dp))
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .background(Color.White.copy(alpha = shimmerAlpha * 0.5f), RoundedCornerShape(14.dp))
            )
        }
    }
}
