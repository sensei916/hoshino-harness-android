@file:JvmName("ChatScreenKt")
@file:JvmMultifileClass

package app.hoshino.harness.ui.chat

import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.semantics
import app.hoshino.harness.ui.theme.appear
import app.hoshino.harness.ui.theme.containerEnter
import app.hoshino.harness.ui.components.cardSurface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.runtime.key
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.core.Hoshino
import kotlinx.coroutines.launch

/** 过程组显示配置（来自 UI 覆盖 DSL）；包成不可变类型，避免 JSONObject/Map 参数让每一行都无法跳过重组。 */
@androidx.compose.runtime.Immutable
data class ProcessDisplay(val display: String = "collapsed", val types: Map<String, Boolean> = emptyMap())

/** 测试钩子：每次某一行实际重组时回调该行 key（生产环境为 null，零开销）。 */
val LocalRecomposeProbe = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

/** 在自己的重组作用域里读取会话状态：流式更新只重组消息列表，不牵动 ChatScreen 其余部分。 */
@Composable
internal fun SessionMessages(session: androidx.compose.runtime.State<app.hoshino.harness.core.SessionState>, actions: MessageActions, modifier: Modifier = Modifier, sessionId: String = "") {
    MessageList(state = session.value, actions = actions, modifier = modifier, sessionId = sessionId)
}

/** 兼容入口：只读视图传入扁平条目。 */
@Composable
fun MessageList(chatItems: List<app.hoshino.harness.core.ChatItem>, actions: MessageActions, modifier: Modifier = Modifier, sessionId: String = "") {
    val state = remember(chatItems) { app.hoshino.harness.core.SessionState.of(chatItems) }
    MessageList(state = state, actions = actions, modifier = modifier, sessionId = sessionId)
}

/**
 * 消息流：reverseLayout 保证流式输出时锚定底部；右侧轮次刻度；回到底部浮钮。
 *
 * 每轮拆成多行（用户消息 / 过程组 / 动作卡 / 回答 / 文件卡 / 用量），每行一个 LazyColumn item，带稳定 key 与 contentType。
 * [TurnPresenter] 按轮次实例缓存：流式更新只重算当前轮，已完成轮次的行对象不变，Compose 直接跳过。
 * 交付文件卡渲染在产生它的那一轮的回答下面（不再常驻列表底部）。
 */
@Composable
fun MessageList(state: app.hoshino.harness.core.SessionState, actions: MessageActions, modifier: Modifier = Modifier, sessionId: String = "") {
    val c = HoshinoTheme.colors
    val listState = key(sessionId) { rememberLazyListState() }
    val scope = rememberCoroutineScope()
    val presenter = remember(sessionId) { TurnPresenter() }
    val collapse by ChatDisplayPrefs.collapseApprovals.collectAsStateWithLifecycle()
    val turns = remember(presenter, state.turns, state.deliveries, state.turnMarks, state.running, state.pendingTurn, collapse) { presenter.present(state, collapse) }
    val index = remember(sessionId) { TranscriptIndex() }
    val frame = remember(index, turns) { index.frame(turns) }
    val rows = frame.rows
    val custom by Hoshino.client.uiCustomization.collectAsStateWithLifecycle()
    val processDisplay = remember(custom) {
        val process = custom.raw.optJSONObject("process")
        val types = process?.optJSONObject("types")
        ProcessDisplay(process?.optString("display", "collapsed") ?: "collapsed", types?.keys()?.asSequence()?.associateWith { types.optBoolean(it, false) }.orEmpty())
    }
    val atBottom by remember(listState) { derivedStateOf { !listState.canScrollBackward } }
    val keyboard = LocalSoftwareKeyboardController.current
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val dismissKeyboard = remember(keyboard, ime, density) {
        object : NestedScrollConnection {
            private var downward = 0f

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                downward = if (ime.getBottom(density) > 0 && available.y > 0f) downward + available.y else 0f
                if (downward >= with(density) { 28.dp.toPx() }) {
                    keyboard?.hide()
                    downward = 0f
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                downward = 0f
                return Velocity.Zero
            }
        }
    }
    // Never animate old history on a delayed replay or when scrolling back to it. Only new rows
    // of the live turn are eligible; the seed/seen set is bounded to that turn, not the transcript.
    val latest = turns.lastOrNull()
    val activeTurnKey = state.turns.lastOrNull()?.key
    val liveEntrance = state.running && !(state.pendingTurn?.replayed ?: state.turnMarks.lastOrNull()?.replayed ?: false)
    val seen = remember(sessionId, activeTurnKey) { latest?.rows?.mapTo(HashSet()) { it.key } ?: HashSet() }

    // m2.22：换会话时整块消息区做一次「容器展开」（graphicsLayer，不重组列表）。
    Box(modifier.then(Modifier.containerEnter(sessionId))) {
        androidx.compose.runtime.CompositionLocalProvider(LocalChatSessionId provides sessionId) {
            LazyColumn(state = listState, reverseLayout = true, modifier = Modifier.fillMaxSize().testTag("direct-transcript").nestedScroll(dismissKeyboard)) {
                item(key = "bottom-spacer", contentType = "spacer") { Spacer(Modifier.height(8.dp)) }
                items(rows, key = { it.key }, contentType = { it.contentType }) { row ->
                    // m2.21：打开会话时已有的行不动；之后新出现的行（新消息、新卡片）淡入上移一次。只动 graphicsLayer，不重排。
                    val fresh = remember(sessionId, row.key) {
                        liveEntrance && atBottom && row.turnKey == activeTurnKey && row.key !in seen
                    }
                    if (row.turnKey == activeTurnKey) androidx.compose.runtime.SideEffect { seen.add(row.key) }
                    // 宽屏时消息列居中、最宽 820dp（手机竖屏不受影响）。
                    Box(Modifier.fillMaxWidth().then(if (fresh) Modifier.appear(key = row.key, distance = 18.dp) else Modifier), contentAlignment = Alignment.TopCenter) { Box(Modifier.widthIn(max = 820.dp).fillMaxWidth()) { ChatRowView(row, actions, processDisplay) } }
                }
                item(key = "top-spacer", contentType = "spacer") { Spacer(Modifier.height(12.dp)) }
            }
        }

        // Bound composition to the viewport and keep the oldest/newest jump even in very long chats.
        BoxWithConstraints(Modifier.align(Alignment.CenterEnd).padding(end = 2.dp)) {
            val capacity = if (maxHeight.value.isFinite()) {
                ((maxHeight.value + 2f) / 14f).toInt().coerceIn(0, MAX_TURN_JUMPS)
            } else MAX_TURN_JUMPS
            val jumps = remember(frame, capacity) { frame.jumps(capacity) }
            if (jumps.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    jumps.forEach { jump ->
                        key(jump.turnNumber) {
                            Box(
                                Modifier.size(width = 20.dp, height = 12.dp)
                                    .chatGlass(HoshinoShapes.pill, c.surface)
                                    .clickable(onClickLabel = "跳到第 ${jump.turnNumber} 轮") {
                                        scope.launch { listState.animateScrollToItem(jump.listIndex) }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(Modifier.size(width = 10.dp, height = 2.dp).clip(HoshinoShapes.pill).background(c.text3))
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = !atBottom,
            enter = fadeIn() + scaleIn(initialScale = 0.6f, animationSpec = app.hoshino.harness.ui.theme.HoshinoMotion.spring<Float>(HoshinoTheme.motion)),
            exit = fadeOut() + scaleOut(targetScale = 0.6f),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
        ) {
            Box(
                Modifier.size(40.dp).cardSurface(c, CircleShape)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "回到底部") { scope.launch { listState.animateScrollToItem(0) } },
                contentAlignment = Alignment.Center,
            ) {
                HIcon(HIcons.ArrowDown, size = 18.dp, tint = c.text)
            }
        }
    }
}

@Composable
private fun ChatRowView(row: ChatRow, actions: MessageActions, process: ProcessDisplay) {
    LocalRecomposeProbe.current?.let { probe -> androidx.compose.runtime.SideEffect { probe(row.key) } }
    when (row) {
        is ChatRow.UserRow -> ChatItemView(row.item, actions)
        is ChatRow.ProcessRow -> StepStream(row, actions, process.display)
        is ChatRow.ItemRow -> ChatItemView(row.item, actions)
        is ChatRow.FilesRow -> DeliveredFiles(row.files)
    }
}
