package com.example.ui.components
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.onFocusEvent
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*
@Composable
fun GsCard(
    modifier: Modifier = Modifier,
    containerColor: Color = LocalAppColors.current.surface,
    contentColor: Color = LocalAppColors.current.onSurface,
    shape: Shape = RoundedCornerShape(AppRadius.lg),
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor),
        shape = shape,
        content = content
    )
}
@Composable
fun GsButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    text: String,
    icon: ImageVector? = null,
    colors: ButtonColors = ButtonDefaults.buttonColors(containerColor = Brand, contentColor = Color.White),
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(AppRadius.md)
) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().height(52.dp),
        colors = colors,
        enabled = enabled,
        shape = shape
    ) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            icon?.let {
                Icon(imageVector = it, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text = text, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}
@Composable
fun GsOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    text: String,
    icon: ImageVector? = null,
    colors: ButtonColors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Brand),
    enabled: Boolean = true,
    borderColor: Color = Brand,
    shape: Shape = RoundedCornerShape(AppRadius.md)
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().height(52.dp),
        colors = colors,
        enabled = enabled,
        shape = shape,
        border = BorderStroke(1.5.dp, borderColor)
    ) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            icon?.let {
                Icon(imageVector = it, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text = text, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}
/**
 * Shared text-field colour scheme, extracted from GsTextField so raw
 * OutlinedTextField usages (AddProductScreen, ContentManagementScreen) match the
 * rest of the design system instead of falling back to the Material defaults.
 * Referenced at 5 call sites but previously never declared, which broke the
 * build.
 */
@Composable
fun gsTextFieldColors(isError: Boolean = false): TextFieldColors =
    OutlinedTextFieldDefaults.colors(
        focusedBorderColor = if (isError) Error else Brand,
        unfocusedBorderColor = if (isError) Error else LocalAppColors.current.border,
        errorBorderColor = Error,
        focusedLabelColor = if (isError) Error else Brand,
        unfocusedLabelColor = if (isError) Error else LocalAppColors.current.onSurfaceMuted,
        errorLabelColor = Error,
        focusedTextColor = LocalAppColors.current.onBackground,
        unfocusedTextColor = LocalAppColors.current.onBackground,
        errorTextColor = Error,
        cursorColor = Brand,
        focusedContainerColor = LocalAppColors.current.surface,
        unfocusedContainerColor = LocalAppColors.current.surface,
        errorContainerColor = LocalAppColors.current.surface,
        focusedLeadingIconColor = Brand,
        unfocusedLeadingIconColor = LocalAppColors.current.onSurfaceMuted,
        focusedTrailingIconColor = LocalAppColors.current.onSurfaceMuted,
        unfocusedTrailingIconColor = LocalAppColors.current.onSurfaceMuted
    )
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GsTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    trailingIconOnClick: (() -> Unit)? = null,
    isError: Boolean = false,
    errorText: String? = null,
    singleLine: Boolean = true,
    isPassword: Boolean = false,
    // The field used to hard-code height(56.dp), which silently clamped every
    // caller that asked for a taller box: the multi-line product description
    // rendered as a single 56 dp line. Callers now express the minimum
    // height they need and the field grows.
    minHeight: androidx.compose.ui.unit.Dp = 56.dp,
    maxLines: Int = 1,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default
) {
    // Scroll the focused field above the keyboard (WhatsApp-style): without
    // bringIntoView, imePadding alone leaves the field hidden under the IME.
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth().heightIn(min = minHeight)
            .bringIntoViewRequester(bringIntoViewRequester)
            .onFocusEvent { if (it.isFocused) scope.launch { try { bringIntoViewRequester.bringIntoView() } catch (_: Exception) {} } },
        label = label?.let { { Text(text = it, color = LocalAppColors.current.onSurfaceMuted, fontSize = 13.sp) } },
        placeholder = placeholder?.let { { Text(text = it, color = LocalAppColors.current.onSurfaceMuted.copy(alpha = 0.6f)) } },
        leadingIcon = leadingIcon?.let { { Icon(imageVector = it, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted) } },
        trailingIcon = trailingIcon?.let { {
            Icon(imageVector = it, contentDescription = null, tint = LocalAppColors.current.onSurfaceMuted,
                modifier = Modifier.fillMaxSize().clickable { trailingIconOnClick?.invoke() })
        } },
        isError = isError,
        singleLine = singleLine,
        // The error message was accepted as a parameter but never rendered,
        // so every caller that passed one showed a red border and nothing else.
        supportingText = errorText?.let { { Text(text = it, fontSize = 12.sp) } },
        maxLines = if (singleLine) 1 else maxLines,
        visualTransformation = if (isPassword) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = keyboardOptions,
        colors = gsTextFieldColors(isError),
        shape = RoundedCornerShape(AppRadius.md)
    )
}
@Composable
fun GsChip(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    icon: ImageVector? = null,
    closable: Boolean = false
) {
    FilterChip(
        selected = selected,
        onClick = onClick ?: {},
        // 48dp minimum touch target (was a fixed 36dp, below Material guidance)
        modifier = modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp),
        label = { Text(text = text, fontSize = 13.sp, fontWeight = FontWeight.Medium) },
        leadingIcon = icon?.let { { Icon(imageVector = it, contentDescription = null, modifier = Modifier.size(18.dp)) } },
        trailingIcon = if (closable) {{ Icon(imageVector = Icons.Default.Close, contentDescription = "إزالة", modifier = Modifier.size(18.dp)) }} else null,
        shape = RoundedCornerShape(50)
    )
}
@Composable
fun GsDivider(
    modifier: Modifier = Modifier,
    color: Color = LocalAppColors.current.border,
    thickness: Dp = 1.dp
) {
    HorizontalDivider(
        modifier = modifier.fillMaxWidth(),
        color = color,
        thickness = thickness
    )
}
@Composable
fun GsIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector,
    contentDescription: String? = null,
    tint: Color = LocalAppColors.current.onSurface,
    containerColor: Color = LocalAppColors.current.surfaceVariant,
    shape: Shape = CircleShape,
    size: Dp = 48.dp,
    badge: Int? = null
) {
    Box(modifier = modifier) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(size).background(containerColor, shape)
        ) {
            Icon(imageVector = icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(size * 0.5f))
        }
        if (badge != null && badge > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(16.dp)
                    .background(Error, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (badge > 9) "9+" else badge.toString(),
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
@Composable
fun GsFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector,
    contentDescription: String,
    containerColor: Color = Brand,
    contentColor: Color = Color.White,
    shape: Shape = RoundedCornerShape(16.dp)
) {
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier,
        containerColor = containerColor,
        contentColor = contentColor,
        shape = shape
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription, modifier = Modifier.size(24.dp))
    }
}
@OptIn(ExperimentalMaterial3Api::class)
/**
 * Themed bottom sheet.
 *
 * The `onDismissRequest` was hard-coded to `{}`, which meant the sheet could
 * not be closed by a swipe-down or by the back gesture. It is now a required
 * parameter, exactly like the other GsBottomSheet in Layouts.kt.
 */
@Composable
fun GsBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    modifier: Modifier = Modifier,
    containerColor: Color = LocalAppColors.current.surface,
    contentColor: Color = LocalAppColors.current.onSurface,
    shape: Shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = containerColor,
        contentColor = contentColor,
        shape = shape,
        modifier = modifier,
        content = content
    )
}
