package app.hoshino.harness.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.glassSurface

/** Preserve each original decoration exactly when the original surface is selected. */
@Composable
internal fun Modifier.chatGlass(
    shape: Shape,
    tint: Color = HoshinoTheme.colors.surface,
    emphasized: Boolean = false,
    original: Modifier = Modifier,
): Modifier = if (HoshinoTheme.ambientGlass) glassSurface(shape, tint, emphasized) else then(original)

/** Action chips used for existing compact text controls, not for inline prose links. */
@Composable
internal fun Modifier.chatActionGlass(
    emphasized: Boolean = false,
    tint: Color = HoshinoTheme.colors.accent.copy(alpha = 0.17f),
): Modifier = chatGlass(HoshinoShapes.small, tint, emphasized)
