package app.hoshino.harness.ui.phone

import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.StatusDot
import app.hoshino.harness.ui.theme.HoshinoShapes
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.phone.PhoneController
import app.hoshino.harness.phone.PhoneTaskState
import app.hoshino.harness.ui.chat.PhonePipPrefs
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme

/** Text for the status line (same wording as the floating ball). */
internal fun phoneStatusLabel(s: PhoneTaskState, manual: Boolean): String = when (s.status) {
    PhoneTaskState.Status.Working -> "正在操作 " + (s.app ?: "")
    PhoneTaskState.Status.NeedsUser -> "需要你处理"
    PhoneTaskState.Status.WaitingForUser -> "等待你操作"
    PhoneTaskState.Status.Approval -> "等你同意"
    PhoneTaskState.Status.TakenOver -> if (manual) "你在操作 · AI 已暂停" else "交给你了"
    PhoneTaskState.Status.WaitingUnlock -> "等待解锁"
    PhoneTaskState.Status.Idle -> "空闲"
}

/**
 * m2.9.3 / m2.25: the chat page's entry while a phone task runs (or the virtual screen exists). m2.25：一整行可点
 * （状态点 + 「虚拟屏 · 状态 · 当前一步」+ 箭头 → 从这一行放大进入虚拟屏页），右侧一个 44dp 图标开关小窗；
 * 不再是「全屏」「小窗 / 收起小窗」两个文字按钮。
 */
@Composable
fun PhoneScreenBar(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val controller = remember { PhoneController.of(context) }
    val display by controller.display.collectAsState()
    val state by controller.state.collectAsState()
    val manual by controller.manual.active.collectAsState()
    val pip by remember { PhonePipPrefs.open(context) }.collectAsState()
    if (display == null && state.status == PhoneTaskState.Status.Idle) return
    var bounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    val root = androidx.compose.ui.platform.LocalView.current
    VirtualChromeGroup(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
            .onGloballyPositioned { bounds = it.boundsInRoot() },
        HoshinoShapes.small,
    ) {
      Row(
        Modifier.fillMaxWidth()
            .clip(HoshinoShapes.small)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "打开虚拟屏") { rememberOriginOf(bounds, root.width.toFloat(), root.height.toFloat()); onOpen() }
            .heightIn(min = 44.dp).padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(VirtualScreenChrome.statusColor(c, state.status, manual != null), size = 7.dp)
        Spacer(Modifier.width(8.dp))
        Text("虚拟屏 · " + phoneStatusLabel(state, manual != null) + (state.recent.lastOrNull()?.let { " · $it" } ?: ""), style = t.caption, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        HIcon(HIcons.ChevronRight, size = 16.dp, tint = c.text3)
        if (display != null) IconBtn(if (pip) HIcons.EyeOff else HIcons.Eye, if (pip) "收起小窗" else "显示小窗", { PhonePipPrefs.set(context, !pip) }, tint = c.text2, iconSize = 18.dp)
        else Spacer(Modifier.width(8.dp))
      }
    }
}
