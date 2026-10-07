package com.example.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.BrandLight
import com.example.ui.theme.GoldLight

private val LogoFrame = Brush.linearGradient(
    colors = listOf(
        Color(0xFFC084FC),
        BrandLight,
        GoldLight
    )
)

@Composable
fun AppLogo(
    modifier: Modifier = Modifier,
    maxWidth: Dp = 160.dp,
    corner: Dp = 28.dp,
    contentDescription: String? = "Ghassanstore"
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = maxWidth)
            .aspectRatio(1f)
            .shadow(
                elevation = 24.dp,
                shape = RoundedCornerShape(corner),
                spotColor = BrandLight.copy(alpha = 0.45f),
                ambientColor = Color.Black.copy(alpha = 0.6f)
            )
            .border(width = 2.dp, brush = LogoFrame, shape = RoundedCornerShape(corner))
            .clip(RoundedCornerShape(corner)),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_launcher_bag),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
fun AppLogoMini(
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    corner: Dp = 12.dp,
    contentDescription: String? = "Ghassanstore"
) {
    Box(
        modifier = modifier
            .size(size)
            .shadow(
                elevation = 8.dp,
                shape = RoundedCornerShape(corner),
                spotColor = BrandLight.copy(alpha = 0.4f)
            )
            .border(width = 1.dp, brush = LogoFrame, shape = RoundedCornerShape(corner))
            .clip(RoundedCornerShape(corner)),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_launcher_bag),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}
