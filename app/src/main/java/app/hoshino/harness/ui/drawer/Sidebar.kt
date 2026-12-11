package app.hoshino.harness.ui.drawer

import app.hoshino.harness.ui.theme.pressScale
import app.hoshino.harness.ui.theme.appear
import androidx.compose.ui.draw.shadow
import app.hoshino.harness.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import app.hoshino.harness.ui.components.GlassFlightDropdown
import app.hoshino.harness.ui.components.GlassFlightStaticLabel
import app.hoshino.harness.ui.components.HDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.SessionInfo
import app.hoshino.harness.core.Workspace
import app.hoshino.harness.core.SessionSearchResults
import app.hoshino.harness.core.UiCustomization
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import app.hoshino.harness.ui.chat.ActionSheet
import app.hoshino.harness.ui.chat.MenuEntry
import app.hoshino.harness.ui.chat.Spinner
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.HoshinoWordmark
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.TextInputDialog
import app.hoshino.harness.ui.components.longPressClickable
import app.hoshino.harness.ui.components.relativeTime
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.chat.chatActionGlass
import app.hoshino.harness.ui.chat.chatGlass

enum class SessionAction { Rename, Fork, Export, ExportJson, ExportReplay, Pin, Unpin, Archive, Unarchive, Delete }
private data class SidebarNav(val route:String,val icon:ImageVector?,val label:String)

enum class SessionSort(val label: String) { Updated("按更新时间"), Created("按创建时间"), Title("按标题") }

@Composable
fun Sidebar(
    sessions: List<SessionInfo>,
    workspaces: List<Workspace>,
    currentId: String?,
    isDark: Boolean,
    onNewSession: () -> Unit,
    onOpenSession: (String) -> Unit,
    onNavigate: (String) -> Unit,
    onSessionAction: (SessionInfo, SessionAction) -> Unit,
    onAddWorkspace: (String, String) -> Unit,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier,
    onSearchSessions: suspend (String)->SessionSearchResults = { SessionSearchResults(emptyList()) },
    customization: UiCustomization = UiCustomization(),
    /** 删除一个或多个会话（调用方弹确认）。 */
    onDeleteSessions: (List<SessionInfo>) -> Unit = { list -> list.forEach { onSessionAction(it, SessionAction.Delete) } },
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(SessionSort.Updated) }
    var onlyRunning by rememberSaveable { mutableStateOf(false) }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var showTools by rememberSaveable { mutableStateOf(false) }
    var collapsed by remember { mutableStateOf(setOf<String>()) }
    var actionFor by remember { mutableStateOf<SessionInfo?>(null) }
    var selection by remember { mutableStateOf(SessionSelection()) }
    LaunchedEffect(sessions) { selection = selection.retain(sessions.mapTo(HashSet()) { it.id }) }
    androidx.activity.compose.BackHandler(enabled = selection.active) { selection = selection.clear() }
    var sortMenu by remember { mutableStateOf(false) }
    var addWs by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf(SessionSearchResults(emptyList())) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    val needle=query.trim()
    LaunchedEffect(needle,sessions.size) {
        results=SessionSearchResults(emptyList());searchError=null
        if(needle.isNotEmpty()) {
            searching=true;delay(250)
            try {results=onSearchSessions(needle)} catch(cancelled:CancellationException){throw cancelled} catch(failure:Exception){searchError=failure.message ?: "历史会话搜索失败"} finally {searching=false}
        } else searching=false
    }
    val hits=results.items.associateBy{it.sessionId}
    val groups=workspaces+sessions.map{it.workspaceId}.distinct().filter{id->workspaces.none{it.id==id}}.map{Workspace(it,"历史工作区","")}
    fun ordered(entries:List<SidebarNav>)=entries.filter{entry->customization.sidebar.none{it.route==entry.route && !it.visible}}
        .sortedBy{entry->customization.sidebar.indexOfFirst{it.route==entry.route}.takeIf{it>=0} ?: (customization.sidebar.size+entries.indexOf(entry))}

    val filtered = sessions
        .filter { needle.isBlank() || it.title.contains(needle, ignoreCase = true) || it.id in hits }
        .filter { !onlyRunning || it.running }
        .let { list ->
            when (sort) {
                SessionSort.Updated -> list.sortedByDescending { it.updatedAt }
                SessionSort.Created -> list.sortedByDescending { it.createdAt }
                SessionSort.Title -> list.sortedBy { it.title }
            }
        }
    val sections = sessionSections(filtered)
    val pinned = sections.pinned
    val active = sections.active
    val archived = sections.archived
    val visibleIds = (pinned + active + if (showArchived || needle.isNotBlank()) archived else emptyList()).map { it.id }
    fun rowClick(s: SessionInfo) { if (selection.active) selection = selection.toggle(s.id) else onOpenSession(s.id) }
    fun rowLongClick(s: SessionInfo) { if (selection.active) selection = selection.toggle(s.id) else actionFor = s }

    Column(
        modifier.fillMaxHeight().width(304.dp).chatGlass(
            androidx.compose.foundation.shape.RoundedCornerShape(topEnd = 26.dp, bottomEnd = 26.dp),
            c.surface, emphasized = true, original = Modifier.background(c.bg),
        ).statusBarsPadding().navigationBarsPadding(),
    ) {
        if (selection.active) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(HIcons.Close, "退出多选", { selection = selection.clear() }, tint = c.text2)
                Text("已选 ${selection.ids.size} 个", style = t.bodyMedium, color = c.text, modifier = Modifier.weight(1f))
                Text("全选", style = t.caption, color = c.accent, modifier = Modifier.chatGlass(HoshinoShapes.small, c.accent.copy(alpha = 0.27f), original = Modifier.clip(HoshinoShapes.small)).clickable { selection = selection.selectAll(visibleIds) }.padding(horizontal = 10.dp, vertical = 10.dp))
                IconBtn(HIcons.Trash, "删除所选", { onDeleteSessions(sessions.filter { it.id in selection.ids }); }, tint = c.danger)
            }
        } else Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            HoshinoWordmark(24.dp, Modifier.weight(1f))
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            item {
                // m2.29：「新对话」= 侧栏唯一主操作：浅灰实色填充 + 墨色字 + 蓝色图标点缀，无阴影。
                val newInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                Row(
                    Modifier.padding(horizontal = 12.dp).fillMaxWidth().heightIn(min = 48.dp)
                        .pressScale(newInteraction)
                        .chatGlass(HoshinoShapes.pill, c.accent.copy(alpha = 0.33f), emphasized = true, original = Modifier.clip(HoshinoShapes.pill).background(c.fill))
                        .clickable(newInteraction, androidx.compose.foundation.LocalIndication.current, role = androidx.compose.ui.semantics.Role.Button, onClick = onNewSession).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HIcon(HIcons.Edit2, size = 18.dp, tint = c.accent)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.new_session), style = t.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = c.text)
                }
                Spacer(Modifier.height(10.dp))
                val navItems=ordered(listOf(
                    SidebarNav(Routes.CUSTOM_AI,HIcons.Sparkle,"我的智能体"),
                    SidebarNav(Routes.SQUAD,HIcons.Agents,"群聊工作室"),
                    SidebarNav(Routes.PLUGINS,HIcons.Plug,stringResource(R.string.nav_plugins)),
                    SidebarNav(Routes.SKILLS,HIcons.Sparkle,stringResource(R.string.nav_skills)),
                    SidebarNav(Routes.MCP,HIcons.Server,stringResource(R.string.nav_mcp)),
                    SidebarNav(Routes.WORKFLOWS,HIcons.Layers,"联动流程"),
                    SidebarNav(Routes.SCHEDULES,HIcons.Clock,stringResource(R.string.nav_schedules)),
                    SidebarNav(Routes.GOALS,HIcons.Target,stringResource(R.string.nav_goals)),
                    SidebarNav(Routes.TWEAKS,HIcons.Wrench,"玩机"),
                ))+listOf(SidebarNav(Routes.M2,HIcons.Settings,"M2 配置"))
                val columns=customization.raw.optInt("sidebarColumns",1).coerceIn(1,4)
                if(columns==1)navItems.forEach{entry->NavEntry(entry.icon,entry.label){onNavigate(entry.route)}}
                else navItems.chunked(columns).forEach{group->Row(Modifier.fillMaxWidth().padding(horizontal=12.dp)){group.forEach{entry->Column(Modifier.weight(1f).chatActionGlass().clickable{onNavigate(entry.route)}.padding(10.dp),horizontalAlignment=Alignment.CenterHorizontally){entry.icon?.let{HIcon(it)};Text(entry.label,style=t.caption,color=c.text2)}};repeat(columns-group.size){Spacer(Modifier.weight(1f))}}}
                customization.raw.optJSONArray("pages")?.let{pages->for(i in 0 until pages.length()){val p=pages.getJSONObject(i);NavEntry(HIcons.Layers,p.optString("title")){onNavigate(p.getString("route"))}}}
                NavEntry(HIcons.Terminal, stringResource(R.string.nav_tools), trailing = if (showTools) HIcons.ChevronUp else HIcons.ChevronDown) { showTools = !showTools }
                if (showTools) {
                    ordered(listOf(
                        SidebarNav(Routes.TERMINAL,null,stringResource(R.string.nav_terminal)),
                        SidebarNav(Routes.FILES,null,"文件"),SidebarNav(Routes.SCREENSHOT,null,"截图预览"),SidebarNav(Routes.VIRTUAL_SCREEN,null,"虚拟屏"),
                        SidebarNav(Routes.HOOKS,null,stringResource(R.string.nav_hooks)),
                        SidebarNav(Routes.INSPECTOR,null,stringResource(R.string.nav_inspector)),
                        SidebarNav(Routes.WEB,null,stringResource(R.string.nav_web)),
                        SidebarNav(Routes.MCP_VIEW,null,"MCP 画面"),
                        SidebarNav(Routes.DESKTOP,null,stringResource(R.string.desktop_nav)),
                        SidebarNav(Routes.TASK_EXCHANGE,null,stringResource(R.string.paired_files_nav)),
                        SidebarNav(Routes.LSP,null,stringResource(R.string.nav_lsp)),
                    )).forEach{entry->NavEntry(entry.icon,entry.label,indent=true){onNavigate(entry.route)}}
                }
                Spacer(Modifier.height(8.dp))
                HTextField(query, { query = it }, Modifier.padding(horizontal = 12.dp), placeholder = stringResource(R.string.search_sessions), leading = HIcons.Search)
                if(searching)Text("正在搜索历史内容…",style=t.caption,color=c.text3,modifier=Modifier.padding(horizontal=20.dp,vertical=4.dp))
                searchError?.let{Text(it,style=t.caption,color=c.danger,modifier=Modifier.padding(horizontal=20.dp,vertical=4.dp))}
                if(results.hasMore)Text("还有更多结果，请输入更具体的关键词",style=t.caption,color=c.text3,modifier=Modifier.padding(horizontal=20.dp,vertical=4.dp))
                if(onlyRunning)Text("仅看运行中 · 点击清除此筛选",style=t.caption,color=c.accent,modifier=Modifier.chatActionGlass(emphasized = true).clickable{onlyRunning=false}.padding(horizontal=20.dp,vertical=4.dp))
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.workspaces), style = t.eyebrow, color = c.text2, modifier = Modifier.weight(1f))
                    GlassFlightDropdown(
                        expanded = sortMenu, onDismissRequest = { sortMenu = false },
                        anchor = { IconBtn(HIcons.Sort, "排序与筛选", { sortMenu = true }, tint = c.text3, iconSize = 18.dp) },
                    ) {
                            SessionSort.entries.forEach { s ->
                                DropdownMenuItem(
                                    text = { GlassFlightStaticLabel(s.label, t.body, c.text) },
                                    trailingIcon = { if (s == sort) HIcon(HIcons.Check, size = 16.dp, tint = c.accent) },
                                    onClick = { sort = s; sortMenu = false },
                                )
                            }
                            Hairline()
                            DropdownMenuItem(
                                text = { GlassFlightStaticLabel("仅看运行中", t.body, c.text) },
                                trailingIcon = { if (onlyRunning) HIcon(HIcons.Check, size = 16.dp, tint = c.accent) },
                                onClick = { onlyRunning = !onlyRunning; sortMenu = false },
                            )
                    }
                    IconBtn(HIcons.Plus, "添加工作区", { addWs = true }, tint = c.text3, iconSize = 18.dp)
                }
            }
            if (filtered.isEmpty() && !searching) {
                item {
                    Text(
                        stringResource(if (sessions.isEmpty()) R.string.no_sessions else R.string.no_matching_sessions),
                        style = t.caption, color = c.text3,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
            if (pinned.isNotEmpty()) {
                item(key = "pinned-header") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        HIcon(HIcons.Flag, size = 15.dp, tint = c.text3)
                        Spacer(Modifier.width(8.dp))
                        Text("置顶", style = t.eyebrow, color = c.text2)
                    }
                }
                items(pinned, key = { "p-${it.id}" }) { s ->
                    SessionRow(s, s.id == currentId, onClick = { rowClick(s) }, onLongClick = { rowLongClick(s) }, selecting = selection.active, checked = s.id in selection.ids, onSwipeDelete = { onDeleteSessions(listOf(s)) }, stagger = pinned.indexOf(s))
                    hits[s.id]?.snippet?.takeIf{it.isNotBlank()}?.let{Text(it,style=t.caption,color=c.text3,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(horizontal=20.dp,vertical=4.dp))}
                }
            }
            groups.forEach { ws ->
                val list = active.filter { it.workspaceId == ws.id }
                if (list.isNotEmpty()) {
                    item(key = "ws-${ws.id}") {
                        val isCollapsed = ws.id in collapsed
                        Row(
                            Modifier.fillMaxWidth().chatActionGlass().clickable { collapsed = if (isCollapsed) collapsed - ws.id else collapsed + ws.id }
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            HIcon(HIcons.Folder, size = 15.dp, tint = c.text3)
                            Spacer(Modifier.width(8.dp))
                            Text(ws.name, style = t.eyebrow, color = c.text2, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            HIcon(if (isCollapsed) HIcons.ChevronRight else HIcons.ChevronDown, size = 14.dp, tint = c.text3)
                        }
                    }
                    if (ws.id !in collapsed || needle.isNotBlank()) {
                        items(list, key = { it.id }) { s ->
                            SessionRow(s, s.id == currentId, onClick = { rowClick(s) }, onLongClick = { rowLongClick(s) }, selecting = selection.active, checked = s.id in selection.ids, onSwipeDelete = { onDeleteSessions(listOf(s)) }, stagger = list.indexOf(s))
                            hits[s.id]?.snippet?.takeIf{it.isNotBlank()}?.let{Text(it,style=t.caption,color=c.text3,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(horizontal=20.dp,vertical=4.dp))}
                        }
                    }
                }
            }
            if (archived.isNotEmpty()) {
                item {
                    Row(
                        Modifier.fillMaxWidth().chatActionGlass().clickable { showArchived = !showArchived }.padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HIcon(HIcons.Archive, size = 15.dp, tint = c.text3)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.archived_n, archived.size), style = t.caption, color = c.text3, modifier = Modifier.weight(1f))
                        HIcon(if (showArchived) HIcons.ChevronDown else HIcons.ChevronRight, size = 14.dp, tint = c.text3)
                    }
                }
                if (showArchived || needle.isNotBlank()) {
                    items(archived, key = { "a-${it.id}" }) { s ->
                        SessionRow(s, s.id == currentId, onClick = { rowClick(s) }, onLongClick = { rowLongClick(s) }, selecting = selection.active, checked = s.id in selection.ids, onSwipeDelete = { onDeleteSessions(listOf(s)) }, stagger = archived.indexOf(s))
                        hits[s.id]?.snippet?.takeIf{it.isNotBlank()}?.let{Text(it,style=t.caption,color=c.text3,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(horizontal=20.dp,vertical=4.dp))}
                    }
                }
            }
        }
        Hairline()
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 44.dp).chatGlass(HoshinoShapes.card, original = Modifier.clip(HoshinoShapes.card)).clickable { onNavigate(Routes.SETTINGS) }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                app.hoshino.harness.ui.components.IconTile(HIcons.Settings, c.text2, size = 28.dp)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.settings), style = t.body, color = c.text)
            }
            IconBtn(if (isDark) HIcons.Sun else HIcons.Moon, stringResource(R.string.toggle_theme), onToggleTheme, tint = c.text2)
        }
    }

    actionFor?.let { s ->
        ActionSheet(
            title = s.title,
            entries = listOfNotNull(
                if (s.archived) null else if (s.pinned) MenuEntry("取消置顶", HIcons.Flag) { onSessionAction(s, SessionAction.Unpin) }
                else MenuEntry("置顶", HIcons.Flag) { onSessionAction(s, SessionAction.Pin) },
                MenuEntry("重命名", HIcons.Edit) { onSessionAction(s, SessionAction.Rename) },
                MenuEntry("分享回放网页（离线 HTML）", HIcons.Download) { onSessionAction(s, SessionAction.ExportReplay) },
                MenuEntry("导出为 Markdown", HIcons.Download) { onSessionAction(s, SessionAction.Export) },
                MenuEntry("导出为 JSON", HIcons.Braces) { onSessionAction(s, SessionAction.ExportJson) },
                MenuEntry("分叉会话", HIcons.Fork) { onSessionAction(s, SessionAction.Fork) },
                if (s.archived) MenuEntry("取消归档", HIcons.Archive) { onSessionAction(s, SessionAction.Unarchive) }
                else MenuEntry("归档", HIcons.Archive) { onSessionAction(s, SessionAction.Archive) },
                MenuEntry("多选", HIcons.Check) { selection = selection.start(s.id) },
                MenuEntry("删除", HIcons.Trash, danger = true) { onSessionAction(s, SessionAction.Delete) },
            ),
            onDismiss = { actionFor = null },
        )
    }

    if (addWs) {
        var name by remember { mutableStateOf("") }
        TextInputDialog(
            title = "添加工作区",
            initial = "",
            placeholder = "/storage/emulated/0/Projects/my-app",
            mono = true,
            hint = "输入目录路径（实际接入时使用系统目录选择器 OpenDocumentTree）",
            onDismiss = { addWs = false },
            onConfirm = { path ->
                name = path.trimEnd('/').substringAfterLast('/').ifBlank { "工作区" }
                onAddWorkspace(name, path)
                addWs = false
            },
        )
    }
}

@Composable
private fun NavEntry(icon: ImageVector?, label: String, indent: Boolean = false, trailing: ImageVector? = null, onClick: () -> Unit) {
    val c = HoshinoTheme.colors
    Row(
        Modifier.padding(horizontal = 8.dp).then(if (HoshinoTheme.ambientGlass) Modifier.padding(vertical = 2.dp) else Modifier)
            .fillMaxWidth().heightIn(min = 44.dp)
            .chatGlass(HoshinoShapes.small, original = Modifier.clip(HoshinoShapes.small)).clickable(onClick = onClick)
            .padding(start = if (indent) 50.dp else 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            app.hoshino.harness.ui.components.IconTile(icon, app.hoshino.harness.ui.components.tileTint(label), size = 28.dp)
            Spacer(Modifier.width(12.dp))
        }
        Text(label, style = HoshinoTheme.type.body, color = if (indent) c.text2 else c.text, modifier = Modifier.weight(1f))
        if (trailing != null) HIcon(trailing, size = 14.dp, tint = c.text3)
    }
}

/** 会话行：点按打开（多选时勾选），长按弹出操作（多选时勾选），向左滑出删除（确认后才删）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionRow(
    s: SessionInfo,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    selecting: Boolean = false,
    checked: Boolean = false,
    onSwipeDelete: (() -> Unit)? = null,
    /** m2.22：首次出现时按序号错峰淡入（每行 +45ms，最多 8 行），只动 graphicsLayer。 */
    stagger: Int = 0,
) = Box(Modifier.appear(stagger.coerceAtLeast(0), distance = 8.dp, key = "row-${s.id}")) { SessionRowInner(s, selected, onClick, onLongClick, selecting, checked, onSwipeDelete) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionRowInner(
    s: SessionInfo,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    selecting: Boolean,
    checked: Boolean,
    onSwipeDelete: (() -> Unit)?,
) {
    val c = HoshinoTheme.colors
    if (onSwipeDelete == null || selecting) { SessionRowContent(s, selected, onClick, onLongClick, selecting, checked); return }
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { value ->
        if (value == SwipeToDismissBoxValue.EndToStart) onSwipeDelete()
        false // 不在滑动时直接删：交给确认对话框，行复位。
    })
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            // 只在真正左滑时画红色删除底：静止时也画（哪怕 35% 透明）会从当前会话的半透明强调底、圆角缝里透出红色。
            if (state.dismissDirection == SwipeToDismissBoxValue.EndToStart) Row(Modifier.fillMaxSize().padding(horizontal = 8.dp).chatGlass(
                    HoshinoShapes.small, c.danger.copy(alpha = 0.52f), emphasized = true,
                    original = Modifier.clip(HoshinoShapes.small).background(c.danger.copy(alpha = (0.35f + state.progress * 0.65f).coerceIn(0f, 1f))),
                ).padding(end = 18.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                val dangerInk = if (HoshinoTheme.ambientGlass) c.danger else c.onAccent
                HIcon(HIcons.Trash, size = 18.dp, tint = dangerInk)
                Spacer(Modifier.width(6.dp))
                Text("删除", style = HoshinoTheme.type.caption, color = dangerInk)
            }
        },
    ) { SessionRowContent(s, selected, onClick, onLongClick, selecting, checked) }
}

@Composable
private fun SessionRowContent(s: SessionInfo, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, selecting: Boolean, checked: Boolean) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    // m2.21：当前会话淡强调底 + 强调色标题（颜色过渡），其余透明。
    val rowBg by androidx.compose.animation.animateColorAsState(if (selected || checked) c.accentSoft else c.bg, app.hoshino.harness.ui.theme.HoshinoMotion.tween(HoshinoTheme.motion), label = "session-row")
    Row(
        Modifier
            .padding(horizontal = 8.dp)
            .fillMaxWidth()
            .then(if (HoshinoTheme.ambientGlass) Modifier.padding(vertical = 2.dp) else Modifier)
            .chatGlass(
                HoshinoShapes.small, if (selected || checked) c.accent.copy(alpha = 0.37f) else c.surface,
                emphasized = selected || checked,
                original = Modifier.clip(HoshinoShapes.small).background(rowBg),
            )
            .longPressClickable(onClick = onClick, onLongClick = onLongClick)
            .heightIn(min = 44.dp)
            .padding(start = if (selecting) 8.dp else 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            Box(
                Modifier.size(20.dp).chatGlass(
                    HoshinoShapes.small, if (checked) c.accent.copy(alpha = 0.48f) else c.surface, emphasized = checked,
                    original = Modifier.clip(HoshinoShapes.small).background(if (checked) c.accent else c.surface)
                        .border(1.5.dp, if (checked) c.accent else c.text3, HoshinoShapes.small),
                ), contentAlignment = Alignment.Center,
            ) {
                if (checked) HIcon(HIcons.Check, size = 13.dp, tint = if (HoshinoTheme.ambientGlass) c.text else c.onAccent)
            }
            Spacer(Modifier.width(8.dp))
        }
        if (s.pinned && !selecting) { HIcon(HIcons.Flag, size = 12.dp, tint = c.text3); Spacer(Modifier.width(4.dp)) }
        Text(s.title, style = if (selected) t.body.copy(fontWeight = FontWeight.SemiBold) else t.body, color = if (selected) c.accent else c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        if (s.running) {
            Spinner(10.dp)
        } else {
            Text(relativeTime(s.updatedAt), style = t.codeSmall, color = c.text3)
        }
    }
}

@Composable
fun RunningDot() {
    val c = HoshinoTheme.colors
    Box(Modifier.size(6.dp).clip(CircleShape).background(c.accent))
}
