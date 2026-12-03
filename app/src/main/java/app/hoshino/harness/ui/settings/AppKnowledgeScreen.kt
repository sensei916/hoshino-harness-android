package app.hoshino.harness.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.hoshino.harness.R
import app.hoshino.harness.phone.AppKnowledge
import app.hoshino.harness.phone.BuiltinAppGuides
import app.hoshino.harness.ui.components.EmptyState
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import org.json.JSONObject
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import app.hoshino.harness.ui.components.HTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * m2.21：App 经验库（m2.20 自学习的查看 / 删除界面）。AI 操作 App 时用 phone_app_note_save 记下的「怎么做成 / 哪里会失败」，
 * 按 App 分组、常用的在前；可逐条删或整个 App 清空（与 AI 的 phone_app_note_forget 走同一个存储）。
 */
@Composable
fun AppKnowledgeScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var all by remember { mutableStateOf<Map<String, Pair<String, List<AppKnowledge.Note>>>>(emptyMap()) }
    var feedback by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var editing by remember { mutableStateOf<Pair<String, AppKnowledge.Note>?>(null) }
    var draft by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var confirmApp by remember { mutableStateOf<String?>(null) }
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    fun reload(request: JSONObject? = null) {
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    if (request != null) {
                        val result = AppKnowledge.handle(ctx, request)
                        check(result.optBoolean("ok")) { result.optString("error", "修改未保存") }
                    }
                    AppKnowledge.load(ctx)
                }
                all = updated
                feedback = ""
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { feedback = "无法打开设备上的经验库。请解锁手机后再试。" }
            finally { loading = false }
        }
    }
    LaunchedEffect(Unit) { reload() }
    PageScaffold("App 经验库", onBack, subtitle = "AI 在各 App 里做成或踩坑后自动记下，下次进入该 App 时自动带上") {
        if (feedback.isNotBlank()) Text(feedback, modifier = Modifier.padding(16.dp), color = c.danger)
        if (!loading && all.isEmpty() && feedback.isBlank()) {
            EmptyState("还没有经验", subtitle = "让 AI 操作一次手机上的 App，做完后它会把有用的路径和坑记在这里。", icon = HIcons.Layers)
        }
        all.entries.sortedByDescending { e -> e.value.second.sumOf { it.hits } }.forEach { (_, v) ->
            val (app, notes) = v
            SectionLabel("$app · ${notes.size} 条") {
                IconBtn(HIcons.Trash, "清空 $app 的经验", { confirmApp = app }, tint = c.text3, iconSize = 18.dp)
            }
            GroupCard {
                AppKnowledge.ranked(notes).forEachIndexed { i, n ->
                    if (i > 0) Hairline()
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (n.kind == "pitfall") Tag("坑", color = c.danger, bg = c.dangerSoft) else Tag("做法", color = c.success, bg = c.successSoft)
                                Spacer(Modifier.width(6.dp))
                                Text("用过 ${n.hits} 次", style = t.footnote, color = c.text3)
                            }
                            Text(n.text, style = t.body, color = c.text)
                        }
                        IconBtn(HIcons.Edit, "编辑这条经验", { draft = n.text; editing = app to n }, tint = c.text3, iconSize = 16.dp)
                        IconBtn(HIcons.Close, "删除这条经验", {
                            reload(JSONObject().put("op", "app_notes_forget").put("app", app).put("match", n.text)
                                .put("kind", n.kind).put("exact", true))
                        }, tint = c.text3, iconSize = 16.dp)
                    }
                }
            }
        }
        SectionLabel(stringResource(R.string.known_tips))
        Text(
            stringResource(R.string.known_tips_intro),
            style = t.caption, color = c.text2, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        GroupCard {
            BuiltinAppGuides.guides.forEachIndexed { index, guide ->
                if (index > 0) Hairline()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(guide.name, style = t.body, color = c.text)
                    guide.hints.forEach { Text(it, style = t.caption, color = c.text2) }
                }
            }
        }
    }
    editing?.let { (app, note) ->
        HDialog("编辑经验", onDismiss = { editing = null }, confirmText = "保存", confirmEnabled = draft.isNotBlank(),
            onConfirm = {
                reload(JSONObject().put("op", "app_notes_edit").put("app", app).put("kind", note.kind)
                    .put("previous", note.text).put("text", draft))
                editing = null
            }) { HTextField(draft, { draft = it.take(AppKnowledge.MAX_LEN) }, singleLine = false, minLines = 3) }
    }
    confirmApp?.let { app ->
        HDialog("清空「$app」的全部经验？", onDismiss = { confirmApp = null }, confirmText = "清空", danger = true, onConfirm = {
            reload(JSONObject().put("op", "app_notes_forget").put("app", app))
            confirmApp = null
        }) { Text("AI 下次进入这个 App 时会重新摸索。", style = t.body, color = c.text2) }
    }
}
