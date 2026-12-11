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
// GradientBackground/SectionHeader deleted: grep-zero callers
// (SettingsScreen has its own private SectionHeader).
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
                        contentDescription = "رجوع",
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
@Composable
fun Modifier.gradientTopBarBackground(): Modifier = this.then(
    Modifier.background(
        Brush.verticalGradient(listOf(LocalAppColors.current.surface, LocalAppColors.current.background))
    )
)
// GsBottomSheet (Layouts copy) deleted: duplicate of the MaterialComponents
// one (also deleted); grep-zero callers for both.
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
