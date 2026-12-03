package app.hoshino.harness.ui.workbench

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.M2Intents
import app.hoshino.harness.core.SharedTask
import app.hoshino.harness.phone.PhoneAccessibilityService
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.workbench.Demonstration
import app.hoshino.harness.workbench.DEMO_LIMIT_MS
import app.hoshino.harness.workbench.demonstrationPrompt
import app.hoshino.harness.workbench.demonstrationWorkflow
import app.hoshino.harness.workbench.label
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun DemonstrationScreen(onBack: () -> Unit, onVirtualScreen: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val demo by Demonstration.state.collectAsState()
    var choosing by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    if (choosing) LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .filter { it.first != context.packageName }.distinctBy { it.first }.sortedBy { it.second }
        }
    }
    val current = demo
    if (current?.recording == true) LaunchedEffect(current.started) {
        val remaining = DEMO_LIMIT_MS - (android.os.SystemClock.elapsedRealtime() - current.started)
        delay(remaining.coerceAtLeast(0L))
        Demonstration.stop()
    }
    PageScaffold("演示转技能", onBack) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("选一个应用，手动完成一次操作，再回这里结束。记录包含可定位的点击和滚动，输入内容不会录入。", style = t.body, color = c.text2)
            if (current == null) {
                HButton("选择应用并开始", {
                    if (PhoneAccessibilityService.instance.value == null) {
                        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            .onFailure { toast(context, "请先在系统设置开启 Hoshino 无障碍服务") }
                    } else { query = ""; choosing = true }
                }, Modifier.fillMaxWidth(), style = BtnStyle.Primary)
                HButton("在虚拟屏演示", onVirtualScreen, Modifier.fillMaxWidth())
            } else {
                Text(current.label, style = t.headline, color = c.text)
                Text(if (current.recording) "正在录制 · 已记下 ${current.actions.size} 步" else "已记下 ${current.actions.size} 步", style = t.caption, color = c.text2)
                if (current.recording) HButton("结束演示", Demonstration::stop, Modifier.fillMaxWidth(), style = BtnStyle.Primary)
                else HButton("带到对话整理技能", {
                    M2Intents.pending.value = SharedTask(text = demonstrationPrompt(current), newTask = true)
                    Demonstration.clear()
                }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = current.actions.isNotEmpty())
                if (!current.recording && current.actions.isNotEmpty() && current.actions.all { it.target.isNotBlank() }) {
                    HButton("直接保存为联动流程", {
                        val workflow = demonstrationWorkflow(current) ?: return@HButton
                        val client = Hoshino.client as? DshHarnessClient
                        if (client == null) toast(context, "请等内核就绪后再保存")
                        else scope.launch {
                            saving = true
                            try {
                                client.control("workflows", JSONObject().put("op", "save").put("workflow", workflow))
                                Demonstration.clear()
                                toast(context, "已保存到联动流程")
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { toast(context, "流程未保存，请检查内核连接") }
                            finally { saving = false }
                        }
                    }, Modifier.fillMaxWidth(), enabled = !saving)
                }
                HButton("丢弃这次演示", Demonstration::clear, enabled = !saving)
                current.actions.takeLast(15).forEach { action ->
                    Text(listOf(action.label(), action.target, action.direction, if (action.parameterInput) "候选参数" else "")
                        .filter(String::isNotBlank).joinToString(" · "), style = t.footnote, color = c.text3)
                }
            }
        }
    }
    if (choosing) HSheet({ choosing = false }, title = "选择要演示的应用") {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            HTextField(query, { query = it }, Modifier.padding(horizontal = 20.dp), label = "搜索应用")
            GroupCard {
                apps.filter { it.first.contains(query, ignoreCase = true) || it.second.contains(query, ignoreCase = true) }.forEachIndexed { index, app ->
                    if (index > 0) Hairline()
                    ListRow(app.second, subtitle = app.first, onClick = {
                        val intent = context.packageManager.getLaunchIntentForPackage(app.first)
                        if (intent != null && Demonstration.start(app.first, app.second)) {
                            choosing = false
                            runCatching { context.startActivity(intent) }.onFailure {
                                Demonstration.clear()
                                toast(context, "无法打开这个应用")
                            }
                        }
                    })
                }
            }
        }
    }
}
