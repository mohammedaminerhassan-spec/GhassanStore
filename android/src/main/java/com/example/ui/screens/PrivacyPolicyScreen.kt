package com.example.ui.screens
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import android.annotation.SuppressLint
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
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

    var currentUrl by remember { mutableStateOf(privacyUrl) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(true) }

    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = { Text(Localization.getString("privacy_policy", lang), fontWeight = FontWeight.Bold, color = Color.White) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // أزرار جميلة و جذابة للثلاث وثائق مع ترجمة حسب لغة التطبيق
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LegalTab(
                    icon = Icons.Filled.Shield,
                    label = Localization.getString("privacy_policy", lang),
                    desc = Localization.getString("privacy_policy", lang),
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0; currentUrl = privacyUrl; isLoading = true },
                    modifier = Modifier.weight(1f)
                )
                LegalTab(
                    icon = Icons.Filled.Description,
                    label = Localization.getString("terms_of_service", lang),
                    desc = Localization.getString("terms_desc", lang),
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1; currentUrl = termsUrl; isLoading = true },
                    modifier = Modifier.weight(1f)
                )
                LegalTab(
                    icon = Icons.Filled.DeleteForever,
                    label = Localization.getString("data_deletion", lang),
                    desc = Localization.getString("deletion_desc", lang),
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2; currentUrl = deletionUrl; isLoading = true },
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                text = Localization.getString("legal_choose", lang),
                color = LocalAppColors.current.onSurfaceMuted,
                fontSize = 11.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp)
            )
            Box(modifier = Modifier.fillMaxSize().weight(1f)) {
                // WebView صغير وخفيف - لا يزيد حجم التطبيق (مدمج في النظام) - يشتغل أوفلاين عبر الكاش
                // بدون شريط عنوان - يظهر الصفحة فقط
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        @SuppressLint("SetJavaScriptEnabled")
                        WebView(ctx).apply {
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    super.onPageFinished(view, url)
                                }
                            }
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.cacheMode = WebSettings.LOAD_DEFAULT
                            settings.allowFileAccess = false
                            // تكبير الخط حسب اللغة
                            settings.textZoom = 100
                            loadUrl(currentUrl)
                        }
                    },
                    update = { webView ->
                        if (webView.url != currentUrl) {
                            isLoading = true
                            webView.loadUrl(currentUrl)
                        }
                    }
                )
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = Color(0xFF7C3AED)
                    )
                }
            }
        }
    }
}

@Composable
private fun LegalTab(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    desc: String,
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
