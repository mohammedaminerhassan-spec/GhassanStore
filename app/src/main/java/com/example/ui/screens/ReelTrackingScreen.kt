package com.example.ui.screens
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.ReelViewModel
import com.example.ui.viewmodel.ShopViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReelTrackingScreen(
    reelId: String,
    viewModel: ShopViewModel,
    reelViewModel: ReelViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(),
    onDone: () -> Unit,
    onBack: () -> Unit,
    onOpenReel: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val reelUploadState by viewModel.reelUploadState.collectAsStateWithLifecycle()
    // remember(): observeReelById creates a NEW Room Flow per call, so
    // collecting it unremembered restarted the query on every recomposition
    // (the same bug already fixed in ExploreScreen).
    val directReel by remember(reelId) { viewModel.observeReelById(reelId) }.collectAsStateWithLifecycle(initialValue = null)
    val reels by reelViewModel.reels.collectAsStateWithLifecycle()
    val reel = remember(directReel, reels, reelId) { directReel ?: reels.find { it.id == reelId } }
var editTitle by rememberSaveable { mutableStateOf("") }
    var editDesc by rememberSaveable { mutableStateOf("") }
    var editHashtags by rememberSaveable { mutableStateOf("") }
    var isSaving by remember { mutableStateOf(false) }
    var savedOnce by rememberSaveable { mutableStateOf(false) }
    var initializedFor by rememberSaveable { mutableStateOf<String?>(null) }
    var titleEdited by rememberSaveable(reelId) { mutableStateOf(false) }
    var descEdited by rememberSaveable(reelId) { mutableStateOf(false) }
    var hashtagsEdited by rememberSaveable(reelId) { mutableStateOf(false) }
    var dirtySinceSave by rememberSaveable(reelId) { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    LaunchedEffect(reelId, reel?.id, reel?.description) {
        val current = reel ?: return@LaunchedEffect
        // The stored description is "<title>\n<description>\n<hashtags>".
        val parts = current.description.split("\n")
        val hasHashtags = parts.size >= 2 && parts.last().trimStart().startsWith("#")
        val body = if (hasHashtags) parts.dropLast(1) else parts
        val parsedHashtags = if (hasHashtags) parts.last().trim() else ""
        val firstLine = body.firstOrNull()?.trim().orEmpty()
        val remainder = body.drop(1).joinToString("\n").trim()
        if (initializedFor == reelId) {
            // Re-init only fields the user hasn't touched, so a fresher
            // server copy arriving after first load refreshes untouched
            // fields instead of being silently overwritten on next save.
            if (!titleEdited) editTitle = firstLine
            if (!descEdited) editDesc = remainder
            if (!hashtagsEdited) editHashtags = parsedHashtags
            return@LaunchedEffect
        }
        editTitle = firstLine
        editDesc = remainder
        editHashtags = parsedHashtags
        initializedFor = reelId
    }
    val hasRemoteVideo = remember(reel) {
        reel?.videoUri?.startsWith("http://") == true || reel?.videoUri?.startsWith("https://") == true
    }
    // Upload state is a single global flow: ignore states belonging to a
    // different reel (previously reel B could show reel A's failure).
    val scopedUploadState = reelUploadState?.takeIf { it.reelId == reelId }
    // The upload state is cleared once the worker finishes, which used to make
    // the progress card flip back to 0% two seconds after a successful upload.
    var uploadCompleted by rememberSaveable(reelId) { mutableStateOf(false) }
    LaunchedEffect(scopedUploadState?.isDone) {
        if (scopedUploadState?.isDone == true) uploadCompleted = true
    }
    val uploaded = remember(reel, scopedUploadState, uploadCompleted) {
        when {
            scopedUploadState?.hasFailed == true -> false
            scopedUploadState?.isDone == true -> true
            uploadCompleted -> true
            scopedUploadState == null && reel != null -> reel.isVisible || hasRemoteVideo
            else -> false
        }
    }
    val progress = if (uploaded) 1f else (scopedUploadState?.progress?.coerceIn(0f, 1f) ?: 0f)
    val isDone = uploaded
    val hasFailed = scopedUploadState?.hasFailed == true
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(80); visible = true }
    Scaffold(
        containerColor = LocalAppColors.current.background,
        topBar = {
            ReelTrackingTopBar(onBack = onBack, isDone = isDone, hasFailed = hasFailed)
        },
        bottomBar = {
            ReelTrackingSaveBar(
                isSaving = isSaving,
                savedOnce = savedOnce,
                onSave = {
                    if (editTitle.isBlank()) {
                        Toast.makeText(context, "اكتب عنواناً أولاً", Toast.LENGTH_SHORT).show()
                        return@ReelTrackingSaveBar
                    }
                    val r = reel
                    if (r == null) {
                        Toast.makeText(context, "الريل مازال ما تحمّلش، عاود من بعد", Toast.LENGTH_SHORT).show()
                        return@ReelTrackingSaveBar
                    }
                    val newDesc = buildString {
                        append(editTitle.trim())
                        if (editDesc.isNotBlank() && editDesc.trim() != editTitle.trim()) {
                            append("\n").append(editDesc.trim())
                        }
                        if (editHashtags.isNotBlank()) {
                            append("\n").append(editHashtags.trim())
                        }
                    }
                    isSaving = true
                    reelViewModel.updateReelDescription(r.id, newDesc) { ok ->
                        isSaving = false
                        savedOnce = ok
                        if (ok) dirtySinceSave = false
                        Toast.makeText(
                            context,
                            if (ok) "تم حفظ التعديلات ✓" else "تعذر حفظ التعديلات، حاول مرة أخرى",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onDone = {
                    if (dirtySinceSave) showDiscardConfirm = true else onDone()
                }
            )
        }
    ) { padding ->
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(350)) + slideInVertically(tween(350)) { it / 8 }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Spacer(Modifier.height(4.dp))
                UploadProgressCard(
                    progress = progress,
                    isDone = isDone,
                    hasFailed = hasFailed,
                    onRetry = { reelViewModel.retryReelUpload(reelId) }
                )
                reel?.let { r ->
                    ReelPreviewInfoCard(
                        reel = r,
                        onClick = onOpenReel?.let { open -> { open(r.id) } }
                    )
                }
                TrackingEditorCard(
                    editTitle = editTitle,
                    onTitleChange = {
                        editTitle = it
                        titleEdited = true
                        dirtySinceSave = true
                    },
                    editDesc = editDesc,
                    onDescChange = {
                        editDesc = it
                        descEdited = true
                        dirtySinceSave = true
                    },
                    editHashtags = editHashtags,
                    onHashtagsChange = {
                        editHashtags = it
                        hashtagsEdited = true
                        dirtySinceSave = true
                    },
                    savedOnce = savedOnce,
                    enabled = reel != null
                )
                Spacer(Modifier.height(100.dp))
            }
        }
    }
    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text("تجاهل التعديلات؟") },
            text = { Text("لديك تعديلات غير محفوظة على العنوان أو الوصف. الخروج الآن سيتجاهلها.") },
            confirmButton = {
                Button(onClick = {
                    showDiscardConfirm = false
                    onDone()
                }) { Text("تجاهل والخروج") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) { Text("البقاء") }
            }
        )
    }
}
@Composable
private fun UploadingDot() {
    // Created only while an upload is actually in progress, so no animation
    // keeps running when the screen is idle or the upload finished/failed.
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 0.5f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulsed"
    )
    Box(modifier = Modifier.size(8.dp).background(Color(0xFF22D3EE).copy(alpha = pulse), CircleShape))
}
@Composable
private fun ReelTrackingTopBar(onBack: () -> Unit, isDone: Boolean, hasFailed: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(
                        LocalAppColors.current.background,
                        LocalAppColors.current.background.copy(alpha = 0.6f),
                        Color.Transparent
                    )
                )
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp).background(LocalAppColors.current.surfaceVariant, CircleShape).border(1.dp, LocalAppColors.current.border, CircleShape)
            ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع", tint = LocalAppColors.current.onBackground) }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("متابعة الريلز", fontWeight = FontWeight.Black, fontSize = 20.sp, color = LocalAppColors.current.onBackground)
                    if (!isDone && !hasFailed) {
                        UploadingDot()
                    }
                }
                Text(
                    text = when { hasFailed -> "فشل الرفع — تحقق من الاتصال"; isDone -> "تم الرفع — عدّل التفاصيل وانتهِ"; else -> "جاري الرفع — يمكنك التعديل الآن" },
                    fontSize = 12.sp,
                    color = when {
                        hasFailed -> Color(0xFFEF4444)
                        isDone -> Color(0xFF22C55E)
                        else -> LocalAppColors.current.onSurfaceMuted
                    },
                    maxLines = 1
                )
            }
            Box(
                modifier = Modifier.size(42.dp).background(
                    when { hasFailed -> Brush.linearGradient(listOf(Color(0xFFEF4444), Color(0xFFDC2626))); isDone -> Brush.linearGradient(listOf(Color(0xFF22C55E), Color(0xFF16A34A))); else -> Brush.linearGradient(GradientBrand) },
                    CircleShape
                ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when { hasFailed -> Icons.Default.ErrorOutline; isDone -> Icons.Default.CheckCircle; else -> Icons.Default.Upload },
                    contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}
@Composable
private fun UploadProgressCard(
    progress: Float,
    isDone: Boolean,
    hasFailed: Boolean,
    onRetry: (() -> Unit)? = null
) {
    val animatedProgress by animateFloatAsState(targetValue = progress, animationSpec = tween(600, easing = FastOutSlowInEasing), label = "progress")
    Column(
        modifier = Modifier.fillMaxWidth().shadow(6.dp, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp))
            .background(LocalAppColors.current.surface).border(1.dp, LocalAppColors.current.border.copy(alpha = 0.5f), RoundedCornerShape(20.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier.size(46.dp).background(
                    when { hasFailed -> Color(0xFFEF4444).copy(alpha = 0.15f); isDone -> Color(0xFF22C55E).copy(alpha = 0.12f); else -> BrandLight.copy(alpha = 0.12f) },
                    CircleShape
                ),
                contentAlignment = Alignment.Center
            ) {
                if (!isDone && !hasFailed) {
                    CircularProgressIndicator(progress = { animatedProgress }, modifier = Modifier.size(30.dp), color = BrandLight, trackColor = BrandLight.copy(alpha = 0.15f), strokeWidth = 3.dp)
                } else {
                    Icon(imageVector = if (isDone) Icons.Default.CloudDone else Icons.Default.CloudOff, contentDescription = null, tint = if (isDone) Color(0xFF22C55E) else Color(0xFFEF4444), modifier = Modifier.size(26.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when { hasFailed -> "فشل الرفع"; isDone -> "تم الرفع إلى السحابة بنجاح ✓"; else -> "جاري الرفع إلى السحابة..." },
                    fontWeight = FontWeight.Bold, fontSize = 15.sp, color = LocalAppColors.current.onBackground
                )
                Text(
                    text = when { hasFailed -> "تحقق من الاتصال واضغط إعادة المحاولة"; isDone -> "الريلز متاح الآن بسرعة عالية"; else -> "${(animatedProgress * 100).toInt()}% مكتمل" },
                    fontSize = 12.sp, color = LocalAppColors.current.onSurfaceMuted
                )
            }
        }
        if (hasFailed && onRetry != null) {
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(containerColor = BrandLight),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(42.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color.White)
                Spacer(Modifier.width(8.dp))
                Text("إعادة محاولة الرفع الآن", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
            }
        }
        if (!isDone && !hasFailed) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = BrandLight, trackColor = LocalAppColors.current.border
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    listOf("ضغط" to 0.45f, "رفع" to 0.85f, "تأكيد" to 1f).forEach { (label, threshold) ->
                        val reached = progress >= threshold
                        Text(text = if (reached) "✓ $label" else label, fontSize = 10.sp,
                            color = if (reached) Color(0xFF22C55E) else LocalAppColors.current.onSurfaceMuted,
                            fontWeight = if (reached) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}
@Composable
private fun ReelPreviewInfoCard(reel: com.example.data.database.ReelEntity, onClick: (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp))
            .background(LocalAppColors.current.surface).border(1.dp, LocalAppColors.current.border.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
            .then(
                if (onClick != null) Modifier
                    .semantics {
                        role = androidx.compose.ui.semantics.Role.Button
                        contentDescription = "فتح الريلز"
                    }
                    .clickable { onClick() }
                else Modifier
            )
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF1A1A2E)), contentAlignment = Alignment.Center) {
            if (reel.thumbnailUri.isNotBlank()) {
                AsyncImage(model = rememberThumbRequest(reel.thumbnailUri, 240), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(Icons.Default.VideoLibrary, null, tint = BrandLight, modifier = Modifier.size(30.dp))
            }
            Box(modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).size(22.dp).background(BrandLight.copy(alpha = 0.9f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("العنوان", fontSize = 10.sp, color = LocalAppColors.current.onSurfaceMuted)
            Text(
                reel.description.lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: "ريلز بدون عنوان",
                fontSize = 12.sp, fontWeight = FontWeight.Bold, color = BrandLight,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Default.Visibility, null, tint = LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(12.dp))
                    Text("${reel.viewsCount}", fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Default.Favorite, null, tint = Color(0xFFEF4444), modifier = Modifier.size(12.dp))
                    Text("${reel.likesCount}", fontSize = 11.sp, color = LocalAppColors.current.onSurfaceMuted)
                }
                if (reel.productId.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(Icons.Default.Link, null, tint = Color(0xFF22C55E), modifier = Modifier.size(12.dp))
                        Text("منتج مربوط", fontSize = 11.sp, color = Color(0xFF22C55E))
                    }
                }
            }
        }
    }
}
@Composable
private fun TrackingEditorCard(
    editTitle: String, onTitleChange: (String) -> Unit,
    editDesc: String, onDescChange: (String) -> Unit,
    editHashtags: String, onHashtagsChange: (String) -> Unit,
    savedOnce: Boolean,
    enabled: Boolean = true
) {
    Column(
        modifier = Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp))
            .background(LocalAppColors.current.surface).border(1.dp, LocalAppColors.current.border.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            .alpha(if (enabled) 1f else 0.55f)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(modifier = Modifier.size(32.dp).background(Brush.linearGradient(GradientBrand), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Edit, null, tint = Color.White, modifier = Modifier.size(16.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("تعديل التفاصيل", fontWeight = FontWeight.Black, fontSize = 16.sp, color = LocalAppColors.current.onBackground)
                Text("العنوان والوصف والهاشتاقات", fontSize = 12.sp, color = LocalAppColors.current.onSurfaceMuted)
            }
            if (savedOnce) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF22C55E), modifier = Modifier.size(14.dp))
                    Text("محفوظ", fontSize = 11.sp, color = Color(0xFF22C55E))
                }
            }
        }
        HorizontalDivider(color = LocalAppColors.current.border.copy(alpha = 0.4f), thickness = 0.5.dp)
        GsTextField(value = editTitle, onValueChange = if (enabled) onTitleChange else ({ _ -> }), label = "عنوان الريلز", placeholder = "مثال: أجمل قفطان لموسم 2026", leadingIcon = Icons.Default.Title)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("الوصف", fontSize = 12.sp, color = LocalAppColors.current.onSurfaceMuted, fontWeight = FontWeight.Medium)
            OutlinedTextField(
                value = editDesc, onValueChange = onDescChange, enabled = enabled,
                placeholder = { Text("اكتب وصفاً جذاباً...", color = LocalAppColors.current.onSurfaceMuted) },
                modifier = Modifier.fillMaxWidth().height(110.dp),
                shape = RoundedCornerShape(AppRadius.md),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = BrandLight, unfocusedBorderColor = LocalAppColors.current.border, focusedTextColor = LocalAppColors.current.onBackground, unfocusedTextColor = LocalAppColors.current.onBackground, cursorColor = BrandLight, focusedContainerColor = LocalAppColors.current.surface, unfocusedContainerColor = LocalAppColors.current.surface),
                maxLines = 5
            )
        }
        GsTextField(value = editHashtags, onValueChange = if (enabled) onHashtagsChange else ({ _ -> }), label = "الهاشتاقات", placeholder = "#GhassanStore #المغرب", leadingIcon = Icons.Default.Tag)
    }
}
@Composable
private fun ReelTrackingSaveBar(isSaving: Boolean, savedOnce: Boolean, onSave: () -> Unit, onDone: () -> Unit) {
    Surface(color = LocalAppColors.current.background.copy(alpha = 0.97f), tonalElevation = 8.dp, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = onSave,
                modifier = Modifier.weight(1f).height(54.dp).shadow(6.dp, RoundedCornerShape(16.dp), spotColor = BrandLight.copy(alpha = 0.4f)),
                colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
                contentPadding = PaddingValues(), shape = RoundedCornerShape(16.dp), enabled = !isSaving
            ) {
                Box(modifier = Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xFF7C3AED), BrandLight)), RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                    if (isSaving) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), color = Color.White, strokeWidth = 2.5.dp)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.Save, null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Text(if (savedOnce) "تحديث" else "حفظ التعديلات", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                }
            }
            Button(
                onClick = onDone,
                modifier = Modifier.weight(1f).height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (savedOnce) Color(0xFF22C55E).copy(alpha = 0.15f) else LocalAppColors.current.surfaceVariant),
                shape = RoundedCornerShape(16.dp),
                border = androidx.compose.foundation.BorderStroke(1.5.dp, if (savedOnce) Color(0xFF22C55E) else LocalAppColors.current.border)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.Done, null, tint = if (savedOnce) Color(0xFF22C55E) else LocalAppColors.current.onSurfaceMuted, modifier = Modifier.size(18.dp))
                    Text("انتهاء", color = if (savedOnce) Color(0xFF22C55E) else LocalAppColors.current.onSurfaceMuted, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }
    }
}
