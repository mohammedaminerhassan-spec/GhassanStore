package com.example.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.example.ui.theme.*

// ─── SEARCH BAR ─────────────────────────────────────────
@Composable
fun GsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String = "بحث...",
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text(placeholder, color = LocalAppColors.current.onSurfaceMuted) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = LocalAppColors.current.onSurfaceMuted
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Clear",
                        tint = LocalAppColors.current.onSurfaceMuted
                    )
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = RoundedCornerShape(AppRadius.lg),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = BrandLight,
            unfocusedBorderColor = LocalAppColors.current.border,
            focusedContainerColor = LocalAppColors.current.surface,
            unfocusedContainerColor = LocalAppColors.current.surface,
            focusedTextColor = LocalAppColors.current.onBackground,
            unfocusedTextColor = LocalAppColors.current.onBackground,
            cursorColor = BrandLight
        ),
        singleLine = true
    )
}
// ─── TEXT FIELD COLORS HELPER ───────────────────────────
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun gsTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = BrandLight,
    unfocusedBorderColor = LocalAppColors.current.border,
    focusedLabelColor = BrandLight,
    unfocusedLabelColor = LocalAppColors.current.onSurfaceMuted,
    focusedTextColor = LocalAppColors.current.onBackground,
    unfocusedTextColor = LocalAppColors.current.onBackground,
    cursorColor = BrandLight,
    focusedContainerColor = LocalAppColors.current.surface,
    unfocusedContainerColor = LocalAppColors.current.surface
)
