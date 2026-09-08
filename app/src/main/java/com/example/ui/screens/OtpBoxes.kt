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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val OtpPurple = Color(0xFF8B5CF6)
private val OtpPurpleDeep = Color(0xFF7C3AED)
private val OtpBoxBg = Color(0x35000000)

// ─────────────────────────────────────────────────────────────
// Phone helpers (Morocco): 06/07 → +2126/+2127, keep +212 as-is.
// Same package as LoginScreen/ForgotPasswordFlow → no import needed.
// ─────────────────────────────────────────────────────────────
fun isEmailIdentifier(input: String): Boolean = input.trim().contains('@')

fun isPhoneIdentifier(input: String): Boolean {
    val t = input.trim()
    return t.isNotEmpty() && !t.contains('@')
}

fun normalizeMoroccanPhone(raw: String): String {
    var p = raw.trim().replace(Regex("[\\s\\-()]+"), "")
    if (p.isEmpty()) return p
    if (p.startsWith("+212")) return p
    if (p.startsWith("00212")) return "+" + p.removePrefix("00")
    if (p.startsWith("212") && p.length in 12..13) return "+$p"
    if ((p.startsWith("06") || p.startsWith("07")) && p.length == 10) {
        return "+212" + p.substring(1)
    }
    if (p.length == 9 && (p.startsWith("6") || p.startsWith("7"))) {
        return "+212$p"
    }
    return p
}

fun isValidNormalizedPhone(normalized: String): Boolean {
    // +212 + 9 digits = 13 chars (+2126XXXXXXXX)
    if (!normalized.startsWith("+212")) return false
    val rest = normalized.removePrefix("+212")
    return rest.length == 9 && rest.all(Char::isDigit) && (rest.startsWith("6") || rest.startsWith("7"))
}

// ─────────────────────────────────────────────────────────────
// OtpBoxes: beautiful 6-box input (wa3ra, salissa).
// 6 TextFields 48dp, auto-advance focus, numeric keyboard, error shake.
// errorTrigger: increment to trigger shake animation.
// ─────────────────────────────────────────────────────────────
@Composable
fun OtpBoxes(
    otp: String,
    onOtpChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    errorTrigger: Int = 0,
    boxSize: Dp = 48.dp
) {
    val digits = remember(otp) {
        List(6) { i -> otp.getOrNull(i)?.toString() ?: "" }
    }
    val focusRequesters = remember { List(6) { FocusRequester() } }
    val shakeX = remember { Animatable(0f) }

    LaunchedEffect(errorTrigger) {
        if (errorTrigger > 0) {
            launch {
                // shake: 0 → -10 → 10 → -6 → 6 → 0
                val seq = listOf(-10f, 10f, -6f, 6f, 0f)
                for (x in seq) {
                    shakeX.animateTo(x, animationSpec = tween(60))
                }
            }
        }
    }

    Row(
        modifier = modifier
            .offset { IntOffset(shakeX.value.roundToInt(), 0) }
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
                    if (clean.isEmpty()) {
                        // backspace on empty box → move to previous
                        if (digit.isEmpty() && index > 0) {
                            focusRequesters[index - 1].requestFocus()
                            if (otp.length == index) {
                                onOtpChange(otp.dropLast(1))
                            }
                        } else {
                            val newOtp = otp.toCharArray().toMutableList()
                            if (index < newOtp.size) {
                                newOtp.removeAt(index)
                                onOtpChange(newOtp.joinToString(""))
                            }
                        }
                    } else if (clean.length == 1) {
                        val chars = otp.toCharArray().toMutableList()
                        while (chars.size < 6) chars.add(' ')
                        chars[index] = clean[0]
                        onOtpChange(chars.joinToString("").trim().filter(Char::isDigit).take(6))
                        if (index < 5) focusRequesters[index + 1].requestFocus()
                    } else {
                        // paste of several digits → distribute
                        val pasted = (otp.take(index) + clean).filter(Char::isDigit).take(6)
                        onOtpChange(pasted)
                        val next = (pasted.length).coerceAtMost(5)
                        focusRequesters[next].requestFocus()
                    }
                },
                modifier = Modifier
                    .size(boxSize)
                    .focusRequester(focusRequesters[index])
                    .onFocusChanged { isFocused = it.isFocused },
                textStyle = TextStyle(
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                ),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                singleLine = true,
                enabled = enabled,
                cursorBrush = SolidColor(OtpPurple),
                decorationBox = { _ ->
                    Box(
                        modifier = Modifier
                            .size(boxSize)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (isFilled) OtpPurple.copy(alpha = 0.22f) else OtpBoxBg
                            )
                            .border(
                                width = if (isFocused || isFilled) 1.6.dp else 1.dp,
                                color = if (isFocused || isFilled) OtpPurple else Color.White.copy(alpha = 0.28f),
                                shape = RoundedCornerShape(14.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (digit.isEmpty()) {
                            // faint placeholder dot
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.White.copy(alpha = 0.25f))
                            )
                        } else {
                            Text(
                                text = digit,
                                color = Color.White,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────
// Resend row with 60s timer.
// secondsLeft > 0 → "إعادة الإرسال بعد Xs" (disabled)
// else → "إعادة إرسال الرمز" (clickable)
// ─────────────────────────────────────────────────────────────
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
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 13.sp
            )
        } else if (secondsLeft > 0) {
            Text(
                text = "إعادة الإرسال بعد ${secondsLeft} ث",
                color = Color.White.copy(alpha = 0.55f),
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
