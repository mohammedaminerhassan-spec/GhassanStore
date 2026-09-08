package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.*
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
import com.example.ui.theme.*
import com.example.ui.viewmodel.ShopViewModel
import androidx.compose.ui.graphics.StrokeCap
import kotlinx.coroutines.launch

import androidx.lifecycle.compose.collectAsStateWithLifecycle
// ─── Helpers ────────────────────────────────────────────────────────────────

private fun formatCount(count: Int): String = when {
    count >= 1_000_000 -> String.format("%.1fم", count / 1_000_000.0)
    count >= 1_000     -> String.format("%.1fك", count / 1_000.0)
    else               -> count.toString()
}

// ─── Main Explore / Reels Screen ────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    viewModel: ShopViewModel,
    modifier: Modifier = Modifier,
    // SINGLE source: lang mn AuthViewModel (AppNavigation kaypassiha).
    // 9bel kan viewModel.appLanguage (ShopViewModel) li katb9a stale mli
    // user kaybdel logha via AuthViewModel — daba kol screens msta9lin w متوحدين.
    lang: com.example.core.localization.AppLanguage? = null,
    onNavigateToProfile: ((String) -> Unit)? = null,
    onProductClick: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val isOnline = remember { mutableStateOf(com.example.core.util.ConnectivityUtil.isOnline(context)) }

    // Re-check online status when returning to the screen
    LaunchedEffect(Unit) {
        isOnline.value = com.example.core.util.ConnectivityUtil.isOnline(context)
    }

    if (!isOnline.value) {
        // P1 light-theme: offline state uses theme colors (was hardcoded Black/White/Gray).
        Box(
            modifier = modifier.fillMaxSize().background(LocalAppColors.current.background),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Default.WifiOff, contentDescription = "لا يوجد اتصال", tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(64.dp))
                Text("لا يوجد اتصال بالإنترنت", color = LocalAppColors.current.onBackground, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("يرجى التحقق من اتصالك والمحاولة مرة أخرى", color = LocalAppColors.current.onSurfaceMuted, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(16.dp))
                Button(onClick = { isOnline.value = com.example.core.util.ConnectivityUtil.isOnline(context) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C3AED))) {
                    Text("تحديث", color = Color.White)
                }
            }
        }
        return
    }

    // lang: passed from AppNavigation (AuthViewModel single source).
    // Fallback to ShopViewModel only for legacy previews/callers without lang.
    val fallbackLang by viewModel.appLanguage.collectAsStateWithLifecycle()
    val effectiveLang = lang ?: fallbackLang
    val reels by viewModel.sortedReels.collectAsStateWithLifecycle()
    val allProducts by viewModel.allProducts.collectAsStateWithLifecycle()
    val likedReelIds by viewModel.likedReelIds.collectAsStateWithLifecycle()
    val reelReactions by viewModel.reelReactions.collectAsStateWithLifecycle()
    val reelsLoading by viewModel.reelsLoading.collectAsStateWithLifecycle()

    var showCommentsForReelId by remember { mutableStateOf<String?>(null) }
    var skeletonTimeout by remember { mutableStateOf(false) }

    LaunchedEffect(reelsLoading, reels.size) {
        if (reelsLoading && reels.isEmpty()) {
            kotlinx.coroutines.delay(3000)
            skeletonTimeout = true
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        when {
            (reelsLoading || reels.isEmpty()) && !skeletonTimeout -> {
                // Loading shimmer skeleton (shows while connecting or waiting for server data)
                ReelSkeletonLoader()
            }

            reels.isEmpty() && skeletonTimeout -> {
                ReelsEmptyState()
            }

            else -> {
                // ── Full-Screen Vertical Pager ─────────────────────────
                val reelCount = reels.size
                val pagerState = rememberPagerState(
                    initialPage = 0,
                    pageCount = { reelCount }
                )

                // Collect comments only for the currently visible reel (avoids 20+ concurrent Flow collections)
                val activeReelId = if (reels.isNotEmpty() && pagerState.currentPage < reels.size) {
                    reels[pagerState.currentPage].id
                } else ""
                val activeReelComments by viewModel.getCommentsForReel(activeReelId).collectAsState(initial = emptyList())

                VerticalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    beyondViewportPageCount = 1,
                    pageSpacing = 0.dp
                ) { pageIndex ->
                    val reel = reels[pageIndex]
                    key("${reel.id}_$pageIndex") {
                        ReelFullScreenItem(
                            reel = reel,
                            allProducts = allProducts,
                            isActive = pagerState.currentPage == pageIndex,
                            isLiked = likedReelIds.contains(reel.id),
                            onLikeToggle = { viewModel.toggleReelLike(reel.id, reel.productId) },
                            lang = effectiveLang,
                            onNavigateToProfile = onNavigateToProfile,
                            viewModel = viewModel,
                            onCommentsClick = { reelId -> showCommentsForReelId = reelId },
                            onProductClick = onProductClick,
                            commentCount = if (pageIndex == pagerState.currentPage) activeReelComments.size else 0
                        )
                    }
                }
            }
        }

        // ── Top Header Overlay ("ريلز" + Search) ─────────────────────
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
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            // Search icon — left
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = "بحث",
                tint = Color.White,
                modifier = Modifier
                    .size(26.dp)
                    .align(Alignment.CenterStart)
            )

            // Title — center
            Text(
                text = "ريلز",
                fontWeight = FontWeight.ExtraBold,
                fontSize = 22.sp,
                color = Color.White,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // ── Reel Upload Progress Indicator (Facebook / Instagram Style) ──
        val uploadState by viewModel.reelUploadState.collectAsStateWithLifecycle()
        var showUploadAlert by remember { mutableStateOf(false) }

        val currentUpload = uploadState
        if (currentUpload != null) {
            val progress = currentUpload.progress
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
            ) {
                // Top linear progress line
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = Color(0xFF10B981),
                    trackColor = Color.White.copy(alpha = 0.2f),
                    strokeCap = StrokeCap.Round
                )
            }

            // Top-right Circular Upload Indicator (Stories/Reels Facebook style)
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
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
                    color = Color(0xFF10B981),
                    trackColor = Color.White.copy(alpha = 0.2f),
                    strokeWidth = 3.dp
                )
                Icon(
                    imageVector = Icons.Default.CloudUpload,
                    contentDescription = "جارٍ التحميل",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }

            if (showUploadAlert) {
                AlertDialog(
                    onDismissRequest = { showUploadAlert = false },
                    icon = {
                        Icon(
                            Icons.Default.CloudUpload,
                            contentDescription = "جارٍ التحميل",
                            tint = Success,
                            modifier = Modifier.size(36.dp)
                        )
                    },
                    title = {
                        Text(
                            text = "جارٍ التحميل والنشر",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = Color.White
                        )
                    },
                    text = {
                        Text(
                            text = "يتم الآن معالجة وضغط الريلز ونشره على غسان ستور...\nيرجى عدم إغلاق الشاشة لضمان اكتمال التحميل.",
                            fontSize = 14.sp,
                            color = Color(0xFFD1D5DB),
                            textAlign = TextAlign.Center
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { showUploadAlert = false }) {
                            Text("موافق", color = Color(0xFF10B981), fontWeight = FontWeight.Bold)
                        }
                    },
                    containerColor = Color(0xFF1F2937)
                )
            }
        }

        // ── Instagram-style Comments Bottom Sheet ─────────────────────
        val commentsReelId = showCommentsForReelId
        if (commentsReelId != null) {
            InstagramCommentsSheet(
                reelId = commentsReelId,
                viewModel = viewModel,
                onDismiss = { showCommentsForReelId = null }
            )
        }
    }
}

// ─── Empty State ─────────────────────────────────────────────────────────────

@Composable
private fun ReelsEmptyState() {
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
            // Glowing reel icon
            Box(
                modifier = Modifier
                    .size(120.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color(0xFF7C3AED).copy(alpha = 0.35f),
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
                            Brush.linearGradient(listOf(Color(0xFF7C3AED), Color(0xFF4F46E5))),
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
        }
    }
}

// ─── Single Full-Screen Reel ─────────────────────────────────────────────────

@Composable
fun ReelFullScreenItem(
    reel: com.example.data.database.ReelEntity,
    allProducts: List<com.example.data.database.ProductEntity>,
    isActive: Boolean,
    isLiked: Boolean,
    onLikeToggle: () -> Unit,
    lang: com.example.core.localization.AppLanguage,
    onNavigateToProfile: ((String) -> Unit)? = null,
    viewModel: ShopViewModel,
    onCommentsClick: (String) -> Unit,
    onProductClick: ((String) -> Unit)? = null,
    commentCount: Int = 0
) {
    val context = LocalContext.current
    val associatedProduct = remember(reel, allProducts) {
        allProducts.find { it.id == reel.productId }
    }

    val rawPhone = associatedProduct?.merchantPhone ?: "212785726415"
    val merchantPhone = remember(rawPhone) {
        rawPhone.replace("\\s|-|\\+".toRegex(), "").let {
            if (it.startsWith("0")) "212" + it.substring(1)
            else if (!it.startsWith("212") && it.length == 9) "212" + it
            else it
        }
    }

    var isLocalPlaying by remember(isActive) { mutableStateOf(isActive) }
    val isPlaying = isActive && isLocalPlaying
    var isMuted by remember { mutableStateOf(false) }
    var videoError by remember { mutableStateOf(false) }
    // P1 view-count: debounced reporter — visible >3s triggers one server
    // increment; 1/user/day guard lives in ShopViewModel (SharedPrefs).
    LaunchedEffect(isActive, reel.id) {
        if (!isActive) return@LaunchedEffect
        kotlinx.coroutines.delay(3000)
        try { viewModel.reportReelViewOncePerDay(reel.id) } catch (_: Exception) {}
    }
    // P1 player migration: Media3 ExoPlayer (cached) replaces android.media.MediaPlayer.
    // Shared 200MB SimpleCache via ExoPlayerCache.shared; pager prefetches ±1
    // through beyondViewportPageCount=1 above. Legacy MediaPlayer kept as
    // commented fallback at the bottom of this file (see FALLBACK note).
    var exoPlayer by remember { mutableStateOf<androidx.media3.exoplayer.ExoPlayer?>(null) }
    var isPrepared by remember { mutableStateOf(false) }
    var currentPosition by remember { mutableFloatStateOf(0f) }
    var duration by remember { mutableFloatStateOf(1f) }
    var videoAspectRatio by remember { mutableFloatStateOf(0f) }

    val hasValidVideo = remember(reel.videoUri) {
        reel.videoUri.isNotBlank() && !reel.videoUri.equals("null", ignoreCase = true)
    }

    // Build/release ExoPlayer per reel URI. DisposableEffect guarantees release
    // on dispose (rotation / pager eviction) — no MediaPlayer leak.
    DisposableEffect(reel.videoUri) {
        var player: androidx.media3.exoplayer.ExoPlayer? = null
        if (hasValidVideo && !videoError) {
            try {
                val cache = com.example.data.media.ExoPlayerCache.shared(context)
                val cacheFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(
                        androidx.media3.datasource.DefaultDataSource.Factory(context)
                    )
                val sourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context)
                    .setDataSourceFactory(cacheFactory)
                player = androidx.media3.exoplayer.ExoPlayer.Builder(context)
                    .setMediaSourceFactory(sourceFactory)
                    .build()
                    .apply {
                        setMediaItem(androidx.media3.common.MediaItem.fromUri(Uri.parse(reel.videoUri)))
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
            } catch (_: Exception) { videoError = true; player = null }
        }
        exoPlayer = player
        onDispose {
            try { player?.release() } catch (_: Exception) {}
            if (exoPlayer === player) exoPlayer = null
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE || event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                isLocalPlaying = false
                try { exoPlayer?.playWhenReady = false } catch (_: Exception) {}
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
                isLocalPlaying = false
            } catch (_: Exception) {}
        } else {
            try { exoPlayer?.playWhenReady = isLocalPlaying } catch (_: Exception) {}
        }
    }

    LaunchedEffect(isPlaying, isPrepared) {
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
        // ── Video / Thumbnail ─────────────────────────────────────────
        if (hasValidVideo && !videoError && exoPlayer != null) {
            val player = exoPlayer
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                // Media3 UI PlayerView (no controller — tap toggles play).
                // Pager prefetch ±1: beyondViewportPageCount=1 keeps neighbours
                // prepared in cache so swipe is instant.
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
            // FALLBACK note: legacy android.media.MediaPlayer + TextureView path
            // removed in favor of ExoPlayer. If ExoPlayer init fails on a device,
            // videoError=true falls through to the thumbnail below (no crash).
        } else {
            // Thumbnail fallback (also shown while ExoPlayer prepares)
            if (reel.thumbnailUri.isNotBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(reel.thumbnailUri)
                        .crossfade(true)
                        .size(800, 800)
                        .build(),
                    placeholder = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                    error = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                    contentDescription = "Reel",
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

        // ── Bottom gradient vignette ──────────────────────────────────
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

        // ── Pause overlay icon ────────────────────────────────────────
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

        // ── Mute button (top right) ───────────────────────────────────
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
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
                imageVector = if (isMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                contentDescription = "كتم",
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
        }

        // ── Bottom-Left: User info + Product card + Description ───────
        Column(
            modifier = Modifier
                .fillMaxWidth(0.75f)
                .align(Alignment.BottomStart)
                .padding(start = 16.dp, bottom = 80.dp, end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // User row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onNavigateToProfile?.invoke(reel.merchantId) }
            ) {
                // Avatar (P1 Coil: placeholder + crossfade + size 800)
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(associatedProduct?.logoUri?.takeIf { it.isNotBlank() } ?: "")
                        .crossfade(true)
                        .size(800, 800)
                        .build(),
                    placeholder = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                    error = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                    contentDescription = "Avatar",
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        // P1 light-theme: avatar ring stays white for contrast over video
                        // (video surface is always dark, even in light theme).
                        .border(1.5.dp, Color.White.copy(alpha = 0.8f), CircleShape),
                    contentScale = ContentScale.Crop
                )

                // Name + handle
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

                // Follow pill
                Box(
                    modifier = Modifier
                        .background(Color.Transparent, RoundedCornerShape(6.dp))
                        .border(1.5.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 14.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "متابعة",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Reel title / description — only show if description differs from product title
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

            // ── Linked Product Card (in-app navigation) ───────────────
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
                            // In-app deep link — navigate to product detail (not website)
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
                            .size(800, 800)
                            .build(),
                        placeholder = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                        error = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                        contentDescription = "Product image",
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
                    // "تسوق الآن" badge
                    Box(
                        modifier = Modifier
                            .background(
                                Brush.linearGradient(listOf(Color(0xFF7C3AED), Color(0xFF4F46E5))),
                                RoundedCornerShape(20.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "تسوق الآن",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Music row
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

        // ── Right-side Action Buttons (Instagram/TikTok style) ────────
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 14.dp, bottom = 80.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // ❤️ Like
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
                onClick = onLikeToggle,
                scale = likeScale,
                testTag = "reel_like_button"
            )

            // 💬 Comments
            ReelActionButton(
                icon = Icons.Outlined.ChatBubbleOutline,
                tint = Color.White,
                label = formatCount(commentCount),
                onClick = { onCommentsClick(reel.id) },
                testTag = "reel_comments_button_${reel.id}"
            )

            // 📤 Share
            ReelActionButton(
                icon = Icons.Default.Reply,
                tint = Color.White,
                label = "مشاركة",
                onClick = {
                    val productTitle = associatedProduct?.title ?: reel.description
                    val productPrice = associatedProduct?.price ?: 0.0
                    val productCurrency = associatedProduct?.currency ?: ""
                    val shareText = buildString {
                        append("شاهد هذا الريلز: \"$productTitle\"")
                        if (productPrice > 0) append(" بسعر $productPrice $productCurrency")
                        if (reel.description.isNotBlank()) append("\n${reel.description}")
                        append("\n\nhttps://ghassanstore.ma/reel/${reel.id}")
                    }
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, productTitle)
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "مشاركة الريلز"))
                }
            )


        }

        // ── Progress bar at bottom ────────────────────────────────────
        if (isActive) {
            LinearProgressIndicator(
                progress = { if (isPrepared) currentPosition / duration else 0f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .align(Alignment.BottomCenter),
                color = Color(0xFF8B5CF6),
                trackColor = Color.White.copy(alpha = 0.2f),
                strokeCap = StrokeCap.Round
            )
        }
    }
}

// ─── Reusable Action Button ──────────────────────────────────────────────────

@Composable
private fun ReelActionButton(
    icon: ImageVector,
    tint: Color,
    label: String,
    onClick: () -> Unit,
    scale: Float = 1f,
    testTag: String = ""
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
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
                contentDescription = label,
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

// ─── Instagram-style Comments Bottom Sheet ───────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun InstagramCommentsSheet(
    reelId: String,
    viewModel: ShopViewModel,
    onDismiss: () -> Unit
) {
    val comments by viewModel.getCommentsForReel(reelId).collectAsState(initial = emptyList())
    var commentText by remember { mutableStateOf("") }
    var attachedImageUri by remember { mutableStateOf<Uri?>(null) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ) { uri -> attachedImageUri = uri }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val focusManager = LocalFocusManager.current
    val sheetContext = LocalContext.current
    val commentFocusRequester = remember { FocusRequester() }
    // Kaytl3 field fo9 clavier (bringIntoView) mli ytrkez 3lih
    val commentBringIntoView = remember { BringIntoViewRequester() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // Sync comments from server on first open
    LaunchedEffect(reelId) { viewModel.syncCommentsFromServer(reelId) }

    // Auto-scroll to last comment when list changes
    LaunchedEffect(comments.size) {
        if (comments.isNotEmpty()) {
            listState.animateScrollToItem(comments.size - 1)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF1C1C1E),
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .background(Color(0xFF48484A), RoundedCornerShape(2.dp))
            )
        },
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
        ) {
            // Header
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "التعليقات",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    modifier = Modifier.align(Alignment.Center)
                )
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "إغلاق",
                    tint = Color(0xFF8E8E93),
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(24.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onDismiss() }
                )
            }

            HorizontalDivider(color = Color(0xFF38383A), thickness = 0.5.dp)

            // Comment list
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
                            tint = Color(0xFF48484A),
                            modifier = Modifier.size(52.dp)
                        )
                        Text(
                            text = "لا توجد تعليقات بعد",
                            color = Color(0xFF8E8E93),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "كن أول من يعلق!",
                            color = Color(0xFF636366),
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
                            // Avatar (P1 Coil: placeholder + crossfade + size 800)
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(comment.merchantAvatar.ifEmpty { "" })
                                    .crossfade(true)
                                    .size(800, 800)
                                    .build(),
                                placeholder = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                                error = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                                contentDescription = "Avatar",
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
                                        color = Color.White
                                    )
                                    // Delete button if own comment
                                    val isMine = comment.merchantId == viewModel.currentUser.value?.id
                                    if (isMine) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "حذف",
                                            tint = Color(0xFFFF453A).copy(alpha = 0.7f),
                                            modifier = Modifier
                                                .size(14.dp)
                                                .clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null
                                                ) { viewModel.deleteCommentFromReel(comment.id) }
                                        )
                                    }
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = comment.commentText,
                                    fontSize = 14.sp,
                                    color = Color(0xFFEBEBF5),
                                    lineHeight = 20.sp
                                )
                                if (comment.imageUrl.isNotBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                    AsyncImage(
                                        model = ImageRequest.Builder(LocalContext.current)
                                            .data(com.example.core.util.MediaUtils.resolveMediaUrl(comment.imageUrl))
                                            .crossfade(true)
                                            .size(800, 800)
                                            .build(),
                                        placeholder = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                                        error = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                                        contentDescription = "صورة التعليق",
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 200.dp)
                                            .clip(RoundedCornerShape(12.dp)),
                                        contentScale = ContentScale.Crop
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "قبل لحظات",
                                        fontSize = 11.sp,
                                        color = Color(0xFF636366)
                                    )
                                    Text(
                                        text = "إعجاب",
                                        fontSize = 11.sp,
                                        color = Color(0xFF636366),
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "رد",
                                        fontSize = 11.sp,
                                        color = Color(0xFF636366),
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }

                            // Like count for comment
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.FavoriteBorder,
                                    contentDescription = "إعجاب بالتعليق",
                                    tint = Color(0xFF636366),
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = Color(0xFF38383A), thickness = 0.5.dp)

            // Bottom block (preview + input) rides above the keyboard.
            // imePadding hna lfo9 (outer) bach ModalBottomSheet + clavier:
            // row bohdo makafich 7it sheet dialog kayakul insets.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
            ) {
            // ── Attached image preview ────────────────────────────────
            if (attachedImageUri != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1C1C1E))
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
                            tint = Color.White,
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

            // ── Comment input row ─────────────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1C1C1E))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .navigationBarsPadding(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // My avatar
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(viewModel.currentUser.value?.avatarUri?.takeIf { it.isNotBlank() } ?: "")
                        .crossfade(true)
                        .size(800, 800)
                        .build(),
                    placeholder = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                    error = painterResource(id = com.example.R.drawable.ic_launcher_foreground),
                    contentDescription = "أنا",
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape),
                    contentScale = ContentScale.Crop
                )

                // Attachment button
                IconButton(
                    onClick = {
                        launcher.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = if (attachedImageUri != null) Icons.Default.Image else Icons.Outlined.Image,
                        contentDescription = "إرفاق صورة",
                        tint = if (attachedImageUri != null) Color(0xFF0A84FF) else Color.White
                    )
                }

                // Input field
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(Color(0xFF2C2C2E), RoundedCornerShape(24.dp))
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
                            color = Color.White,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Right
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (commentText.trim().isNotEmpty()) {
                                    // P1 offline guard before send.
                                    val online = com.example.core.util.ConnectivityUtil.requireOnline(sheetContext) { _ ->
                                        android.widget.Toast.makeText(sheetContext, "لا يوجد اتصال", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                    if (online) {
                                        val text = commentText.trim()
                                        val img = attachedImageUri
                                        focusManager.clearFocus()
                                        // Tms7 composer ghir mli ysift bessa7 (failure → toast w tswira katb9a)
                                        viewModel.addCommentToReel(reelId, text, img) {
                                            commentText = ""
                                            attachedImageUri = null
                                        }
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
                                        color = Color(0xFF636366),
                                        fontSize = 14.sp
                                    )
                                }
                                innerTextField()
                            }
                        }
                    )
                }

                // Post / Send
                if (commentText.trim().isNotEmpty() || attachedImageUri != null) {
                    Text(
                        text = "نشر",
                        color = Color(0xFF0A84FF),
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            val text = commentText.trim()
                            val img = attachedImageUri
                            focusManager.clearFocus()
                            viewModel.addCommentToReel(reelId, text, img) {
                                commentText = ""
                                attachedImageUri = null
                            }
                        }
                    )
                }
            }
            } // ← keyboard wrapper (imePadding)
        }
    }
}

// ─── Audio Equalizer Simulator ───────────────────────────────────────────────

@Composable
fun AudioEqualizerSimulator(isPlaying: Boolean) {
    val transition = rememberInfiniteTransition(label = "eq")
    val heights = listOf(0.4f, 0.9f, 0.6f, 0.8f)

    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.height(12.dp)
    ) {
        heights.forEachIndexed { i, target ->
            val scale by if (isPlaying) {
                transition.animateFloat(
                    initialValue = 0.2f,
                    targetValue = target,
                    animationSpec = infiniteRepeatable(
                        animation = tween(350 + i * 100, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "bar_$i"
                )
            } else {
                remember { mutableStateOf(0.2f) }
            }
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .fillMaxHeight(scale)
                    .background(Color(0xFF8B5CF6), RoundedCornerShape(1.dp))
            )
        }
    }
}

// ─── Comment Count Text (public — used elsewhere) ───────────────────────────

@Composable
fun CommentCountText(reelId: String, viewModel: ShopViewModel) {
    val comments by viewModel.getCommentsForReel(reelId).collectAsState(initial = emptyList())
    Text(
        text = comments.size.toString(),
        color = Color.White,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold
    )
}

// ─── ReelFullScreenPlayer alias (kept for backward-compat) ───────────────────
// (Referenced from other files — delegates to the new implementation)
@Composable
fun ReelFullScreenPlayer(
    reel: com.example.data.database.ReelEntity,
    allProducts: List<com.example.data.database.ProductEntity>,
    isActive: Boolean,
    isLiked: Boolean,
    onLikeToggle: () -> Unit,
    activeReaction: String?,
    onReactionSelected: (String?) -> Unit,
    lang: com.example.core.localization.AppLanguage,
    onNavigateToProfile: ((String) -> Unit)? = null,
    viewModel: ShopViewModel,
    onCommentsClick: (String) -> Unit,
    onProductClick: ((String) -> Unit)? = null
) {
    ReelFullScreenItem(
        reel = reel,
        allProducts = allProducts,
        isActive = isActive,
        isLiked = isLiked,
        onLikeToggle = onLikeToggle,
        lang = lang,
        onNavigateToProfile = onNavigateToProfile,
        viewModel = viewModel,
        onCommentsClick = onCommentsClick,
        onProductClick = onProductClick
    )
}

// ─── Skeleton Loader ─────────────────────────────────────────────────────────

@Composable
fun SkeletonVideoFeed() {
    ReelSkeletonLoader()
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
        // Right side action placeholders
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

        // Bottom-left placeholders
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
