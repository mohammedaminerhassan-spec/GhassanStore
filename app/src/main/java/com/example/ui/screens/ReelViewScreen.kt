package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.example.ui.viewmodel.ShopViewModel

@Composable
fun ReelViewScreen(
    reelId: String,
    viewModel: ShopViewModel = hiltViewModel(),
    onBack: () -> Unit,
    onNavigateToProfile: (String) -> Unit,
    onProductClick: (String) -> Unit
) {
    val reels by viewModel.sortedReels.collectAsState()
    val allProducts by viewModel.allProducts.collectAsState()
    val likedReelIds by viewModel.likedReelIds.collectAsState()
    val lang by hiltViewModel<com.example.ui.viewmodel.AuthViewModel>().appLanguage.collectAsState()

    val reel = reels.find { it.id == reelId }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (reel != null) {
            ReelFullScreenItem(
                reel = reel,
                allProducts = allProducts,
                isActive = true,
                isLiked = likedReelIds.contains(reel.id),
                onLikeToggle = { viewModel.toggleReelLike(reel.id, reel.productId) },
                lang = lang,
                viewModel = viewModel,
                onCommentsClick = { /* Handle comments */ },
                onNavigateToProfile = onNavigateToProfile,
                onProductClick = onProductClick
            )
        }

        IconButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 40.dp, start = 16.dp)
                .size(40.dp)
                .background(Color.Black.copy(alpha = 0.5f), CircleShape)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "رجوع",
                tint = Color.White
            )
        }
    }
}
