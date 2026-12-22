package com.tharunbirla.intruderselfie

import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The main scaffold has a bottom bar. Full-screen albums only have system insets.
@androidx.compose.runtime.Composable
internal fun Modifier.galleryViewport(scaffold: PaddingValues) = fillMaxSize()
    .padding(scaffold)
    .consumeWindowInsets(scaffold)
    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))

// Keep the trailing space inside the scroll range, including incomplete final rows.
internal fun galleryPadding(horizontal: Dp = 0.dp, top: Dp = 0.dp) =
    PaddingValues(start = horizontal, top = top, end = horizontal, bottom = 32.dp)
