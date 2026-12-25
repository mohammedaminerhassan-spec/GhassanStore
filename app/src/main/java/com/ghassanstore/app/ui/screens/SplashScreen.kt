package com.ghassanstore.app.ui.screens
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.core.net.toUri
@Composable
fun SplashScreen(
    onVideoEnd: () -> Unit,
    onLoginClick: () -> Unit
) {
    var dismissed by remember { mutableStateOf(false) }
    fun dismissOnce() {
        if (!dismissed) {
            dismissed = true
            onVideoEnd()
        }
    }
    LaunchedEffect(Unit) {
        delay(1500)
        dismissOnce()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = com.ghassanstore.app.R.drawable.app_launcher_art),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().padding(48.dp)
        )
        var videoViewRef by remember { mutableStateOf<android.widget.VideoView?>(null) }
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.widget.VideoView(ctx).apply {
                    videoViewRef = this
                    setVideoURI(("android.resource://${ctx.packageName}/" + com.ghassanstore.app.R.raw.splash_market).toUri())
                    setOnCompletionListener {
                        dismissOnce()
                    }
                    setOnErrorListener { _, _, _ ->
                        dismissOnce()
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
            onClick = { if (!dismissed) { dismissed = true; onLoginClick() } },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(16.dp)
                .defaultMinSize(minHeight = 48.dp)
        ) {
            Text("تخطي", color = Color.White)
        }
    }
}
