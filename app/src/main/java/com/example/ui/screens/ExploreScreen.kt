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
import androidx.compose.ui.draw.alpha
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
import androidx.compose.ui.res.painterResource
import com.example.ui.components.AppRadius
import com.example.ui.components.formatPrice
import com.example.ui.components.shimmerEffect
import com.example.ui.theme.*
import com.example.ui.viewmodel.ShopViewModel
import androidx.compose.ui.graphics.StrokeCap
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.LoadState
import androidx.compose.runtime.saveable.rememberSaveable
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
    authViewModel: com.example.ui.viewmodel.AuthViewModel,
    modifier: Modifier = Modifier,
    lang: com.example.core.localization.AppLanguage? = null,
    onNavigateToProfile: ((String) -> Unit)? = null,
    onProductClick: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val isOfflineState = com.example.ui.components.rememberIsOffline()
    val isReelsOnline = !isOfflineState.value
    // Language single source: AuthViewModel (ShopViewModel's duplicate flow
    // was deleted).
    val fallbackLang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val effectiveLang = lang ?: fallbackLang
    val reels = viewModel.pagedReels.collectAsLazyPagingItems()
    val sharedReelPlayer = rememberSharedReelPlayer()
    val likedReelIds by viewModel.likedReelIds.collectAsStateWithLifecycle()
    val savedReelIds by viewModel.savedReelIds.collectAsStateWithLifecycle()
    val reelReactions by viewModel.reelReactions.collectAsStateWithLifecycle()
    val reelsLoading by viewModel.reelsLoading.collectAsStateWithLifecycle()
    var showCommentsForReelId by remember { mutableStateOf<String?>(null) }
    var sharePayload by remember { mutableStateOf<com.example.ui.components.SharePayload?>(null) }
    // Skeleton/empty/error are driven by the paging LoadState below — no
    // timer-based flipping from loading to "empty" while still loading.
    // Hoisted to the Box scope: the header shows the position in the feed,
    // which lives outside the `when` branch that owns the pager.
    val reelCount = reels.itemCount
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(initialPage = 0) {
        reelCount.coerceAtLeast(1)
    }
    val activePage by remember(pagerState) { derivedStateOf { pagerState.currentPage } }
    // Infinite scroll for the reels feed: the next page is requested only
    // when the user gets close to the last reel. The app never downloads
    // the whole reels feed at once.
    LaunchedEffect(activePage, reelCount) {
        if (reelCount > 0 && activePage >= reelCount - 8) {
            viewModel.loadMoreReels()
        }
    }
    // Instagram-style preload: warm the shared disk cache with the first
    // bytes of the NEXT reel's video (metadata via paging prefetch above,
    // poster via beyondViewportPageCount below). Reading through the same
    // CacheDataSource factory the player uses stores the initial spans, so
    // swiping to that reel starts from cache instead of cold buffering.
    // Bounded: one reel, first 2 MB, IO thread, failures are silent.
    LaunchedEffect(activePage, reelCount) {
        val nextReel = runCatching { reels.peek(activePage + 1) }.getOrNull()
            ?: return@LaunchedEffect
        val videoUrl = com.example.core.util.MediaUtils.resolveMediaUrl(nextReel.videoUri)
        if (videoUrl.isBlank() || !videoUrl.startsWith("http")) return@LaunchedEffect
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val cache = com.example.data.media.ExoPlayerCache.shared(context)
                val ds = androidx.media3.datasource.cache.CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(
                        androidx.media3.datasource.DefaultDataSource.Factory(context)
                    )
                    .createDataSource()
                try {
                    val spec = androidx.media3.datasource.DataSpec.Builder()
                        .setUri(Uri.parse(videoUrl))
                        .setLength(2L * 1024 * 1024)
                        .build()
                    ds.open(spec)
                    val buf = ByteArray(64 * 1024)
                    while (ds.read(buf, 0, buf.size) > 0) {
                        // Discard: reading through CacheDataSource populates spans.
                    }
                } finally {
                    try { ds.close() } catch (_: Exception) {}
                }
            }
        } catch (_: kotlinx.coroutines.CancellationException) {
            throw kotlinx.coroutines.CancellationException()
        } catch (_: Exception) {
            // Preload is best-effort: poster + normal buffering cover misses.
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
            reels.itemCount == 0 && (reels.loadState.refresh is LoadState.Loading || reelsLoading) -> {
                ReelSkeletonLoader()
            }
            reels.itemCount == 0 && reels.loadState.refresh is LoadState.Error -> {
                ReelsErrorState(
                    onRetry = { reels.retry() },
                    onRefresh = { viewModel.refreshReels() }
                )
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
                    beyondViewportPageCount = 2,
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
                            commentCount = if (pageIndex == activePage) activeReelComments.size else -1,
                            sharedPlayer = sharedReelPlayer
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
        val currentUpload = uploadState
        // Slim inline banner replaces the modal dialog that used to cover
        // the video; badge tap toggles it per upload id.
        var uploadBannerDismissed by remember(currentUpload?.reelId) { mutableStateOf(false) }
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
                    .clickable { uploadBannerDismissed = !uploadBannerDismissed },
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
            if (!uploadBannerDismissed) {
                // Slim banner (not a dialog over the video): status + progress
                // + dismiss, pinned under the header.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(top = 58.dp, start = 16.dp, end = 16.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1F2937))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = if (hasFailed) Icons.Default.CloudOff else Icons.Default.CloudUpload,
                            contentDescription = null,
                            tint = if (hasFailed) Error else Success,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = when {
                                hasFailed -> "فشل نشر الريلز — تحقق من الاتصال وحاول مجدداً"
                                isDone -> "تم نشر الريلز بنجاح ✓"
                                else -> "جارٍ رفع الريلز… ${(progress * 100).toInt()}%"
                            },
                            fontSize = 12.sp,
                            color = Color.White,
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                        IconButton(
                            onClick = { uploadBannerDismissed = true },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = statusColor,
                        trackColor = Color.White.copy(alpha = 0.2f),
                        strokeCap = StrokeCap.Round
                    )
                }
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
private fun ReelsErrorState(onRetry: () -> Unit, onRefresh: (() -> Unit)? = null) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A12)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(40.dp)
        ) {
            Icon(
                imageVector = Icons.Default.WifiOff,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = Color.White.copy(alpha = 0.8f)
            )
            Text(
                text = "تعذر تحميل الريلز",
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
            Text(
                text = "تحقق من الاتصال ثم حاول مرة أخرى.",
                fontSize = 14.sp,
                color = Color(0xFF9CA3AF),
                textAlign = TextAlign.Center
            )
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(containerColor = Brand),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color.White)
                Spacer(modifier = Modifier.width(8.dp))
                Text("إعادة المحاولة", color = Color.White)
            }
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
/**
 * The ONE reel player for a feed/detail surface (H3). Created once, rebound
 * to the settled page's media item by the active item only; released on
 * dispose. Small buffers (2.5s/10s, 8MB) — the previous per-page players
 * each buffered 15–60s / 16MB with up to 3 decoders alive.
 */
@Composable
fun rememberSharedReelPlayer(): androidx.media3.exoplayer.ExoPlayer {
    val context = LocalContext.current
    val player = remember {
        val cache = com.example.data.media.ExoPlayerCache.shared(context)
        val cacheFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(
                androidx.media3.datasource.DefaultDataSource.Factory(context)
            )
        val sourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context)
            .setDataSourceFactory(cacheFactory)
        androidx.media3.exoplayer.ExoPlayer.Builder(context)
            .setMediaSourceFactory(sourceFactory)
            .setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    // minBufferMs must be >= bufferForPlaybackAfterRebufferMs
                    // (the previous 2_500 < 5_000 threw IllegalArgumentException
                    // and crashed the app on entering Reels/Explore).
                    .setBufferDurationsMs(5_000, 15_000, 2_500, 2_500)
                    .setTargetBufferBytes(8 * 1024 * 1024)
                    .build()
            )
            .build()
    }
    DisposableEffect(player) {
        onDispose {
            try { player.release() } catch (_: Exception) {}
        }
    }
    return player
}

/** Leaf progress bar: the 250ms polling state is read only inside here (H4). */
@Composable
private fun ReelProgressBar(
    player: androidx.media3.exoplayer.ExoPlayer?,
    isPrepared: Boolean,
    isPlaying: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var position by remember(player) { mutableFloatStateOf(0f) }
    var duration by remember(player) { mutableFloatStateOf(1f) }
    // Key includes isPlaying: the old loop broke on pause and never restarted
    // (effect key lacked it), freezing the bar after the first pause/resume.
    LaunchedEffect(player, isPrepared, isPlaying) {
        val mp = player ?: return@LaunchedEffect
        if (!isPrepared || !isPlaying) return@LaunchedEffect
        while (true) {
            if (!mp.isPlaying) break
            position = mp.currentPosition.toFloat()
            duration = mp.duration.coerceAtLeast(1L).toFloat()
            kotlinx.coroutines.delay(250)
        }
    }
    LinearProgressIndicator(
        progress = { if (isPrepared && duration > 0f) (position / duration).coerceIn(0f, 1f) else 0f },
        modifier = modifier,
        color = BrandLight,
        trackColor = Color.White.copy(alpha = 0.2f),
        strokeCap = StrokeCap.Round
    )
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
    onShareClick: ((com.example.ui.components.SharePayload) -> Unit)? = null,
    sharedPlayer: androidx.media3.exoplayer.ExoPlayer? = null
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
    var isPrepared by remember(reel.id, reel.videoUri) { mutableStateOf(false) }
    val hasValidVideo = remember(reel.videoUri) {
        reel.videoUri.isNotBlank() && !reel.videoUri.equals("null", ignoreCase = true)
    }
    // Single shared player (H3): only the ACTIVE page binds it; neighbors
    // render their poster and never create a player, buffer, or decoder.
    DisposableEffect(sharedPlayer, reel.id, reel.videoUri, isActive, videoError) {
        val player = sharedPlayer
        var listener: androidx.media3.common.Player.Listener? = null
        if (player != null && isActive && hasValidVideo && !videoError) {
            try {
                if (player.currentMediaItem?.mediaId != reel.id) {
                    val resolvedVideoUrl = com.example.core.util.MediaUtils.resolveMediaUrl(reel.videoUri)
                    player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                    player.setMediaItem(
                        androidx.media3.common.MediaItem.Builder()
                            .setUri(Uri.parse(resolvedVideoUrl))
                            .setMediaId(reel.id)
                            .build()
                    )
                    player.prepare()
                }
                player.volume = if (isMuted) 0f else 1f
                val l = object : androidx.media3.common.Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == androidx.media3.common.Player.STATE_READY) isPrepared = true
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        videoError = true
                    }
                }
                listener = l
                player.addListener(l)
                player.playWhenReady = isLocalPlaying
            } catch (_: Exception) {
                videoError = true
            }
        }
        onDispose {
            listener?.let { try { player?.removeListener(it) } catch (_: Exception) {} }
            if (isActive) {
                try { player?.playWhenReady = false } catch (_: Exception) {}
            }
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val latestIsActive by rememberUpdatedState(isActive)
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE || event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                isLocalPlaying = false
                try { sharedPlayer?.playWhenReady = false } catch (_: Exception) {}
            } else if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                if (latestIsActive) {
                    isLocalPlaying = true
                    try { sharedPlayer?.playWhenReady = true } catch (_: Exception) {}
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
            try { sharedPlayer?.playWhenReady = false } catch (_: Exception) {}
        } else {
            isLocalPlaying = true
        }
    }
    // Play/pause + volume sync only — progress polling lives in the leaf
    // ReelProgressBar so this item does not recompose 4x/s (H4).
    LaunchedEffect(isPlaying, sharedPlayer) {
        try { sharedPlayer?.playWhenReady = isPlaying } catch (_: Exception) {}
    }
    LaunchedEffect(isMuted, sharedPlayer) {
        try { sharedPlayer?.volume = if (isMuted) 0f else 1f } catch (_: Exception) {}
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
        if (hasValidVideo && !videoError && sharedPlayer != null && isActive && isPrepared) {
            val player = sharedPlayer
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
            run {
                val posterUri = reel.thumbnailUri.ifBlank { associatedProduct?.logoUri ?: "" }
                if (posterUri.isNotBlank()) {
                    // Full-screen portrait poster: request near screen width
                    // (capped 1080x1920) instead of a square 480 upscale.
                    val config = androidx.compose.ui.platform.LocalConfiguration.current
                    val posterW = (config.screenWidthDp * config.densityDpi / 160).coerceIn(480, 1080)
                    AsyncImage(
                        model = com.example.ui.components.rememberPosterRequest(
                            posterUri, posterW, (posterW * 16 / 9).coerceAtMost(1920)
                        ),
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
                .padding(top = 54.dp, end = 16.dp)
                .size(48.dp)
                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                .clickable(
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
                ) { onNavigateToProfile?.invoke(reel.merchantId) }
            ) {
                AsyncImage(
                    model = com.example.ui.components.rememberThumbRequest(
                        com.example.core.util.MediaUtils.resolveMediaUrl(
                            associatedProduct?.logoUri?.takeIf { it.isNotBlank() } ?: ""
                        ), 128
                    ),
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
                        ) {
                            onProductClick?.invoke(associatedProduct.id)
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AsyncImage(
                        model = com.example.ui.components.rememberThumbRequest(
                            com.example.core.util.MediaUtils.resolveMediaUrl(
                                associatedProduct.logoUri.takeIf { it.isNotBlank() } ?: ""
                            ), 200
                        ),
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
                            text = formatPrice(associatedProduct.price, associatedProduct.currency),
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
            // Fabricated "original audio" row removed: reels carry no audio
            // attribution metadata, so it misleadingly credited every
            // merchant as the song's owner.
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
            ReelProgressBar(
                player = sharedPlayer,
                isPrepared = isPrepared,
                isPlaying = isPlaying,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .align(Alignment.BottomCenter)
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
    val pendingComments by viewModel.pendingComments.collectAsStateWithLifecycle()
    var commentText by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var attachedImageUri by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Uri?>(null) }
    var commentToDelete by remember { mutableStateOf<com.example.data.database.CommentEntity?>(null) }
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
    // No auto-scroll yank: only follow new comments when already near the
    // bottom (or on first load, when the list is still empty).
    LaunchedEffect(comments.size) {
        if (comments.isNotEmpty()) {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            val nearBottom = info.totalItemsCount == 0 || lastVisible >= info.totalItemsCount - 2
            if (nearBottom) {
                listState.animateScrollToItem(comments.size - 1)
            }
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
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "إغلاق",
                        tint = LocalAppColors.current.onSurfaceMuted,
                        modifier = Modifier.size(24.dp)
                    )
                }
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
                                model = com.example.ui.components.rememberThumbRequest(
                                    com.example.core.util.MediaUtils.resolveMediaUrl(comment.merchantAvatar), 128
                                ),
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
                                                ) { commentToDelete = comment },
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
                                        model = com.example.ui.components.rememberThumbRequest(
                                            com.example.core.util.MediaUtils.resolveMediaUrl(comment.imageUrl), 480
                                        ),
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
                            // Non-functional comment-like heart removed
                            // (no backend for it — it was a dead affordance).
                        }
                    }
                    // Optimistic pending bubbles (ShopVM.pendingComments):
                    // shown dimmed until the real row lands; filtered out
                    // once a matching server comment exists.
                    val pendingForReel = pendingComments.filter { p ->
                        p.reelId == reelId && comments.none {
                            it.commentText == p.commentText && it.merchantId == p.merchantId
                        }
                    }
                    items(pendingForReel, key = { it.id }) { pending ->
                        Row(
                            modifier = Modifier.fillMaxWidth().alpha(0.55f),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = pending.commentText.ifBlank { "📎 صورة" },
                                    fontSize = 14.sp,
                                    color = LocalAppColors.current.onSurface,
                                    lineHeight = 20.sp
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = "جارٍ النشر…",
                                    fontSize = 11.sp,
                                    color = LocalAppColors.current.onSurfaceDim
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
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(48.dp)
                                .clickable { attachedImageUri = null },
                            contentAlignment = Alignment.TopEnd
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(4.dp)
                                    .size(24.dp)
                                    .background(Color.Black.copy(alpha = 0.6f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "إزالة",
                                    tint = LocalAppColors.current.onSurface,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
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
                    model = com.example.ui.components.rememberThumbRequest(
                        com.example.core.util.MediaUtils.resolveMediaUrl(
                            sessionUser?.avatarUri?.takeIf { it.isNotBlank() } ?: ""
                        ), 128
                    ),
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
                    modifier = Modifier.size(48.dp)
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
                                    val online = com.example.core.util.ConnectivityUtil.requireOnline(sheetContext)
                                    if (!online) {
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
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clickable(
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
        // Delete confirmation (was: immediate delete on tap).
        commentToDelete?.let { target ->
            AlertDialog(
                onDismissRequest = { commentToDelete = null },
                title = { Text("حذف التعليق", fontWeight = FontWeight.Bold) },
                text = { Text("هل تريد حذف هذا التعليق نهائياً؟") },
                confirmButton = {
                    TextButton(onClick = {
                        commentToDelete = null
                        viewModel.deleteCommentFromReel(target.id)
                    }) { Text("حذف", color = Error, fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { commentToDelete = null }) { Text("إلغاء") }
                }
            )
        }
    }
}
@Composable
private fun ReelSkeletonLoader() {
    // Shared shimmer host: boxes use Modifier.shimmerEffect() (draw-phase
    // read) instead of reading an animated alpha in composition, which
    // recomposed the whole skeleton every frame.
    com.example.ui.components.ShimmerEffectHost {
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
                            .clip(CircleShape)
                            .shimmerEffect()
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
                            .clip(CircleShape)
                            .shimmerEffect()
                    )
                    Box(
                        modifier = Modifier
                            .size(width = 120.dp, height = 16.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .shimmerEffect()
                    )
                }
                Box(
                    modifier = Modifier
                        .size(width = 200.dp, height = 18.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .shimmerEffect()
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .shimmerEffect()
                )
            }
        }
    }
}