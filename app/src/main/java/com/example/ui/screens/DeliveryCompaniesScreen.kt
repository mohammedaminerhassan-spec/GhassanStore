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
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    onBack: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var isSearchFocused by remember { mutableStateOf(false) }

    // Dummy data to simulate google-like search autocomplete
    val allCompanies = listOf<String>() // Currently empty as requested
    val filteredSuggestions by remember(searchQuery) {
        derivedStateOf {
            if (searchQuery.isBlank()) emptyList()
            else allCompanies.filter { it.contains(searchQuery, ignoreCase = true) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        // Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .statusBarsPadding(),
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
                    contentDescription = "Back", 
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

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Language Toggle
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(LocalAppColors.current.surfaceVariant)
                        .clickable {
                            val newLang = if (lang == AppLanguage.ARABIC) AppLanguage.FRENCH else AppLanguage.ARABIC
                            onLanguageChange(newLang)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (lang == AppLanguage.ARABIC) "AR" else "FR",
                        fontWeight = FontWeight.Bold,
                        color = LocalAppColors.current.onBackground,
                        fontSize = 12.sp
                    )
                }

                // Theme Toggle
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(LocalAppColors.current.surfaceVariant)
                        .clickable { onToggleTheme() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isDarkTheme) Icons.Default.LightMode else Icons.Default.DarkMode,
                        contentDescription = "Toggle Theme",
                        tint = LocalAppColors.current.onBackground,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Search Bar
        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            GsTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = if (lang == AppLanguage.ARABIC) "ابحث عن شركة التوصيل..." else "Search for delivery company...",
                leadingIcon = Icons.Default.Search,
                trailingIcon = if (searchQuery.isNotEmpty()) Icons.Default.Close else null,
                trailingIconOnClick = { searchQuery = "" },
                singleLine = true
            )
        }

        // Search Suggestions (Google-like Autocomplete)
        AnimatedVisibility(
            visible = isSearchFocused || filteredSuggestions.isNotEmpty(),
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            if (filteredSuggestions.isNotEmpty()) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = LocalAppColors.current.surface),
                    shape = RoundedCornerShape(AppRadius.lg),
                    border = BorderStroke(1.dp, LocalAppColors.current.border)
                ) {
                    Column {
                        filteredSuggestions.forEach { suggestion ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { searchQuery = suggestion; isSearchFocused = false }
                                    .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.md),
                                horizontalArrangement = Arrangement.spacedBy(AppSpacing.md),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Search, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(16.dp))
                                Text(text = suggestion, style = MaterialTheme.typography.bodyMedium, color = LocalAppColors.current.onSurface)
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Empty State content (Since list is currently empty)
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
                        contentDescription = "Empty", 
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
