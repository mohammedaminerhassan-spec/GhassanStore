package com.example.ui.screens
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.localization.AppLanguage
import com.example.ui.components.AppRadius
import com.example.ui.components.AppSpacing
import com.example.ui.components.GsTextField
import com.example.ui.theme.Brand
import com.example.ui.theme.GradientBrand
import com.example.ui.theme.LocalAppColors
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeliveryCompaniesScreen(
    lang: AppLanguage,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(40.dp)
                    .background(LocalAppColors.current.surfaceVariant, CircleShape)
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "رجوع",
                    tint = LocalAppColors.current.onBackground,
                    modifier = Modifier.size(24.dp)
                )
            }
            Text(
                text = if (lang == AppLanguage.ARABIC) "شركات التوصيل" else "Delivery Companies",
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                color = LocalAppColors.current.onBackground
            )
            Spacer(modifier = Modifier.size(40.dp))
        }
        Spacer(modifier = Modifier.height(24.dp))
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(100.dp)
                        .background(
                            Brush.radialGradient(colors = listOf(Brand.copy(alpha = 0.2f), Color.Transparent)),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.LocalShipping,
                        contentDescription = "فارغ",
                        tint = Brand,
                        modifier = Modifier.size(48.dp)
                    )
                }
                Text(
                    text = if (lang == AppLanguage.ARABIC) "لا توجد شركات توصيل حالياً" else "No delivery companies yet",
                    color = LocalAppColors.current.onBackground,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (lang == AppLanguage.ARABIC) "سيتم إضافة شركات التوصيل قريباً، يمكنك البحث عنها لاحقاً." else "Delivery companies will be added soon, you can search for them later.",
                    color = LocalAppColors.current.onSurfaceMuted,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    lineHeight = 22.sp
                )
            }
        }
    }
}
