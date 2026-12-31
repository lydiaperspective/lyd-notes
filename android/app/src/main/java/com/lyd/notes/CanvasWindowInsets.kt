package com.lyd.notes

import android.content.res.Configuration
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

@Composable
internal fun portraitCanvasWindow(): Boolean =
    LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE

/** Portrait drawing controls stay out of the status bar, display cutout,
 * navigation area and rounded screen edges even while bars are transitioning.
 * Landscape retains immersive drawing, but still respects the display cutout. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.canvasSafeDrawing(portrait: Boolean): Modifier {
    val insets = if (portrait) WindowInsets.safeDrawing.union(WindowInsets.systemBarsIgnoringVisibility)
        else WindowInsets.displayCutout
    return windowInsetsPadding(insets).then(
        if (portrait) Modifier.padding(top = 6.dp, bottom = 8.dp) else Modifier
    )
}
