package app.hoshino.harness.ui.extensions

import app.hoshino.harness.ui.appGlassOnly
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.market.MarketNetSettings
import app.hoshino.harness.market.MarketUrls
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.TextInputDialog
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.launch
import org.json.JSONObject

// ---------------------------------------------------------------- 索引源与下载设置
@Composable
fun MarketSourcesRoute(vm: ConfigViewModel, sources: List<MarketSource>, onChanged: (List<MarketSource>) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var settings by remember { mutableStateOf(MarketNetSettings.load(context)) }
    var adding by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    fun save(s: MarketNetSettings) { settings = s; MarketNetSettings.save(context, s) }
    HSheet(onDismiss = onDismiss, title = "索引源与下载") {
        MarketSourcesContent(sources, settings, working,
            onRemove = { s -> scope.launch { runCatching { MarketParse.sources(vm.client.market("source-remove", JSONObject().put("url", s.url))) }.onSuccess(onChanged).onFailure { vm.toast(it.message ?: "移除失败") } } },
            onAdd = { adding = true },
            onReset = { scope.launch { runCatching { MarketParse.sources(vm.client.market("source-reset")) }.onSuccess(onChanged) } },
            onSettings = ::save)
    }
    if (adding) TextInputDialog("添加索引源", "https://", onDismiss = { adding = false }, onConfirm = { url ->
        adding = false; working = true
        scope.launch {
            runCatching { MarketParse.sources(vm.client.market("source-add", JSONObject().put("url", url.trim()))) }
                .onSuccess { onChanged(it); vm.toast("已添加索引源") }
                .onFailure { vm.toast(MarketText.splitError(it.message).first) }
            working = false
        }
    }, placeholder = "https://example.com/index.json", mono = true, hint = "DSH format 1 索引（与电脑版「插件 → 发现」相同）。只支持 https 公网地址。")
}

@Composable
fun MarketSourcesContent(
    sources: List<MarketSource>, settings: MarketNetSettings, working: Boolean,
    onRemove: (MarketSource) -> Unit = {}, onAdd: () -> Unit = {}, onReset: () -> Unit = {}, onSettings: (MarketNetSettings) -> Unit = {},
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var prefix by remember(settings.githubPrefix) { mutableStateOf(settings.githubPrefix) }
    Column(Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState())) {
        MarketSectionTitle("索引源", Modifier.padding(top = 0.dp))
        sources.forEachIndexed { i, s ->
            if (i > 0) MarketDivider(start = 20.dp)
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.title, style = t.bodyMedium, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (s.builtin) SmallTag("内置")
                    }
                    Text(hostOf(s.url), style = t.footnote, color = c.text3, maxLines = 1)
                    when {
                        s.error != null -> Text(MarketText.splitError(s.error).first, style = t.footnote, color = c.danger, maxLines = 2)
                        s.count != null -> Text("${"%,d".format(s.count)} 个插件", style = t.footnote, color = c.text3)
                    }
                }
                IconBtn(if (s.builtin) HIcons.EyeOff else HIcons.Trash, if (s.builtin) "隐藏" else "移除", { onRemove(s) }, tint = c.text3, iconSize = 18.dp)
            }
        }
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            MarketLink(if (working) "正在验证…" else "＋ 添加索引源", onAdd)
            Spacer(Modifier.weight(1f))
            MarketLink("恢复默认", onReset, color = c.text3)
        }
        MarketSectionTitle("下载源")
        Text("插件包从 npm 下载。自动模式会同时询问几个源，用最先响应的那个，并核对与 npm 官方一致的 SHA-512。", style = t.caption, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(6.dp))
        (listOf("auto" to "自动（测速选最快）") + MarketUrls.REGISTRIES.map { it.id to it.title }).forEachIndexed { i, (id, label) ->
            if (i > 0) MarketDivider(start = 20.dp)
            Row(Modifier.fillMaxWidth().appGlassOnly(HoshinoShapes.card).clickable { onSettings(settings.copy(registry = id)) }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = t.body, color = c.text, modifier = Modifier.weight(1f))
                if (settings.registry == id) HIcon(HIcons.Check, size = 18.dp, tint = c.accent)
            }
        }
        MarketSectionTitle("索引线路")
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("自动换线路", style = t.body, color = c.text)
                Text("jsDelivr 不通时依次试 fastly / gcore / testingcf、unpkg 与 npmmirror", style = t.footnote, color = c.text3)
            }
            HSwitch(settings.indexMirrors, { onSettings(settings.copy(indexMirrors = it)) })
        }
        MarketSectionTitle("GitHub 加速（可选）")
        HTextField(prefix, { prefix = it; if (it.isBlank() || it.startsWith("https://")) onSettings(settings.copy(githubPrefix = it.trim())) }, Modifier.padding(horizontal = 16.dp),
            placeholder = "https://你信任的加速前缀/", mono = true, hint = "只用于 git 来源的插件；源码包会核对索引锁定的提交号。默认直连 codeload.github.com。")
        Spacer(Modifier.height(16.dp))
    }
}
