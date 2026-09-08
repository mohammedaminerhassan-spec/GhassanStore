package com.example.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.Gold
import com.example.ui.theme.GradientBrand
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class ButtonState {
    IDLE, LOADING, SUCCESS
}

/**
 * A highly interactive, morphing "Liquid" button for premium add-to-cart/action experiences.
 * Uses haptic feedback and AnimatedContent to morph between text, spinner, and checkmark.
 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
fun LiquidButton(
    text: String = "إضافة للسلة",
    modifier: Modifier = Modifier,
    onClick: suspend () -> Unit = {}
) {
    var state by remember { mutableStateOf(ButtonState.IDLE) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current

    Box(
        modifier = modifier
            .height(50.dp)
            .clip(RoundedCornerShape(if (state == ButtonState.LOADING) 25.dp else 12.dp))
            .background(
                if (state == ButtonState.SUCCESS) Brush.linearGradient(listOf(Color(0xFF4CAF50), Color(0xFF2E7D32)))
                else Brush.linearGradient(GradientBrand)
            )
            .clickable(enabled = state == ButtonState.IDLE) {
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

                state = ButtonState.LOADING

                scope.launch {
                    try {
                        onClick()
                        view.performHapticFeedback(HapticFeedbackConstants.REJECT)
                        state = ButtonState.SUCCESS
                    } catch (_: Exception) {
                        state = ButtonState.IDLE
                        return@launch
                    }

                    delay(1500)
                    state = ButtonState.IDLE
                }
            }
            .animateContentSize(animationSpec = tween(400)), // Smoothly animate width/height changes
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = state,
            transitionSpec = {
                (fadeIn(animationSpec = tween(220, delayMillis = 90)) +
                        scaleIn(initialScale = 0.8f, animationSpec = tween(220, delayMillis = 90)))
                    .with(fadeOut(animationSpec = tween(90)))
            },
            label = "button_morph"
        ) { targetState ->
            when (targetState) {
                ButtonState.IDLE -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(horizontal = 24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ShoppingCart,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = text,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    }
                }
                ButtonState.LOADING -> {
                    Box(modifier = Modifier.size(50.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            color = Gold,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                ButtonState.SUCCESS -> {
                    Box(modifier = Modifier.size(50.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Success",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }
        }
    }
}
