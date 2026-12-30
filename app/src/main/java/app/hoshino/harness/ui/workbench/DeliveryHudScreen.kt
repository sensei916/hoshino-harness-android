package app.hoshino.harness.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hoshino.harness.ui.phone.MultiDisplayPip
import app.hoshino.harness.ui.chat.ContextLensSheet
import app.hoshino.harness.ui.chat.StepFlameBar
import app.hoshino.harness.ui.settings.QuotaPoolPage
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject

private val pages = listOf("概览", "产物", "快照", "上下文", "额度", "算力", "晨报", "调试")
private val domainNames = linkedMapOf("web" to "网页", "api" to "服务", "script" to "脚本", "android" to "安卓",
    "3d" to "三维", "media" to "视频", "cross_app" to "跨应用", "research" to "调研")

@Composable
fun DeliveryHudScreen(id: String, title: String, connected: Boolean, close: () -> Unit, openSession: (String) -> Unit) {
    var page by remember(id) { mutableIntStateOf(0) }
    var snapshot by remember(id) { mutableStateOf(JSONObject()) }
    var stats by remember(id) { mutableStateOf(JSONObject()) }
    var revision by remember(id) { mutableIntStateOf(0) }
    var problem by remember(id) { mutableStateOf("") }
    val refresh = { revision++; Unit }
    LaunchedEffect(id, connected, revision, page) {
        if (id.isEmpty() || !connected) return@LaunchedEffect
        do {
            try {
                snapshot = controlM4(id, "dashboard")
                if (page == 0 || page == 3) stats = contextM4(id)
                problem = ""
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { problem = "暂时无法获取内核数据，请检查连接后刷新。" }
            delay(if (snapshot.optBoolean("active")) 1400L else 6500L)
        } while (page in listOf(0, 3, 4))
    }
    HudLayout(title, snapshot, page, { page = it }, close, refresh) {
        if (page == 5) ComputeMeshPage(connected)
        else if (id.isEmpty() || !connected) M4Card {
            M4Heading("等待会话", HIcons.Layers)
            M4Note(if (id.isEmpty()) "打开历史会话或发送第一条消息后，即可查看交付结果。" else "恢复内核连接后将同步本轮数据。")
        } else {
            if (problem.isNotBlank()) M4Note(problem, tint = HoshinoTheme.colors.warning)
            when (page) {
                0 -> HudOverview(snapshot, stats, { page = it }, { MultiDisplayPip() }) {
                    CapsuleAction(id, title)
                }
                1 -> HudAssets(id, revision)
                2 -> TimelineCard(id, revision, snapshot.optBoolean("active"), openSession, refresh)
                3 -> ContextLensSheet(id, snapshot.child("lens"), stats, refresh)
                4 -> QuotaPoolPage(snapshot.items("accounts"))
                6 -> MorningBriefScreen(id, revision)
                7 -> DebugLabPage(id, revision)
            }
        }
    }
}

@Composable
internal fun HudLayout(title: String, snapshot: JSONObject, page: Int, select: (Int) -> Unit,
    close: () -> Unit, refresh: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = HoshinoTheme.colors
    Column(Modifier.fillMaxSize().background(c.bg).systemBarsPadding().imePadding().testTag("delivery-hud")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close) { Icon(HIcons.Back, "返回聊天", tint = c.text) }
            Column(Modifier.weight(1f)) {
                Text("交付控制台", style = HoshinoTheme.type.title, color = c.text)
                Text(title, color = c.text2, style = HoshinoTheme.type.footnote, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (snapshot.optBoolean("active")) M4Label("运行中")
            TextButton(onClick = refresh) { Text("刷新", color = M4Mint) }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            pages.forEachIndexed { i, name ->
                M4Action(name, Modifier.testTag("hud-tab-"+i), active = page == i) { select(i) }
            }
        }
        key(page) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 1150.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

@Composable
internal fun HudOverview(snapshot: JSONObject, stats: JSONObject, select: (Int) -> Unit,
    displays: @Composable () -> Unit = {}, actions: @Composable () -> Unit = {}) {
    val gate = snapshot.child("gate")
    val cache = stats.child("cache")
    val lens = snapshot.child("lens")
    val main: @Composable () -> Unit = {
        HeaderMetrics(snapshot, cache)
        GatePanel(gate)
    }
    val extra: @Composable () -> Unit = {
        StepFlameBar(lens.items("steps"))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            M4Action("查看产物", Modifier.weight(1f), HIcons.Image, active = true) { select(1) }
            M4Action("历史快照", Modifier.weight(1f), HIcons.Fork) { select(2) }
        }
        displays()
        val local = androidx.compose.ui.platform.LocalContext.current
        M4Action("意图雷达 · 本机处理", Modifier.fillMaxWidth(), HIcons.Target) {
            local.startActivity(android.content.Intent(local, app.hoshino.harness.ui.phone.AmbientRadarOverlay::class.java))
        }
        actions()
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 740.dp) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { main() }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { extra() }
        } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { main(); extra() }
    }
}

@Composable
private fun HeaderMetrics(snapshot: JSONObject, cache: JSONObject) {
    val c = HoshinoTheme.colors
    val last = snapshot.child("last")
    val pct = if (cache.optLong("requests") > 0) "${(cache.optDouble("hitRate", 0.0) * 100).toInt()}%" else "—"
    val total = cache.optLong("inputTokens") + cache.optLong("cachedTokens") + cache.optLong("cacheWriteTokens")
    val tone = if (c.isDark) listOf(Color(0xFF0F3637), Color(0xFF182534), Color(0xFF20243A))
        else listOf(Color(0xFFD9F5EC), Color(0xFFE2EFFA), Color(0xFFE9E6FA))
    Column(Modifier.fillMaxWidth().clip(ModuleShape).background(Brush.linearGradient(tone)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val choice = when (snapshot.optString("choice")) { "dsh" -> "DSH"; "codex" -> "Codex"; else -> "双核自动" }
            Text(choice, Modifier.weight(1f), style = HoshinoTheme.type.headline, color = c.text)
            val active = last.optString("core").ifBlank { if (snapshot.optBoolean("ready")) "双核就绪" else "待命" }
            M4Label(when (active) { "dsh" -> "DSH"; "codex" -> "Codex"; else -> active })
        }
        Row(Modifier.fillMaxWidth()) {
            val time = last.takeIf { it.has("elapsedMs") }?.let { countText(it.optLong("elapsedMs")) + " ms" } ?: "—"
            listOf("输入 Token" to if (total > 0) countText(total) else "—", "缓存命中" to pct, "上轮用时" to time).forEach { (k,v) ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(v, color = c.text, style = HoshinoTheme.type.title, maxLines = 1)
                    Text(k, color = c.text2, style = HoshinoTheme.type.footnote)
                }
            }
        }
        last.optString("reason").takeIf(String::isNotEmpty)?.let { M4Note(it) }
    }
}

@Composable
private fun GatePanel(gate: JSONObject) {
    val c = HoshinoTheme.colors
    val proof = gate.child("proof")
    val domains = gate.child("domains")
    val status = gate.child("status")
    var focus by remember { mutableStateOf("") }
    val state = when (status.optString("state")) {
        "BLOCK" -> "未通过"
        "REPAIR" -> "修复中"
        "PASS" -> "适用项通过"
        "SKIP" -> "本轮无交付"
        else -> "等待证据"
    }
    M4Card {
        M4Heading("八域验收", HIcons.Target, state)
        domainNames.entries.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (id, name) ->
                    val keys = domains.optJSONArray(id).strings()
                    val valid = keys.count { proof.child(it).optBoolean("ok") }
                    val seen = keys.count { proof.has(it) }
                    val tint = when {
                        seen == 0 -> c.text3
                        seen > valid -> c.danger
                        valid == keys.size -> M4Mint
                        else -> M4Blue
                    }
                    Surface(onClick = { focus = if (id == focus) "" else id }, modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(13.dp), color = tint.copy(if (focus == id) .24f else .09f)) {
                        Column(Modifier.padding(horizontal = 4.dp, vertical = 11.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(name, color = c.text, style = HoshinoTheme.type.caption, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(5.dp))
                            Text(if (seen > 0) "${valid}/${keys.size}" else "待验", color = tint, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        if (focus.isNotEmpty()) domains.optJSONArray(focus).strings().forEach { item ->
            val row = proof.optJSONObject(item)
            Column {
                Text(item, style = HoshinoTheme.type.codeSmall, color = c.text)
                M4Note(row?.optString("detail") ?: "待验", tint = if (row == null) c.text3 else if (row.optBoolean("ok")) M4Mint else c.danger)
            }
        }
        if (proof.has("codex_review")) M4Note("Codex 复核 · " + proof.child("codex_review").optString("detail").take(140))
        status.optJSONArray("issues").strings().take(3).forEach { M4Note(it.take(230), tint = c.danger) }
    }
}
