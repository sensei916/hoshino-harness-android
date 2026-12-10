package app.hoshino.harness.ui.extensions

import app.hoshino.harness.ui.appGlassOnly
import app.hoshino.harness.ui.appChrome
import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.ui.components.LocalGlassMenuInputReady
import app.hoshino.harness.ui.components.publicMarketMenuFrost
import app.hoshino.harness.ui.theme.chromeGlass
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import app.hoshino.harness.ui.components.GlassFlightDropdown
import app.hoshino.harness.ui.components.GlassFlightStaticLabel
import app.hoshino.harness.ui.components.HDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.Plugin
import app.hoshino.harness.core.PluginSource
import app.hoshino.harness.market.MarketActivity
import app.hoshino.harness.market.MarketNetSettings
import app.hoshino.harness.market.MarketTask
import app.hoshino.harness.market.MarketUrls
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.MarkdownText
import app.hoshino.harness.ui.components.TextInputDialog
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.json.JSONObject

// ================================================================ m2.29 插件市场
// 结构：发现（搜索 · 分类 · 热门/最新/名称 · 列表 · 详情页）/ 已安装（可更新、全部更新、启停、卸载）/ 索引源与下载设置。
// 下载全走 App（多源测速 + 校验），内核只解析与安装；同一条链路 AI 工具也在用（plugin_market*）。
// 界面拆成「有状态外壳」+「无状态内容」，后者给截图测试直接渲染。

private const val PAGE = 30
const val DSH_KERNEL_VERSION = "0.2.2-alpha.2"

// ---------------------------------------------------------------- 发现（有状态）
@Composable
fun ColumnScope.PluginMarketTab(vm: ConfigViewModel) {
    val scope = rememberCoroutineScope()
    val tasks by MarketActivity.tasks.collectAsStateWithLifecycle()
    var sources by remember { mutableStateOf<List<MarketSource>>(emptyList()) }
    var sourceUrl by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(MarketSort.Popular.id) }
    var showWeb by rememberSaveable { mutableStateOf(false) }
    var page by remember { mutableStateOf<MarketPage?>(null) }
    var rows by remember { mutableStateOf<List<MarketCard>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var manage by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<MarketCard?>(null) }
    var confirm by remember { mutableStateOf<MarketCard?>(null) }
    val list = rememberLazyListState()

    suspend fun loadSources() = runCatching { MarketParse.sources(vm.client.market("sources")) }
        .onSuccess { sources = it; if (sourceUrl.isBlank() || it.none { s -> s.url == sourceUrl }) sourceUrl = it.firstOrNull()?.url.orEmpty() }
        .onFailure { error = it.message ?: "内核未就绪"; loading = false }
    LaunchedEffect(Unit) { loadSources() }

    suspend fun fetch(offset: Int, refresh: Boolean = false) {
        if (sourceUrl.isBlank()) return
        loading = true
        val args = JSONObject().put("url", sourceUrl).put("q", query).put("offset", offset).put("limit", PAGE).put("sort", sort).put("hideWeb", !showWeb)
        if (category.isNotBlank()) args.put("category", category)
        if (refresh) args.put("refresh", true)
        runCatching { MarketParse.page(vm.client.market("query", args)) }
            .onSuccess { p -> page = p; rows = if (offset == 0) p.cards else (rows + p.cards).distinctBy { it.name }; error = null }
            .onFailure { if (offset == 0) { rows = emptyList(); page = null }; error = it.message ?: "索引读取失败" }
        loading = false
    }
    LaunchedEffect(sourceUrl, query, category, sort, showWeb, reload) {
        delay(if (query.isBlank()) 0 else 280)
        fetch(0, refresh = reload > 0)
        list.scrollToItem(0)
    }
    val nearEnd by remember { derivedStateOf { val info = list.layoutInfo; val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0; info.totalItemsCount > 0 && last >= info.totalItemsCount - 6 } }
    LaunchedEffect(list) { snapshotFlow { nearEnd }.distinctUntilChanged().filter { it }.collect { if (!loading && rows.size < (page?.total ?: 0)) fetch(rows.size) } }
    // 安装完成后刷新当前页的状态（已安装/可更新）。
    LaunchedEffect(tasks.values.count { it.phase == MarketTask.Phase.Done }) { if (rows.isNotEmpty()) fetch(0) }

    fun install(card: MarketCard, version: String?, force: Boolean) {
        scope.launch {
            val r = vm.client.installFromMarket(sourceUrl, card.name, version, force)
            vm.toast(r.fold({ "已安装 ${card.title}" }, { MarketText.splitError(it.message).first }))
        }
    }

    MarketDiscoverContent(
        sources = sources, sourceUrl = sourceUrl, query = query, category = category, sort = sort, page = page, rows = rows,
        loading = loading, error = error, tasks = tasks, showWeb = showWeb, listState = list,
        onQuery = { query = it }, onCategory = { category = it }, onSort = { sort = it }, onSource = { category = ""; sourceUrl = it },
        onShowWeb = { showWeb = it }, onRetry = { reload++ }, onManageSources = { manage = true },
        onOpen = { detail = it }, onAction = { card -> if (card.status == "update") install(card, null, false) else confirm = card },
    )

    detail?.let { card ->
        Dialog(onDismissRequest = { detail = null }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            MarketDetailRoute(vm, sourceUrl, card, tasks[card.name], onBack = { detail = null }, onInstall = { v, force -> if (card.status == "update" && v == null) install(card, null, false) else install(card, v, force) })
        }
    }
    confirm?.let { card ->
        MarketInstallDialog(card, onDismiss = { confirm = null }, onConfirm = { confirm = null; install(card, null, false) })
    }
    if (manage) MarketSourcesRoute(vm, sources, onChanged = { list -> sources = list; if (list.none { it.url == sourceUrl }) sourceUrl = list.firstOrNull()?.url.orEmpty() }, onDismiss = { manage = false; reload++ })
}

// ---------------------------------------------------------------- 发现（无状态内容）
@Composable
fun ColumnScope.MarketDiscoverContent(
    sources: List<MarketSource>, sourceUrl: String, query: String, category: String, sort: String, page: MarketPage?, rows: List<MarketCard>,
    loading: Boolean, error: String?, tasks: Map<String, MarketTask>, showWeb: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    onQuery: (String) -> Unit = {}, onCategory: (String) -> Unit = {}, onSort: (String) -> Unit = {}, onSource: (String) -> Unit = {},
    onShowWeb: (Boolean) -> Unit = {}, onRetry: () -> Unit = {}, onManageSources: () -> Unit = {},
    onOpen: (MarketCard) -> Unit = {}, onAction: (MarketCard) -> Unit = {},
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var sourceMenu by remember { mutableStateOf(false) }
    val current = sources.firstOrNull { it.url == sourceUrl }
    val glassMenu = HoshinoTheme.allowsLiquid(LiquidSurface.MarketSourceMenu) && HoshinoTheme.motion.enabled
    MarketSearchField(query, onQuery, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 10.dp), placeholder = "搜索插件、作者、关键词")
    if (page?.categories?.isNotEmpty() == true) MarketChips(page.categories, category, onCategory, Modifier.padding(bottom = 4.dp))
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassFlightDropdown(
            expanded = sourceMenu,
            onDismissRequest = { sourceMenu = false },
            modifier = Modifier.weight(1f),
            surface = LiquidSurface.MarketSourceMenu,
            anchor = {
                Row(Modifier.clip(HoshinoShapes.small)
                    .chromeGlass(LiquidSurface.MarketSourceMenu, HoshinoShapes.small, strength = .7f)
                    .clickable { sourceMenu = true }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (page != null) "${"%,d".format(page.total)} 个 · ${current?.title ?: page.title}" else current?.title ?: "插件市场",
                        style = t.caption, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(2.dp))
                    HIcon(HIcons.ChevronDown, size = 14.dp, tint = c.text3)
                }
            },
        ) {
            sources.forEach { s ->
                DropdownMenuItem(
                    enabled = LocalGlassMenuInputReady.current,
                    // Index names/errors may be private: no retained closing ink.
                    text = { Column {
                        Text(s.title, style = t.body, color = c.text)
                        Text(s.count?.let { "$it 个插件" } ?: s.error?.let { "读取失败" } ?: hostOf(s.url),
                            style = t.footnote, color = if (glassMenu) c.text else if (s.error != null) c.danger else c.text3)
                    } },
                    trailingIcon = { if (s.url == sourceUrl) HIcon(HIcons.Check, size = 16.dp, tint = c.text) },
                    onClick = { sourceMenu = false; onSource(s.url) },
                )
            }
            DropdownMenuItem(
                enabled = LocalGlassMenuInputReady.current,
                text = { GlassFlightStaticLabel("索引源与下载…", t.body, c.text) },
                leadingIcon = { HIcon(HIcons.Settings, size = 18.dp) },
                onClick = { sourceMenu = false; onManageSources() },
            )
        }
        MarketTextTabs(MarketSort.entries.map { it.id to it.label }, sort, onSort)
    }
    if (page?.stale == true) MarketNotice("离线 · 显示 ${page.fetchedAt?.let { MarketText.ago(it / 1000) } ?: "之前"}的缓存", "重试", onRetry)
    Box(Modifier.fillMaxWidth().weight(1f)
        .publicMarketMenuFrost(visible = glassMenu && sourceMenu && current?.builtin == true &&
            !showWeb && rows.isNotEmpty() && error == null)) {
        when {
            rows.isEmpty() && loading -> Column(Modifier.fillMaxSize().padding(top = 4.dp)) { repeat(7) { MarketSkeletonRow() } }
            rows.isEmpty() && error != null -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { MarketErrorState(error, onRetry, onManageSources) }
            rows.isEmpty() -> Column(Modifier.fillMaxWidth().padding(top = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                HIcon(HIcons.Search, size = 28.dp, tint = c.text3)
                Spacer(Modifier.height(10.dp))
                Text(if (query.isBlank()) "这个分类还没有插件" else "没有找到「$query」", style = t.bodyMedium, color = c.text)
                Text("换个关键词，或切换索引源试试", style = t.caption, color = c.text3, modifier = Modifier.padding(top = 4.dp))
            }
            else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 2.dp, bottom = 40.dp)) {
                itemsIndexed(rows, key = { _, it -> it.name }, contentType = { _, _ -> "row" }) { i, p ->
                    if (i > 0) MarketDivider()
                    MarketRow(p, tasks[p.name], onOpen = { onOpen(p) }, onAction = { onAction(p) })
                }
                if (rows.size < (page?.total ?: 0)) item(key = "more") { MarketSkeletonRow() }
                else if ((page?.hiddenWeb ?: 0) > 0 && !showWeb) item(key = "web") {
                    Spacer(Modifier.height(8.dp))
                    MarketNotice("另有 ${page!!.hiddenWeb} 个插件只改电脑版网页界面，在手机上没有效果，已隐藏", "显示", { onShowWeb(true) })
                } else if (showWeb) item(key = "web-off") { Spacer(Modifier.height(8.dp)); MarketNotice("正在显示仅网页端插件", "隐藏", { onShowWeb(false) }) }
            }
        }
    }
}

private fun hostOf(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: url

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
@Composable private fun SmallTag(text: String) {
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

// ---------------------------------------------------------------- 已安装（有状态）
@Composable
fun ColumnScope.MarketInstalledTab(vm: ConfigViewModel, onDiscover: () -> Unit, onConfig: (Plugin) -> Unit) {
    val scope = rememberCoroutineScope()
    val plugins by vm.plugins.collectAsStateWithLifecycle()
    val tasks by MarketActivity.tasks.collectAsStateWithLifecycle()
    var market by remember { mutableStateOf<List<InstalledPlugin>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var remove by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(refresh, plugins.size, tasks.values.count { it.phase == MarketTask.Phase.Done }) {
        market = runCatching { MarketParse.installed(vm.client.market("installed")) }.getOrElse { emptyList() }
    }
    fun update(list: List<InstalledPlugin>) = scope.launch {
        var ok = 0; var fail: String? = null
        for (p in list) { val r = vm.client.installFromMarket(p.source ?: continue, p.name, null); if (r.isSuccess) ok++ else fail = "${p.title}：" + MarketText.splitError(r.exceptionOrNull()?.message).first }
        vm.toast(fail?.let { "已更新 $ok 个；$it" } ?: "已更新 $ok 个插件"); refresh++
    }
    MarketInstalledContent(
        market = market, plugins = plugins, tasks = tasks,
        onToggle = { id, on -> vm.run { setPluginEnabled(id, on) } },
        onUpdate = { update(listOf(it)) }, onUpdateAll = { update(market.orEmpty().filter { it.update }) },
        onRemove = { name, title -> remove = name to title }, onConfig = onConfig, onDiscover = onDiscover,
    )
    remove?.let { (name, title) ->
        HDialog("卸载「$title」？", onDismiss = { remove = null }, confirmText = "卸载", danger = true, onConfirm = {
            remove = null
            scope.launch {
                val isMarket = market.orEmpty().any { it.name == name }
                val r = if (isMarket) vm.client.uninstallFromMarket(name) else runCatching { vm.client.removePlugin(name) }
                vm.toast(r.fold({ "已卸载 $title" }, { it.message ?: "卸载失败" })); refresh++
            }
        }) { Text("会停用并删除插件文件。", style = HoshinoTheme.type.body, color = HoshinoTheme.colors.text2) }
    }
}

// ---------------------------------------------------------------- 已安装（无状态）
@Composable
fun ColumnScope.MarketInstalledContent(
    market: List<InstalledPlugin>?, plugins: List<Plugin>, tasks: Map<String, MarketTask>,
    onToggle: (String, Boolean) -> Unit = { _, _ -> }, onUpdate: (InstalledPlugin) -> Unit = {}, onUpdateAll: () -> Unit = {},
    onRemove: (String, String) -> Unit = { _, _ -> }, onConfig: (Plugin) -> Unit = {}, onDiscover: () -> Unit = {},
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var builtinOpen by rememberSaveable { mutableStateOf(false) }
    val marketIds = market.orEmpty().map { it.id }.toSet()
    val others = plugins.filter { it.source != PluginSource.BuiltIn && it.id !in marketIds }
    val builtins = plugins.filter { it.source == PluginSource.BuiltIn }
    val updates = market.orEmpty().filter { it.update }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 40.dp)) {
        if (updates.isNotEmpty()) item(key = "updates") {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp).fillMaxWidth().appChrome(RoundedCornerShape(16.dp), c.fill).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${updates.size} 个插件可更新", style = t.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = c.text)
                    Text(updates.take(3).joinToString("、") { it.title } + if (updates.size > 3) " 等" else "", style = t.caption, color = c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(Modifier.height(32.dp).appChrome(HoshinoShapes.pill, c.accent, emphasized = true).clickable(onClick = onUpdateAll).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    Text("全部更新", style = t.caption.copy(fontWeight = FontWeight.SemiBold), color = c.onAccent)
                }
            }
        }
        if (market == null) item(key = "loading") { repeat(3) { MarketSkeletonRow() } }
        else if (market.isEmpty() && others.isEmpty()) item(key = "empty") {
            Column(Modifier.fillMaxWidth().padding(top = 56.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(56.dp).appChrome(RoundedCornerShape(28.dp), c.fill), contentAlignment = Alignment.Center) { HIcon(HIcons.Plug, size = 24.dp, tint = c.text2) }
                Spacer(Modifier.height(12.dp))
                Text("还没有安装插件", style = t.title, color = c.text)
                Text("在「发现」里找找，或直接让 AI 帮你装。", style = t.caption, color = c.text3, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(14.dp))
                Box(Modifier.height(38.dp).appChrome(HoshinoShapes.pill, c.text, emphasized = true).clickable(onClick = onDiscover).padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
                    Text("去发现", style = t.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = c.bg)
                }
            }
        }
        if (market?.isNotEmpty() == true) {
            item(key = "h-market") { MarketSectionTitle("来自插件市场") }
            itemsIndexed(market, key = { _, it -> "m:" + it.name }) { i, p ->
                if (i > 0) MarketDivider()
                val plugin = plugins.firstOrNull { it.id == p.id }
                InstalledRow(
                    icon = p.icon, title = p.title, subtitle = if (p.update) "v${p.version} → v${p.latest}" else listOfNotNull(p.version?.let { "v$it" }, p.author.ifBlank { null }).joinToString(" · "),
                    description = p.description, enabled = plugin?.enabled ?: true, task = tasks[p.name], update = p.update,
                    onToggle = plugin?.let { pl -> { on: Boolean -> onToggle(pl.id, on) } }, onUpdate = { onUpdate(p) },
                    onConfig = plugin?.let { pl -> { onConfig(pl) } }, onRemove = { onRemove(p.name, p.title) },
                )
            }
        }
        if (others.isNotEmpty()) {
            item(key = "h-other") { MarketSectionTitle("Git / 本地") }
            itemsIndexed(others, key = { _, it -> "o:" + it.id }) { i, p ->
                if (i > 0) MarketDivider()
                InstalledRow(p.icon(), p.name, listOf(p.source.label, p.version).joinToString(" · "), p.description, p.enabled, null, false,
                    onToggle = { on -> onToggle(p.id, on) }, onUpdate = {}, onConfig = { onConfig(p) }, onRemove = { onRemove(p.id, p.name) })
            }
        }
        if (builtins.isNotEmpty()) {
            item(key = "h-builtin") {
                MarketSectionTitle("内置组件") { MarketLink(if (builtinOpen) "收起" else "${builtins.size} 个 · 展开", { builtinOpen = !builtinOpen }, color = c.text3) }
            }
            if (builtinOpen) itemsIndexed(builtins, key = { _, it -> "b:" + it.id }) { i, p ->
                if (i > 0) MarketDivider(start = 20.dp)
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = t.body, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${p.pkg} · ${p.version}", style = t.footnote, color = c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private fun Plugin.icon() = ""

@Composable
private fun InstalledRow(
    icon: String, title: String, subtitle: String, description: String, enabled: Boolean, task: MarketTask?, update: Boolean,
    onToggle: ((Boolean) -> Unit)?, onUpdate: () -> Unit, onConfig: (() -> Unit)?, onRemove: () -> Unit,
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        MarketIcon(icon, title)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = t.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = if (enabled) c.text else c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = t.footnote, color = if (update) c.accent else c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (description.isNotBlank()) Text(description, style = t.caption, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val running = task != null && task.phase !in setOf(MarketTask.Phase.Done, MarketTask.Phase.Failed)
        if (running) { MarketRing(task?.fraction); Spacer(Modifier.width(8.dp)) }
        if (onToggle != null) HSwitch(enabled, onToggle)
        GlassFlightDropdown(
            expanded = menu,
            onDismissRequest = { menu = false },
            anchor = { IconBtn(HIcons.More, "更多", { menu = true }, tint = c.text3) },
        ) {
            if (update) DropdownMenuItem(
                text = { GlassFlightStaticLabel("更新", t.body, c.text) },
                leadingIcon = { HIcon(HIcons.Download, size = 18.dp) },
                onClick = { menu = false; onUpdate() },
            )
            if (onConfig != null) DropdownMenuItem(
                text = { GlassFlightStaticLabel("配置文件", t.body, c.text) },
                leadingIcon = { HIcon(HIcons.File, size = 18.dp) },
                onClick = { menu = false; onConfig() },
            )
            DropdownMenuItem(
                text = { GlassFlightStaticLabel("卸载", t.body, c.danger) },
                leadingIcon = { HIcon(HIcons.Trash, size = 18.dp, tint = c.danger) },
                onClick = { menu = false; onRemove() },
            )
        }
    }
}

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
