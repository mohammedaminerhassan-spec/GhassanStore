package com.example.ui.navigation.components

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.ui.navigation.Screen
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddProductBottomSheet(
    navController: NavHostController,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LocalAppColors.current.surface,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 4.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(LocalAppColors.current.borderBright)
            )
        },
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 280.dp)
                .padding(horizontal = 20.dp)
                .padding(bottom = 40.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("إضافة", fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, color = LocalAppColors.current.onBackground)
            Spacer(Modifier.height(4.dp))
            var productButtonVisible by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(100); productButtonVisible = true }
            AnimatedVisibility(
                visible = productButtonVisible,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn() + scaleIn(initialScale = 0.9f)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .shadow(8.dp, RoundedCornerShape(20.dp), ambientColor = BrandLight.copy(0.3f))
                        .clip(RoundedCornerShape(20.dp))
                        .background(Brush.linearGradient(GradientBrand))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            onDismiss()
                            navController.navigate(Screen.AddProduct.route) { launchSingleTop = true }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Box(modifier = Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.AddBox, null, tint = Color.White, modifier = Modifier.size(26.dp))
                        }
                        Column {
                            Text("إضافة منتج", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = Color.White)
                            Text("نشر منتج جديد في متجرك", fontSize = 12.sp, color = Color.White.copy(alpha = 0.8f))
                        }
                    }
                }
            }
            var reelButtonVisible by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(250); reelButtonVisible = true }
            AnimatedVisibility(
                visible = reelButtonVisible,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn() + scaleIn(initialScale = 0.9f)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .shadow(8.dp, RoundedCornerShape(20.dp), ambientColor = Color(0xFF6366F1).copy(0.3f))
                        .clip(RoundedCornerShape(20.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFF6366F1), Color(0xFF8B5CF6))))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            onDismiss()
                            navController.navigate(Screen.ReelEditor.route) { launchSingleTop = true }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Box(modifier = Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.VideoLibrary, null, tint = Color.White, modifier = Modifier.size(26.dp))
                        }
                        Column {
                            Text("رفع الريلز", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = Color.White)
                            Text("شارك فيديو قصير مع جمهورك", fontSize = 12.sp, color = Color.White.copy(alpha = 0.8f))
                        }
                    }
                }
            }
        }
    }
}
