package app.hoshino.harness.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.glassSurface

/** For screen-specific chrome that isn't already drawn by a shared Hoshino control. */
@Composable
internal fun Modifier.appChrome(
    shape: Shape,
    tint: Color,
    emphasized: Boolean = false,
): Modifier = if (HoshinoTheme.ambientGlass) glassSurface(shape, tint, emphasized) else clip(shape).background(tint)

/** Adds chrome only for Glass; leaves an intentionally bare Original surface untouched. */
@Composable
internal fun Modifier.appGlassOnly(
    shape: Shape,
    tint: Color = HoshinoTheme.colors.surface,
    emphasized: Boolean = false,
): Modifier = if (HoshinoTheme.ambientGlass) glassSurface(shape, tint, emphasized) else this
