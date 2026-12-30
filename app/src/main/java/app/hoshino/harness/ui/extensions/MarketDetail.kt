package app.hoshino.harness.ui.extensions

import app.hoshino.harness.ui.appChrome
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.market.MarketTask
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.MarkdownText
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.launch
import org.json.JSONObject

// ---------------------------------------------------------------- 安装确认
@Composable
fun MarketInstallDialog(card: MarketCard, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    HDialog("安装「${card.title}」？", onDismiss = onDismiss, confirmText = "安装", onConfirm = onConfirm) {
        Text(listOfNotNull(card.name, card.version?.let { "v$it" }, card.author.ifBlank { null }).joinToString(" · "), style = t.codeSmall, color = c.text2)
        Spacer(Modifier.height(6.dp))
        Text("第三方插件会在 Hoshino 内核里运行，可以调用工具、联网和读写工作区。确认来源可信再安装。", style = t.caption, color = c.text3)
    }
}

// ---------------------------------------------------------------- 详情页（有状态）
@Composable
fun MarketDetailRoute(vm: ConfigViewModel, source: String, card: MarketCard, task: MarketTask?, onBack: () -> Unit, onInstall: (String?, Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val info by produceState<Result<MarketDetail>?>(null, card.name, task?.phase) { value = runCatching { MarketParse.detail(vm.client.market("plugin", JSONObject().put("url", source).put("name", card.name))) } }
    val readme by produceState<String?>(null, card.name) { value = runCatching { vm.client.marketReadme(card.name) }.getOrNull() ?: "" }
    var uninstall by remember { mutableStateOf(false) }
    var force by remember { mutableStateOf<String?>(null) }
    BackHandler(onBack = onBack)
    MarketDetailContent(
        card = info?.getOrNull()?.card ?: card, detail = info?.getOrNull(), loadError = info?.exceptionOrNull()?.message, readme = readme, task = task,
        onBack = onBack, onInstall = { v -> onInstall(v, false) }, onForce = { v -> force = v ?: "" }, onUninstall = { uninstall = true },
    )
    if (uninstall) HDialog("卸载「${card.title}」？", onDismiss = { uninstall = false }, confirmText = "卸载", danger = true, onConfirm = {
        uninstall = false
        scope.launch { vm.toast(vm.client.uninstallFromMarket(card.name).fold({ "已卸载 ${card.title}" }, { it.message ?: "卸载失败" })) }
    }) { Text("会停用并删除插件文件与它的配置记录。", style = HoshinoTheme.type.body, color = HoshinoTheme.colors.text2) }
    force?.let { v ->
        HDialog("仍要安装？", onDismiss = { force = null }, confirmText = "仍要安装", danger = true, onConfirm = { force = null; onInstall(v.ifBlank { null }, true) }) {
            Text("这个版本声明需要 DSH ${card.requires ?: "更新版本"}，当前内核是 $DSH_KERNEL_VERSION。装上后可能无法加载；不行可以随时卸载。", style = HoshinoTheme.type.body, color = HoshinoTheme.colors.text2)
        }
    }
}

// ---------------------------------------------------------------- 详情页（无状态）
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MarketDetailContent(
    card: MarketCard, detail: MarketDetail?, loadError: String?, readme: String?, task: MarketTask?,
    onBack: () -> Unit = {}, onInstall: (String?) -> Unit = {}, onForce: (String?) -> Unit = {}, onUninstall: () -> Unit = {},
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val uri = LocalUriHandler.current
    val scroll = rememberScrollState()
    var readmeOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(c.bg).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(HIcons.Back, "返回", onBack)
            Text(card.title, style = t.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp).then(Modifier.alphaFor(scroll.value > 120)))
            if (card.status == "installed" || card.status == "update") IconBtn(HIcons.Trash, "卸载", onUninstall, tint = c.text3)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).navigationBarsPadding().padding(bottom = 32.dp)) {
            // 头部
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
                MarketIcon(card.icon, card.title, size = 84.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(card.title, style = t.headline.copy(fontWeight = FontWeight.Bold), color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(card.author.ifBlank { card.name }, style = t.caption, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(12.dp))
                    val running = task != null && task.phase !in setOf(MarketTask.Phase.Done, MarketTask.Phase.Failed)
                    if (!card.compatible && card.status == "available" && !running) {
                        // 不兼容：不藏死，给一个克制的灰色「仍要安装」（会再确认一次）。
                        Box(Modifier.width(120.dp).height(36.dp).appChrome(HoshinoShapes.pill, c.fill).clickable { onForce(null) }, contentAlignment = Alignment.Center) {
                            Text("仍要安装", style = t.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = c.text2)
                        }
                    } else MarketActionButton(card, task, { onInstall(null) }, wide = true)
                }
            }
            // 失败原因（逐源）
            if (task?.phase == MarketTask.Phase.Failed) {
                val (title, more) = MarketText.splitError(task.error)
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().appChrome(RoundedCornerShape(14.dp), c.fill).padding(14.dp)) {
                    Text("安装失败：$title", style = t.bodyMedium, color = c.danger)
                    if (more != null) Text(more, style = t.codeSmall, color = c.text2, modifier = Modifier.padding(top = 6.dp))
                    Text("点「获取」重试；网络问题可换索引源或在 设置 › 网络与代理 填代理。", style = t.footnote, color = c.text3, modifier = Modifier.padding(top = 6.dp))
                }
            }
            // 信息条：版本 · 更新 · 分类 · 来源
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp)) {
                InfoCell(if (card.status == "update") "最新版本" else "版本", card.version ?: "—", Modifier.weight(1f))
                InfoDivider(); InfoCell("更新", MarketText.ago(card.published).ifBlank { "—" }, Modifier.weight(1f))
                InfoDivider(); InfoCell("分类", detail?.categoryTitle?.ifBlank { null } ?: card.category.ifBlank { "—" }, Modifier.weight(1f))
                InfoDivider(); InfoCell("来源", detail?.sourceTitle?.ifBlank { null } ?: "—", Modifier.weight(1f))
            }
            MarketDivider(start = 20.dp)
            if (!card.compatible) MarketNoticeBlock("需要更新的内核", "这个插件声明需要 DSH ${card.requires ?: "更新版本"}，当前内核 $DSH_KERNEL_VERSION。可以仍要安装，但可能加载失败。")
            if (card.web) MarketNoticeBlock("只改电脑版网页界面", "它扩展的是 DSH 网页端的界面，Hoshino 是原生界面，装上后通常看不到效果。")
            if (card.description.isNotBlank()) Text(card.description, style = t.body, color = c.text, modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp))
            // README
            MarketSectionTitle("说明")
            when {
                readme == null -> Text("正在读取说明…", style = t.caption, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp))
                readme.isBlank() -> Text("作者没有提供说明文档。", style = t.caption, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp))
                else -> Column(Modifier.padding(horizontal = 20.dp)) {
                    Box(Modifier.fillMaxWidth().then(if (readmeOpen) Modifier else Modifier.heightIn(max = 320.dp)).clip(RoundedCornerShape(2.dp))) { MarkdownText(readme.take(if (readmeOpen) 60_000 else 4_000)) }
                    if (!readmeOpen && readme.length > 600) MarketLink("展开全文", { readmeOpen = true }, Modifier.padding(top = 4.dp))
                }
            }
            // 权限与运行方式
            MarketSectionTitle("权限")
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PermLine(HIcons.Cpu, "在 Hoshino 内核中运行", "与内置插件同等权限：可注册工具、读写工作区、发起网络请求。")
                PermLine(HIcons.Shield, "工具调用仍需你确认", "插件注册的工具走与其它工具相同的审批规则；AI 安装/卸载插件每次都会请求确认。")
                PermLine(HIcons.Lock, "下载经过校验", "插件包来自 npm（多镜像），下载后核对 SHA-512 与 npm 官方一致才安装。")
            }
            // 版本
            if (detail != null && detail.versions.isNotEmpty()) {
                MarketSectionTitle("版本历史")
                detail.versions.take(8).forEachIndexed { i, v ->
                    if (i > 0) MarketDivider(start = 20.dp)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(v.version, style = t.bodyMedium, color = c.text)
                                if (v.version == card.installedVersion) SmallTag("当前")
                                if (v.prerelease) SmallTag("预发布")
                            }
                            Text(listOfNotNull(MarketText.ago(v.published).ifBlank { null }, v.source, if (v.compatible == false) "需要 DSH ${v.engines}" else if (v.loose) "声明 DSH ${v.engines}，同属 0.2.2 预发布线" else null).joinToString(" · "), style = t.footnote, color = if (v.compatible == false) c.warning else c.text3, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (v.version != card.installedVersion && card.status != "provided") MarketLink(if (v.compatible == false) "强制安装" else "安装此版本", { if (v.compatible == false) onForce(v.version) else onInstall(v.version) }, color = if (v.compatible == false) c.text3 else c.accent)
                    }
                }
            } else if (loadError != null) Text(loadError, style = t.caption, color = c.danger, modifier = Modifier.padding(20.dp))
            // 信息
            MarketSectionTitle("信息")
            Column(Modifier.padding(horizontal = 20.dp)) {
                InfoRow("包名", card.name)
                detail?.sourceUrl?.takeIf { it.isNotBlank() }?.let { InfoRow("索引", hostOf(it)) }
                detail?.versions?.firstOrNull { it.version == card.version }?.source?.let { InfoRow("安装来源", it) }
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    detail?.homepage?.takeIf { it.startsWith("https://") }?.let { MarketLink("主页 ↗", { runCatching { uri.openUri(it) } }, Modifier.padding(start = 0.dp)) }
                    detail?.repository?.takeIf { it.startsWith("https://") || it.startsWith("git+https://") }?.let { r -> MarketLink("源代码 ↗", { runCatching { uri.openUri(r.removePrefix("git+").removeSuffix(".git")) } }) }
                }
                if (detail?.keywords?.isNotEmpty() == true) FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    detail.keywords.take(10).forEach { k -> Text(k, style = t.footnote, color = c.text2, modifier = Modifier.appChrome(HoshinoShapes.pill, c.fill).padding(horizontal = 10.dp, vertical = 4.dp)) }
                }
            }
        }
    }
}

private fun Modifier.alphaFor(visible: Boolean): Modifier = this.then(Modifier.graphicsLayer { alpha = if (visible) 1f else 0f })

@Composable private fun InfoCell(label: String, value: String, modifier: Modifier) {
    Column(modifier.padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = HoshinoTheme.type.footnote, color = HoshinoTheme.colors.text3, maxLines = 1)
        Spacer(Modifier.height(4.dp))
        Text(value, style = HoshinoTheme.type.caption.copy(fontWeight = FontWeight.SemiBold), color = HoshinoTheme.colors.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
@Composable private fun InfoDivider() { Box(Modifier.padding(vertical = 4.dp).width(0.5.dp).height(30.dp).background(HoshinoTheme.colors.line)) }
@Composable private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label, style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text3, modifier = Modifier.width(72.dp))
        Text(value, style = HoshinoTheme.type.codeSmall, color = HoshinoTheme.colors.text2, modifier = Modifier.weight(1f))
    }
}
@Composable internal fun SmallTag(text: String) {
    Text(text, style = HoshinoTheme.type.footnote, color = HoshinoTheme.colors.text2, modifier = Modifier.padding(start = 6.dp).appChrome(HoshinoShapes.pill, HoshinoTheme.colors.fill).padding(horizontal = 7.dp, vertical = 1.dp))
}
@Composable private fun PermLine(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String) {
    Row(verticalAlignment = Alignment.Top) {
        HIcon(icon, size = 18.dp, tint = HoshinoTheme.colors.text2, modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.width(12.dp))
        Column { Text(title, style = HoshinoTheme.type.bodyMedium, color = HoshinoTheme.colors.text); Text(body, style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text3) }
    }
}
@Composable private fun MarketNoticeBlock(title: String, body: String) {
    val c = HoshinoTheme.colors
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().appChrome(RoundedCornerShape(14.dp), c.fill).padding(14.dp)) {
        Text(title, style = HoshinoTheme.type.bodyMedium, color = c.text)
        Text(body, style = HoshinoTheme.type.caption, color = c.text2, modifier = Modifier.padding(top = 2.dp))
    }
}
