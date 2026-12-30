package app.hoshino.harness.ui.extensions

import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.ui.components.LocalGlassMenuInputReady
import app.hoshino.harness.ui.components.publicMarketMenuFrost
import app.hoshino.harness.ui.theme.chromeGlass
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.market.MarketActivity
import app.hoshino.harness.market.MarketTask
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.HIcon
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
const val DSH_KERNEL_VERSION = "0.4.0-rc.1"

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

internal fun hostOf(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: url
