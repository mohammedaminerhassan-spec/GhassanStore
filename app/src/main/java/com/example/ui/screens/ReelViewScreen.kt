package com.example.ui.screens
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.ui.viewmodel.ShopViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
@Composable
fun ReelViewScreen(
    reelId: String,
    viewModel: ShopViewModel = hiltViewModel(),
    lang: com.example.core.localization.AppLanguage = com.example.core.localization.AppLanguage.ARABIC,
    onBack: () -> Unit,
    onNavigateToProfile: (String) -> Unit,
    onProductClick: (String) -> Unit
) {
    val reelFlow = remember(reelId) { viewModel.observeReelById(reelId) }
    val reel by reelFlow.collectAsStateWithLifecycle(initialValue = null)
    // Delegated Compose state cannot be smart-cast reliably across property reads.
    // A local immutable snapshot is stable for this recomposition.
    val currentReel = reel
    val likedReelIds by viewModel.likedReelIds.collectAsStateWithLifecycle()
    val savedReelIds by viewModel.savedReelIds.collectAsStateWithLifecycle()
    val followingIds by viewModel.followingIds.collectAsStateWithLifecycle()
    var showComments by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var isLoadingReel by remember(reelId) { mutableStateOf(currentReel == null) }
    var retryKey by remember(reelId) { mutableIntStateOf(0) }
    val context = LocalContext.current
    // Sharing is a pure, stateless action: everything comes from the observed
    // reel. Only the chooser is local, and a missing target must never crash.
    val shareReel = remember(currentReel, context) {
        {
            val target = currentReel
            if (target != null) {
                val caption = buildString {
                    append("شاهد هذا الريلز")
                    if (target.merchantName.isNotBlank()) append(" من ${target.merchantName}")
                    if (target.description.isNotBlank()) append(": ${target.description.take(160)}")
                    append("\n\nرابط الريلز: https://ghassanstore.ma/reel/${target.id}")
                }
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "ريلز من Ghassanstore")
                    putExtra(Intent.EXTRA_TEXT, caption)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(sendIntent, "مشاركة الريلز"))
                }
            }
        }
    }
    LaunchedEffect(reelId, retryKey) {
        // No outer "reel == null" guard: when the ReelView destination is
        // reused with new arguments (launchSingleTop) the captured reel is the
        // PREVIOUS one, so the fetch was skipped and an uncached reel showed
        // "not available". first{} with a timeout handles both cases.
        isLoadingReel = true
        try {
            // Race the Room cache against the network fetch instead of
            // serialising them: cold deep-links used to wait the full 1.5s
            // cache timeout before the request even started. A fast cache
            // hit cancels the fetch; a miss awaits it.
            val cacheDeferred = async {
                kotlinx.coroutines.withTimeoutOrNull(1_500L) {
                    reelFlow.first { it != null }
                }
            }
            val fetchDeferred = async {
                viewModel.fetchReelById(reelId)
            }
            val cached = cacheDeferred.await()
            if (cached == null) {
                val fetched = fetchDeferred.await()
                if (!fetched) android.util.Log.w("ReelViewScreen", "could not fetch reel=$reelId")
            } else {
                fetchDeferred.cancel()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("ReelViewScreen", "fetchReelById error", e)
        } finally {
            isLoadingReel = false
        }
    }
    val sharedReelPlayer = rememberSharedReelPlayer()
    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (currentReel != null) {
            ReelFullScreenItem(
                reel = currentReel,
                isActive = !showComments,
                isLiked = likedReelIds.contains(currentReel.id),
                onLikeToggle = { viewModel.toggleReelLike(currentReel.id, currentReel.productId) },
                isSaved = savedReelIds.contains(currentReel.id),
                onSaveToggle = { viewModel.toggleSavedReel(currentReel.id) },
                lang = lang,
                viewModel = viewModel,
                isFollowingMerchant = currentReel.merchantId in followingIds,
                onCommentsClick = { showComments = true },
                onNavigateToProfile = onNavigateToProfile,
                onProductClick = onProductClick,
                sharedPlayer = sharedReelPlayer
            )
        } else if (isLoadingReel) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("الريل غير متوفر", color = Color.White)
                Text(
                    "قد يكون قيد المراجعة أو لم تتم مزامنته بعد",
                    color = Color.White.copy(alpha = 0.7f)
                )
                Button(onClick = { retryKey++ }, modifier = Modifier.padding(top = 16.dp)) {
                    Text("إعادة المحاولة")
                }
                Button(onClick = onBack) {
                    Text("رجوع")
                }
            }
        }
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(top = 8.dp, start = 16.dp)
                .size(48.dp)
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f), CircleShape)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "رجوع",
                tint = Color.White
            )
        }
        IconButton(
            onClick = shareReel,
            enabled = currentReel != null,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 8.dp, end = 16.dp)
                .size(48.dp)
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f), CircleShape)
        ) {
            Icon(
                imageVector = Icons.Default.Share,
                contentDescription = "مشاركة الريلز",
                tint = Color.White
            )
        }
        if (showComments && currentReel != null) {
            ReelCommentsSheet(
                reelId = currentReel.id,
                viewModel = viewModel,
                onDismiss = { showComments = false }
            )
        }
    }
}
