package com.example.ui.screens
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.annotation.SuppressLint
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceError
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.R
import com.example.core.localization.Localization
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.AuthViewModel
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyPolicyScreen(
    onBack: () -> Unit,
    authViewModel: AuthViewModel = hiltViewModel()
) {
    val lang by authViewModel.appLanguage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val privacyUrl = context.getString(R.string.privacy_policy_url)
    val termsUrl = context.getString(R.string.terms_url)
    val deletionUrl = context.getString(R.string.data_deletion_url)
    var currentUrl by rememberSaveable { mutableStateOf(privacyUrl) }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var isLoading by rememberSaveable { mutableStateOf(true) }
    var loadFailed by rememberSaveable { mutableStateOf(false) }
    var blockedNotice by remember { mutableStateOf<String?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    // What is actually loaded. Comparing against WebView.url was wrong: a
    // redirect or an error page changes url and retriggered loadUrl forever.
    var loadedUrl by remember { mutableStateOf<String?>(null) }
    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = { Text(Localization.getString("privacy_policy", lang), fontWeight = FontWeight.Bold, color = LocalAppColors.current.onBackground) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = LocalAppColors.current.onBackground)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LegalTab(
                    icon = Icons.Filled.Shield,
                    label = Localization.getString("privacy_policy", lang),
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0; currentUrl = privacyUrl; isLoading = true; loadFailed = false },
                    modifier = Modifier.weight(1f)
                )
                LegalTab(
                    icon = Icons.Filled.Description,
                    label = Localization.getString("terms_of_service", lang),
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1; currentUrl = termsUrl; isLoading = true; loadFailed = false },
                    modifier = Modifier.weight(1f)
                )
                LegalTab(
                    icon = Icons.Filled.DeleteForever,
                    label = Localization.getString("data_deletion", lang),
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2; currentUrl = deletionUrl; isLoading = true; loadFailed = false },
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                text = Localization.getString("legal_choose", lang),
                color = LocalAppColors.current.onSurfaceMuted,
                fontSize = 11.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp)
            )
            blockedNotice?.let { notice ->
                Text(
                    text = notice,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp)
                )
            }
            Box(modifier = Modifier.fillMaxSize().weight(1f)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        @SuppressLint("SetJavaScriptEnabled")
                        WebView(ctx).apply {
                            webView = this
                            webViewClient = object : WebViewClient() {
                                // Only https navigations to the legal pages' own
                                // hosts are allowed inside the WebView; anything
                                // else (intent:/file:/tel: schemes and arbitrary
                                // https phishing hosts) is blocked.
                                override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
                                    val url = request?.url ?: return true
                                    if (url.scheme != "https") {
                                        blockedNotice = "تم منع فتح هذا الرابط"
                                        return true
                                    }
                                    val allowedHosts = listOf(privacyUrl, termsUrl, deletionUrl)
                                        .mapNotNull { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
                                    val blocked = url.host !in allowedHosts
                                    if (blocked) blockedNotice = "تم منع فتح الرابط الخارجي"
                                    return blocked
                                }
                                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                    isLoading = true
                                    loadFailed = false
                                    blockedNotice = null
                                    super.onPageStarted(view, url, favicon)
                                }
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    super.onPageFinished(view, url)
                                }
                                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                                    if (request?.isForMainFrame == true) {
                                        isLoading = false
                                        loadFailed = true
                                    }
                                    super.onReceivedError(view, request, error)
                                }
                            }
                            // Static legal pages: no script execution in WebView.
                            settings.javaScriptEnabled = false
                            settings.domStorageEnabled = false
                            settings.cacheMode = WebSettings.LOAD_DEFAULT
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            // No textZoom override: legal text must respect the
                            // system font-scale accessibility setting.
                            loadedUrl = currentUrl
                            loadUrl(currentUrl)
                        }
                    },
                    update = { view ->
                        if (loadedUrl != currentUrl) {
                            loadedUrl = currentUrl
                            isLoading = true
                            view.loadUrl(currentUrl)
                        }
                    },
                    onRelease = { view ->
                        // AndroidView does not dispose the WebView by itself:
                        // it holds the Activity context and leaks it.
                        try {
                            view.stopLoading()
                            view.loadUrl("about:blank")
                            view.destroy()
                        } catch (_: Exception) { }
                        if (webView === view) webView = null
                    }
                )
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (loadFailed) {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Filled.Description, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(36.dp))
                        Text(
                            text = "تعذّر تحميل الصفحة القانونية. تحقق من الاتصال وحاول مرة أخرى.",
                            color = LocalAppColors.current.onSurface,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Button(onClick = {
                            loadFailed = false
                            isLoading = true
                            webView?.reload()
                        }) { Text("إعادة المحاولة") }
                    }
                }
            }
        }
    }
}
@Composable
private fun LegalTab(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) Color(0xFF7C3AED) else LocalAppColors.current.surface
    val contentColor = if (selected) Color.White else LocalAppColors.current.onSurfaceMuted
    val border = if (selected) Color(0xFF7C3AED) else LocalAppColors.current.border
    Surface(
        modifier = modifier.height(72.dp),
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = androidx.compose.foundation.BorderStroke(1.dp, border),
        onClick = onClick
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = label, tint = contentColor, modifier = Modifier.size(20.dp))
            Spacer(Modifier.height(4.dp))
            Text(label, color = contentColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}
