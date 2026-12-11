package com.example.ui.components
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-singleton connectivity holder: ONE NetworkCallback for the whole
 * app (the old per-screen produceState registered one callback per call
 * site). Registration is idempotent and happens off-composition (IO) via
 * [rememberIsOffline]; the initial value is produced on IO, never by a
 * binder call during composition.
 */
object OfflineStateHolder {
    private val _isOffline = kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)
    val isOffline: kotlinx.coroutines.flow.StateFlow<Boolean?> = _isOffline.asStateFlow()

    @Volatile
    private var callback: android.net.ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun ensure(context: android.content.Context) {
        if (callback != null) return
        val app = context.applicationContext
        _isOffline.value = !com.example.core.util.ConnectivityUtil.isOnline(app)
        val cm = app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager ?: return
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                _isOffline.value = false
            }
            override fun onLost(network: android.net.Network) {
                _isOffline.value = !com.example.core.util.ConnectivityUtil.isOnline(app)
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            callback = cb
        } catch (_: Exception) {
            // Registration refused (e.g. no permission): the eagerly-read
            // initial value above still serves every reader.
        }
    }
}

/**
 * Single reactive connectivity observer (replaces 7 copy-pasted
 * produceState+NetworkCallback blocks across screens).
 */
@Composable
fun rememberIsOffline(): State<Boolean> {
    val context = LocalContext.current
    return produceState(initialValue = false) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            OfflineStateHolder.ensure(context)
        }
        OfflineStateHolder.isOffline.collect { holderValue ->
            value = holderValue ?: !com.example.core.util.ConnectivityUtil.isOnline(context)
        }
    }
}

@Composable
fun OfflineBanner(
    isOffline: Boolean,
    onRetry: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = isOffline,
        enter = expandVertically(),
        exit = shrinkVertically()
    ) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.errorContainer,
            tonalElevation = 0.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.WifiOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "لا يوجد اتصال بالإنترنت",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onRetry,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        "إعادة المحاولة",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
