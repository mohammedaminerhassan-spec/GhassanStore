package com.example.ui.screens
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.autofill.AutofillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.autofillType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalAppColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
private val OtpPurple = Color(0xFF8B5CF6)
private val OtpPurpleDeep = Color(0xFF7C3AED)
fun normalizeMoroccanPhone(raw: String): String = com.example.core.util.normalizeMoroccanPhone(raw)
fun isValidNormalizedPhone(normalized: String): Boolean =
    com.example.core.util.isValidNormalizedPhone(normalized)
@Composable
fun OtpBoxes(
    otp: String,
    onOtpChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    errorTrigger: Int = 0,
    boxSize: Dp = 48.dp,
    autofocus: Boolean = true
) {
    val digits = remember(otp) {
        List(6) { i -> otp.getOrNull(i)?.toString() ?: "" }
    }
    val focusRequesters = remember { List(6) { FocusRequester() } }
    // Focus the first box on entry; previously the user had to tap a box
    // before the keyboard accepted input in both verification flows.
    LaunchedEffect(Unit) {
        if (autofocus) {
            try { focusRequesters.getOrNull(otp.length.coerceAtMost(5))?.requestFocus() } catch (_: Exception) {}
        }
    }
    val shakeX = remember { Animatable(0f) }
    LaunchedEffect(errorTrigger) {
        if (errorTrigger > 0) {
            launch {
                val seq = listOf(-10f, 10f, -6f, 6f, 0f)
                for (x in seq) {
                    shakeX.animateTo(x, animationSpec = tween(60))
                }
            }
        }
    }
    // Digits are read left-to-right even when the app runs in Arabic (RTL);
    // without this the six boxes were mirrored and digit 0 appeared last.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Row(
        modifier = modifier
            .offset { IntOffset(shakeX.value.roundToInt(), 0) }
            .semantics(mergeDescendants = true) {
                contentDescription = "رمز التحقق، تم إدخال ${otp.length} من 6 أرقام"
            }
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        digits.forEachIndexed { index, digit ->
            val isFilled = digit.isNotEmpty()
            var isFocused by remember(index) { mutableStateOf(false) }
            BasicTextField(
                value = digit,
                onValueChange = { v ->
                    if (!enabled) return@BasicTextField
                    val clean = v.filter(Char::isDigit)
                    when {
                        clean.isEmpty() -> {
                            if (index < otp.length) {
                                // A filled box: remove exactly this digit. The
                                // trailing digits keep their order and simply
                                // shift one slot left - no space padding/filtering
                                // that could lose or reorder them.
                                onOtpChange(otp.removeRange(index, index + 1))
                            } else if (index > 0) {
                                focusRequesters[index - 1].requestFocus()
                                if (otp.length == index) onOtpChange(otp.dropLast(1))
                            }
                        }
                        clean.length == 1 -> {
                            val newOtp = if (index < otp.length) {
                                otp.replaceRange(index, index + 1, clean)
                            } else {
                                (otp + clean).take(6)
                            }
                            onOtpChange(newOtp)
                            if (index < 5) focusRequesters[(index + 1).coerceAtMost(newOtp.length)].requestFocus()
                        }
                        else -> {
                            // Paste replaces the segment starting at this box
                            // (tail digits shift right) instead of truncating
                            // everything after the insertion point.
                            val pasted = (otp.take(index) + clean + otp.drop(index)).take(6)
                            onOtpChange(pasted)
                            focusRequesters[pasted.length.coerceAtMost(5)].requestFocus()
                        }
                    }
                },
                modifier = Modifier
                    .size(boxSize)
                    .focusRequester(focusRequesters[index])
                    .semantics { autofillType = AutofillType.Otp }
                    .onFocusChanged { focused ->
                        isFocused = focused.isFocused
                        // Tap-ahead fix: digits always fill from the first
                        // empty box. If the user taps a box beyond the
                        // current length, redirect focus to that first
                        // empty box so the typed digit lands where the
                        // cursor visibly is.
                        if (focused.isFocused && index > otp.length) {
                            try { focusRequesters[otp.length.coerceAtMost(5)].requestFocus() } catch (_: Exception) {}
                        }
                    },
                textStyle = TextStyle(
                    color = LocalAppColors.current.onSurface,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                ),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                enabled = enabled,
                cursorBrush = SolidColor(OtpPurple),
                decorationBox = { inner ->
                    Box(
                        modifier = Modifier
                            .size(boxSize)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (isFilled) OtpPurple.copy(alpha = 0.22f) else LocalAppColors.current.surface
                            )
                            .border(
                                width = if (isFocused || isFilled) 1.6.dp else 1.dp,
                                color = if (isFocused || isFilled) OtpPurple else LocalAppColors.current.border,
                                shape = RoundedCornerShape(14.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (digit.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(LocalAppColors.current.onSurfaceMuted.copy(alpha = 0.5f))
                            )
                        }
                        // Compose the real text field so the cursor renders
                        // and typed digits use the field's textStyle; the
                        // previous decoration ignored `inner` entirely.
                        inner()
                    }
                }
            )
        }
    }
    }
}
@Composable
fun OtpResendRow(
    secondsLeft: Int,
    isLoading: Boolean,
    onResend: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                color = OtpPurple.copy(alpha = 0.8f),
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "جاري الإرسال...",
                color = LocalAppColors.current.onSurfaceMuted,
                fontSize = 13.sp
            )
        } else if (secondsLeft > 0) {
            Text(
                text = "إعادة الإرسال بعد ${secondsLeft} ث",
                color = LocalAppColors.current.onSurfaceMuted,
                fontSize = 13.sp
            )
        } else {
            Text(
                text = "إعادة إرسال الرمز",
                color = OtpPurple,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onResend() }
            )
        }
    }
    Spacer(Modifier.height(4.dp))
}
