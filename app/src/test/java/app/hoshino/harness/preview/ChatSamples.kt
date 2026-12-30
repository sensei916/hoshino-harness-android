package app.hoshino.harness.preview

import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onFirst
import app.hoshino.harness.core.DiffLine
import app.hoshino.harness.core.DiffLineType
import app.hoshino.harness.core.ApprovalDecision
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import app.hoshino.harness.R
import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.ContextUsage
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.core.ToolKind
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.core.Usage
import app.hoshino.harness.ui.chat.ChatScreen
import app.hoshino.harness.ui.chat.ChatViewModel
import app.hoshino.harness.ui.settings.SettingsHomeScreen
import app.hoshino.harness.ui.ConfigViewModel
import kotlinx.coroutines.runBlocking

internal fun UiPreviewScreenshots.demoSessions(): String = runBlocking {
    val titles = listOf("整理相册里的发票照片", "每天 8 点读一遍新闻摘要", "帮我在 12306 查周五的票", "把会议纪要发到工作群", "比较三款降噪耳机")
    titles.reversed().forEach { t -> val s = client.createSession("ws-default", "standard", PermissionTier.WorkspaceWrite); client.renameSession(s.id, t) }
    val s = client.createSession("ws-default", "standard", PermissionTier.WorkspaceWrite)
    client.renameSession(s.id, "明天天气和早上的闹钟")
    s.id
}

internal fun UiPreviewScreenshots.demoConversation(sid: String) = runBlocking {
    val bus = client.bus
    val t0 = System.currentTimeMillis() - 42_000
    bus.emit(HarnessEvent.TurnStarted(sid, "turn-1", t0, replayed = true))
    bus.emit(HarnessEvent.UserMessage(sid, "u1", "帮我看看明天上海的天气，顺便把早上 7 点的闹钟打开", emptyList<Attachment>()))
    bus.emit(HarnessEvent.ThinkingDelta(sid, "th1", "先查明天上海的天气预报，再打开「时钟」找到 7:00 的闹钟并开启。"))
    bus.emit(HarnessEvent.ThinkingDone(sid, "th1", 2_400))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "tool1", "web_search", "明天 上海 天气", "{\"query\":\"明天 上海 天气\"}", ToolKind.Generic))
    bus.emit(HarnessEvent.ToolCallOutput(sid, "tool1", "上海 明天：多云转小雨，12–17°C，东北风 3 级，降水概率 60%"))
    bus.emit(HarnessEvent.ToolCallFinished(sid, "tool1", ToolStatus.Success))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "tool2", "phone", "打开「时钟」· 开启 07:00 闹钟", "{\"action\":\"tap\",\"target\":\"07:00 闹钟开关\"}", ToolKind.Generic))
    bus.emit(HarnessEvent.ToolCallOutput(sid, "tool2", "已点击 07:00 闹钟开关，状态：开启"))
    bus.emit(HarnessEvent.ToolCallFinished(sid, "tool2", ToolStatus.Success))
    bus.emit(HarnessEvent.AssistantDelta(sid, "a1", "明天上海**多云转小雨**，12–17°C，下午降水概率 60%，出门记得带伞。\n\n- 07:00 的闹钟已经打开\n- 工作日重复，铃声保持「晨光」\n\n要不要再加一个 6:45 的提前提醒？"))
    bus.emit(HarnessEvent.AssistantDone(sid, "a1"))
    bus.emit(HarnessEvent.UsageReported(sid, "turn-1", Usage(9_800, 820, 5_200, 640, 18_400)))
    bus.emit(HarnessEvent.TurnFinished(sid, "turn-1", cancelled = false, at = t0 + 18_400))
    bus.emit(HarnessEvent.TurnStarted(sid, "turn-2", t0 + 28_000, replayed = true))
    bus.emit(HarnessEvent.UserMessage(sid, "u2", "好的，加一个 6:45 的", emptyList<Attachment>()))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "tool3", "phone", "新建闹钟 06:45 · 工作日", "{\"action\":\"alarm\",\"time\":\"06:45\"}", ToolKind.Generic))
    bus.emit(HarnessEvent.ToolCallFinished(sid, "tool3", ToolStatus.Success))
    bus.emit(HarnessEvent.AssistantDelta(sid, "a2", "已添加 **6:45** 的工作日闹钟，备注「提前提醒」。明早会先响 6:45，再响 7:00。"))
    bus.emit(HarnessEvent.AssistantDone(sid, "a2"))
    bus.emit(HarnessEvent.ContextUsageChanged(sid, ContextUsage(usedTokens = 23_500, limitTokens = 128_000, breakdown = listOf("系统提示" to 3_200, "工具定义" to 5_400, "消息" to 11_000, "文件与结果" to 3_900))))
    bus.emit(HarnessEvent.TurnFinished(sid, "turn-2", cancelled = false, at = t0 + 34_000))
}

internal fun UiPreviewScreenshots.chat(vm: ChatViewModel, dark: Boolean) = page(dark) { ChatScreen(vm = vm, isDark = dark, onToggleTheme = {}, onNavigate = {}) }

internal fun UiPreviewScreenshots.chatEmpty(dark: Boolean) {
    theme(dark); demoSessions()
    val vm = ChatViewModel(); vm.newSession()
    chat(vm, dark); shot("01-chat-empty", dark)
}

internal fun UiPreviewScreenshots.chatMessages(dark: Boolean) {
    theme(dark); val sid = demoSessions(); demoConversation(sid)
    Thread.sleep(500)
    val vm = ChatViewModel(); vm.openSession(sid)
    chat(vm, dark)
    shot("02-chat-messages", dark)
    // 展开第一轮折叠的步骤流（「已完成 N 步 · 用时」）。
    val groups = compose.onAllNodesWithText("步 · 用时", substring = true, useUnmergedTree = true)
    val top = groups.fetchSemanticsNodes().withIndex().minByOrNull { it.value.boundsInRoot.top }!!.index
    groups[top].performClick()
    settle(300); shot("02b-chat-steps-expanded", dark)
}

/** m2.29 Codex 式步骤流（进行中）：思考、读文件、搜索、命令 + 输出尾部、编辑 + diff、点击/输入、内联审批。 */
internal fun UiPreviewScreenshots.demoSteps(sid: String, at: Long = System.currentTimeMillis() - 83_000, replayed: Boolean = false) = runBlocking {
    val bus = client.bus
    bus.emit(HarnessEvent.TurnStarted(sid, "turn-s", at, replayed = replayed))
    bus.emit(HarnessEvent.UserMessage(sid, "us", "把设置页的「审批后折叠」删掉，跑一下单测，然后在手机上打开蓝牙", emptyList<Attachment>()))
    bus.emit(HarnessEvent.ThinkingDelta(sid, "ths", "**定位设置项**\n\n先搜索「审批后折叠」出现的位置，再改 SettingsScreens.kt，最后跑单测。"))
    bus.emit(HarnessEvent.ThinkingDone(sid, "ths", 3_100))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "s1", "bash", "rg 审批后折叠 app/src", "{\"command\":\"rg 审批后折叠 app/src\"}", ToolKind.Bash))
    bus.emit(HarnessEvent.ToolCallOutput(sid, "s1", "app/src/main/java/ui/settings/SettingsScreens.kt:233:  \"审批后折叠\",\n"))
    bus.emit(HarnessEvent.ToolCallFinished(sid, "s1", ToolStatus.Success, 0))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "s2", "read", "read", "{\"path\":\"app/src/main/java/ui/settings/SettingsScreens.kt\"}", ToolKind.Generic))
    bus.emit(HarnessEvent.ToolCallFinished(sid, "s2", ToolStatus.Success))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "s3", "edit", "edit", "{\"path\":\"app/src/main/java/ui/settings/SettingsScreens.kt\"}", ToolKind.Edit))
    bus.emit(HarnessEvent.FileDiff(sid, "d3", "app/src/main/java/ui/settings/SettingsScreens.kt", listOf(
        DiffLine(DiffLineType.Hunk, "@@ -228,9 +228,0 @@", null, null),
        DiffLine(DiffLineType.Remove, "        SectionLabel(\"对话\")", 228, null),
        DiffLine(DiffLineType.Remove, "        GroupCard {", 229, null),
        DiffLine(DiffLineType.Remove, "            ListRow(\"审批后折叠\", …)", 230, null),
        DiffLine(DiffLineType.Add, "        // 审批已内联在步骤流里", null, 228),
    )))
    bus.emit(HarnessEvent.ToolCallFinished(sid, "s3", ToolStatus.Success))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "s4", "bash", "./gradlew :app:testDebugUnitTest", "{\"command\":\"./gradlew :app:testDebugUnitTest\"}", ToolKind.Bash))
    bus.emit(HarnessEvent.ToolCallOutput(sid, "s4", (1..14).joinToString("\n") { "> Task :app:compileDebugKotlin step $it" } + "\nStepModelTest > collapsedTitle PASSED\nStepModelTest > toolVerbs PASSED\nBUILD SUCCESSFUL in 41s"))
    bus.emit(HarnessEvent.ToolCallFinished(sid, "s4", ToolStatus.Success, 0))
    bus.emit(HarnessEvent.AssistantDelta(sid, "mid", "单测全过。接下来去手机上打开蓝牙。"))
    bus.emit(HarnessEvent.AssistantDone(sid, "mid"))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "s5", "phone_launch_app", "phone_launch_app", "{\"app\":\"设置\"}", ToolKind.Generic))
    bus.emit(HarnessEvent.ToolCallFinished(sid, "s5", ToolStatus.Success))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "s6", "phone_tap", "phone_tap", "{\"text\":\"蓝牙\"}", ToolKind.Generic))
    bus.emit(HarnessEvent.ToolCallFinished(sid, "s6", ToolStatus.Success))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "s7", "phone_screenshot", "phone_screenshot", "{}", ToolKind.Generic))
    bus.emit(HarnessEvent.ToolCallFinished(sid, "s7", ToolStatus.Success))
    bus.emit(HarnessEvent.ToolCallStarted(sid, "s8", "bash", "adb shell svc bluetooth enable", "{\"command\":\"svc bluetooth enable\"}", ToolKind.Bash))
    bus.emit(HarnessEvent.ApprovalRequested(sid, "aps", "执行命令", "通过 Shizuku 打开蓝牙（会改变系统状态）", "svc bluetooth enable"))
}

internal fun UiPreviewScreenshots.chatStepsLive(dark: Boolean) {
    theme(dark); val sid = demoSessions(); demoSteps(sid)
    Thread.sleep(500)
    val vm = ChatViewModel(); vm.openSession(sid)
    chat(vm, dark)
    shot("02c-chat-steps-live", dark)
    // 点开命令那一步看输出尾部
    compose.onAllNodesWithText("./gradlew", substring = true, useUnmergedTree = true).onFirst().performClick()
    settle(300); shot("02d-chat-steps-command", dark)
}

internal fun UiPreviewScreenshots.chatStepsDone(dark: Boolean) {
    theme(dark)
    val sid = demoSessions()
    val finishedAt = System.currentTimeMillis()
    demoSteps(sid, at = finishedAt - 83_000, replayed = true)
    runBlocking {
        client.bus.emit(HarnessEvent.ApprovalResolved(sid, "aps", ApprovalDecision.AllowOnce))
        client.bus.emit(HarnessEvent.ToolCallOutput(sid, "s8", "Bluetooth enabled"))
        client.bus.emit(HarnessEvent.ToolCallFinished(sid, "s8", ToolStatus.Success, 0))
        client.bus.emit(HarnessEvent.AssistantDelta(sid, "fin", "已完成：\n\n- 删除了设置页的「审批后折叠」（审批现在内联在步骤流里）\n- `:app:testDebugUnitTest` 全部通过\n- 蓝牙已打开"))
        client.bus.emit(HarnessEvent.AssistantDone(sid, "fin"))
        client.bus.emit(HarnessEvent.UsageReported(sid, "turn-s", Usage(18_200, 1_340, 9_000, 880, 83_000)))
        client.bus.emit(HarnessEvent.TurnFinished(sid, "turn-s", cancelled = false, at = finishedAt))
    }
    Thread.sleep(500)
    val vm = ChatViewModel(); vm.openSession(sid)
    chat(vm, dark)
    shot("02e-chat-steps-collapsed", dark)
    compose.onAllNodesWithText("步 · 用时", substring = true, useUnmergedTree = true).onFirst().performClick()
    settle(300)
    compose.onAllNodesWithText("编辑 Settings", substring = true, useUnmergedTree = true).onFirst().performClick()
    settle(300); shot("02f-chat-steps-diff", dark)
}

internal fun UiPreviewScreenshots.sidebar(dark: Boolean) {
    theme(dark); val sid = demoSessions(); demoConversation(sid)
    Thread.sleep(500)
    val vm = ChatViewModel(); vm.openSession(sid)
    chat(vm, dark)
    compose.onNodeWithContentDescription(app.getString(R.string.cd_sidebar)).performClick()
    settle(300); shot("03-sidebar", dark)
}

internal fun UiPreviewScreenshots.settings(dark: Boolean) {
    theme(dark)
    val vm = compose.runOnUiThread { androidx.lifecycle.ViewModelProvider(compose.activity)[ConfigViewModel::class.java] }
    page(dark) { SettingsHomeScreen(vm, {}, {}) }
    shot("04-settings-home", dark)
}
