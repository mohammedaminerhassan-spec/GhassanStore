package com.example.ui.screens
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
@Composable
fun SplashScreen(
    onVideoEnd: () -> Unit,
    onLoginClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        var videoViewRef by remember { mutableStateOf<android.widget.VideoView?>(null) }
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.widget.VideoView(ctx).apply {
                    videoViewRef = this
                    setVideoURI(android.net.Uri.parse("android.resource://${ctx.packageName}/" + com.example.R.raw.splash_market))
                    setOnCompletionListener {
                        onVideoEnd()
                    }
                    setOnErrorListener { _, _, _ ->
                        onVideoEnd()
                        true
                    }
                    start()
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        DisposableEffect(Unit) {
            onDispose {
                try {
                    videoViewRef?.stopPlayback()
                    videoViewRef?.suspend()
                } catch (_: Exception) {}
                videoViewRef = null
            }
        }
        TextButton(
            onClick = onLoginClick,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
        ) {
            Text("تخطي", color = Color.White)
        }
    }
}
