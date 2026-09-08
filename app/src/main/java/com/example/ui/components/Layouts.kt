package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.*

// ─── BRAND GRADIENT BACKGROUND ──────────────────────────
@Composable
fun GradientBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = modifier.background(
            Brush.radialGradient(
                colors = listOf(
                    Color(0xFF1A0A3D),
                    LocalAppColors.current.background
                ),
                radius = 800f
            )
        ),
        content = content
    )
}

// ─── SECTION HEADER ─────────────────────────────────────
@Composable
fun SectionHeader(
    title: String,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = LocalAppColors.current.onBackground
        )
        if (actionText != null && onAction != null) {
            Text(
                text = actionText,
                style = MaterialTheme.typography.labelMedium,
                color = BrandLight,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onAction() }
            )
        }
    }
}

// ─── TOP APP BAR ────────────────────────────────────────
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GsTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    TopAppBar(
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = LocalAppColors.current.onBackground
            )
        },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = LocalAppColors.current.onBackground
                    )
                }
            }
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = LocalAppColors.current.background,
            titleContentColor = LocalAppColors.current.onBackground,
            actionIconContentColor = LocalAppColors.current.onBackground
        )
    )
}

// ─── GRADIENT TOP BAR BACKGROUND ────────────────────────
@Composable
fun Modifier.gradientTopBarBackground(): Modifier = this.then(
    Modifier.background(
        Brush.verticalGradient(listOf(LocalAppColors.current.surface, LocalAppColors.current.background))
    )
)

// ─── BOTTOM SHEET WRAPPER ───────────────────────────────
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GsBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = LocalAppColors.current.surface,
        contentColor = LocalAppColors.current.onBackground,
        dragHandle = { BottomSheetDefaults.DragHandle(color = LocalAppColors.current.border) },
        shape = RoundedCornerShape(topStart = AppRadius.xl, topEnd = AppRadius.xl)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.md)
                .padding(bottom = AppSpacing.xl),
            content = content
        )
    }
}

// GsDivider moved to MaterialComponents.kt

// ─── BADGE ──────────────────────────────────────────────
@Composable
fun GsBadge(
    text: String,
    color: Color = BrandLight,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .background(color.copy(alpha = 0.15f), RoundedCornerShape(AppRadius.xs))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(AppRadius.xs))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold
        )
    }
}
