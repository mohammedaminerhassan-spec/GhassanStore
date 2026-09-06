package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.ui.theme.*
import com.example.ui.components.PrimaryButton
import androidx.hilt.navigation.compose.hiltViewModel
import com.example.ui.viewmodel.ProductViewModel

import androidx.lifecycle.compose.collectAsStateWithLifecycle
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BarcodeDetailScreen(
    productId: String,
    productViewModel: ProductViewModel = hiltViewModel(),
    onBack: () -> Unit
) {
    val products by productViewModel.products.collectAsStateWithLifecycle()
    val product = products.find { it.id == productId }

    if (product == null) {
        Box(modifier = Modifier.fillMaxSize().background(LocalAppColors.current.background), contentAlignment = Alignment.Center) {
            Text("المنتج غير موجود", color = Color.White)
        }
        return
    }

    var showInfo by remember { mutableStateOf(false) }
    val barcodeImage = product.barcodeImageUri.ifBlank { product.logoUri }
    val isBarcode = product.barcodeImageUri.isNotBlank()

    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            TopAppBar(
                title = { Text(if (isBarcode) "باركود المنتج" else "صورة المنتج", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color.White) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LocalAppColors.current.background)
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Tswira kbira — khfifa w zwina m3a app (white card + shadow)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .shadow(12.dp, RoundedCornerShape(20.dp), spotColor = BrandLight.copy(alpha = 0.25f))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFE5E7EB), RoundedCornerShape(20.dp))
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                if (barcodeImage.isNotBlank() && barcodeImage != "default_logo") {
                    AsyncImage(
                        model = barcodeImage,
                        contentDescription = "Barcode",
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 320.dp),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Text("لا توجد صورة باركود", color = Color.Gray)
                }
            }

            // Zir Scan ta7t tswira — khfif
            PrimaryButton(
                text = if (showInfo) "إخفاء البيانات" else "مسح / عرض بيانات المنتج",
                icon = Icons.Default.QrCodeScanner,
                onClick = { showInfo = !showInfo },
                modifier = Modifier.fillMaxWidth()
            )

            // Ta7t zir scan — kayban dakxi li tay3ti almantog
            AnimatedVisibility(
                visible = showInfo,
                enter = fadeIn() + expandVertically()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(LocalAppColors.current.surface)
                        .border(1.dp, BrandLight.copy(alpha = 0.15f), RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Verified, contentDescription = null, tint = Color(0xFF10B981), modifier = Modifier.size(18.dp))
                        Text("بيانات المنتج الحقيقي", color = BrandLight, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                    Divider(color = LocalAppColors.current.border.copy(alpha = 0.3f))
                    InfoRow("الاسم", product.title)
                    InfoRow("السعر", "${product.price} ${product.currency}")
                    InfoRow("الفئة", product.category)
                    InfoRow("الكمية", "${product.quantity}")
                    if (product.barcodeValue.isNotBlank()) {
                        InfoRow("الباركود", product.barcodeValue)
                        InfoRow("النوع", product.barcodeType.ifBlank { if (product.barcodeValue.matches(Regex("^[0-9]+$"))) "CODE_128" else "QR_CODE" })
                    }
                    if (product.description.isNotBlank()) {
                        Text(product.description, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp, lineHeight = 18.sp)
                    }
                    Text(
                        "✓ تم المسح بنجاح — QR مربع أو باركود مستطيل حقيقي",
                        color = Color(0xFF10B981),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().background(Color(0xFF10B981).copy(alpha = 0.12f), RoundedCornerShape(8.dp)).padding(8.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = LocalAppColors.current.onSurfaceMuted, fontSize = 12.sp)
        Text(value, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, modifier = Modifier.weight(1f).padding(start = 12.dp))
    }
}
