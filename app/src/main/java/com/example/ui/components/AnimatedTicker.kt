package com.example.ui.components

import androidx.compose.animation.*
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * An odometer-style animated counter that animates number changes digit by digit.
 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
fun AnimatedTicker(
    count: Int,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
) {
    val countString = count.toString()

    Row(modifier = modifier) {
        countString.forEachIndexed { index, char ->
            AnimatedContent(
                targetState = char,
                transitionSpec = {
                    // Slide up when increasing, slide down when decreasing (mocked logic assumes increment)
                    if (targetState > initialState) {
                        slideInVertically { height -> height } + fadeIn() with
                                slideOutVertically { height -> -height } + fadeOut()
                    } else {
                        slideInVertically { height -> -height } + fadeIn() with
                                slideOutVertically { height -> height } + fadeOut()
                    }.using(
                        SizeTransform(clip = false)
                    )
                },
                label = "ticker_$index"
            ) { targetChar ->
                Text(
                    text = targetChar.toString(),
                    style = textStyle,
                    softWrap = false
                )
            }
        }
    }
}
