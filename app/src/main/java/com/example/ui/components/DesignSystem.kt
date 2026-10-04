package com.example.ui.components

import androidx.compose.ui.unit.dp

object AppSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 48.dp

    // P1: standard screen padding + bottom-nav clearance (replaces magic 80.dp/60.dp spacers)
    val screen = 16.dp
}

object AppRadius {
    // P1: unified with AppShapes (was xs6/sm10/md14/lg18/xl24 vs shapes 6/12/16/20/28).
    // Single source: xs6 sm12 md16 lg20 xl28 + pill.
    val xs = 6.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 20.dp
    val xl = 28.dp
    val pill = 100.dp
}
