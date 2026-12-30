@file:JvmName("ChatScreenKt")
@file:JvmMultifileClass

package app.hoshino.harness.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.hoshinoBackdrop

/** 屏宽达到这个值（dp）时侧栏常驻：横屏手机、平板、折叠屏展开。 */
const val WIDE_SCREEN_DP = 840

@Composable
internal fun AdaptiveDrawer(
    permanent: Boolean,
    drawer: androidx.compose.material3.DrawerState,
    sheetColor: androidx.compose.ui.graphics.Color,
    side: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    if (permanent) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(320.dp).fillMaxHeight().then(if (HoshinoTheme.ambientGlass) Modifier.hoshinoBackdrop() else Modifier.background(sheetColor))) { side() }
            app.hoshino.harness.ui.components.VHairline()
            Box(Modifier.weight(1f).fillMaxHeight()) { content() }
        }
    } else ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(
                drawerShape = if (HoshinoTheme.ambientGlass) RoundedCornerShape(topEnd = 26.dp, bottomEnd = 26.dp) else RectangleShape,
                drawerContainerColor = if (HoshinoTheme.ambientGlass) Color.Transparent else sheetColor,
                drawerTonalElevation = 0.dp,
                windowInsets = WindowInsets(0, 0, 0, 0),
            ) { side() }
        },
    ) { content() }
}
