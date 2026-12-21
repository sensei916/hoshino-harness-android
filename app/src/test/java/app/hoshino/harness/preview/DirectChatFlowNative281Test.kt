package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.hoshino.harness.core.*
import app.hoshino.harness.ui.chat.ChatScreen
import app.hoshino.harness.ui.chat.ChatViewModel
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeStyle
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class DirectChatFlowNative281Test {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun realChatEntryKeepsDraftReaderAndReplyInTheirSessionAcrossThemes() {
        Hoshino.resetStore()
        val client = Hoshino.client
        fun session() = runBlocking { client.createSession("ws-default","standard", PermissionTier.ReadOnly).id }
        val one = session(); val two = session()
        val store = Hoshino.store
        repeat(32) { n ->
            store.dispatch(HarnessEvent.TurnStarted(one, "turn$n", n+11L, replayed=true))
            store.dispatch(HarnessEvent.UserMessage(one, "u$n", "第 ${n+1} 个历史问题", emptyList()))
            store.dispatch(HarnessEvent.AssistantDelta(one, "a$n", "历史答案 $n")); store.flushNow()
            store.dispatch(HarnessEvent.AssistantDone(one,"a$n"))
            store.dispatch(HarnessEvent.TurnFinished(one,"turn$n",false))
        }
        store.dispatch(HarnessEvent.TurnStarted(one,"active"))
        store.dispatch(HarnessEvent.UserMessage(one,"u-live","进展如何？",emptyList()))
        store.dispatch(HarnessEvent.AssistantDelta(one,"answer","我看过这份记录。")); store.flushNow()
        val style = mutableStateOf(ThemeStyle.Original)
        lateinit var vm: ChatViewModel
        ui.runOnUiThread { vm=ChatViewModel(); vm.openSession(one) }
        ui.setContent { HoshinoTheme(style=style.value, motion=MotionLevel.Off) { ChatScreen(vm,false,{},{}) } }
        fun waitText(text: String) { ui.waitUntil(8_000){ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()} }
        waitText("我看过这份记录。")
        ui.onNodeWithTag("direct-compose-input").performTextInput("只给第一段的草稿")
        ui.runOnIdle { vm.openSession(two); style.value=ThemeStyle.Glass }
        ui.onNodeWithTag("direct-compose-input").assertTextEquals("", includeEditableText=true)
        ui.onNodeWithTag("direct-compose-input").performTextInput("第二段保留这句")
        ui.runOnIdle { vm.openSession(one) }
        ui.runOnIdle { assertEquals(one, vm.currentId.value); assertEquals("只给第一段的草稿", vm.drafts.forSession(one).value.text) }
        ui.waitUntil(6_000) { ui.onNodeWithTag("direct-compose-input").fetchSemanticsNode().config
            .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.EditableText)?.text=="只给第一段的草稿" }
        ui.onNodeWithTag("direct-compose-input").assertTextEquals("只给第一段的草稿")
        ui.onNodeWithTag("direct-transcript").performScrollToKey("u:u0")
        ui.onNodeWithText("第 1 个历史问题").assertIsDisplayed()
        ui.runOnIdle {
            store.dispatch(HarnessEvent.AssistantDelta(one,"answer","先核对两件事。")); store.flushNow()
        }
        ui.onNodeWithText("第 1 个历史问题").assertIsDisplayed()
        val latest = SemanticsMatcher("jump to newest") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == "回到底部"
        }
        ui.onNode(latest,useUnmergedTree=true).performClick()
        waitText("我看过这份记录。先核对两件事。")
        ui.onNodeWithText("我看过这份记录。先核对两件事。").assertIsDisplayed()
        ui.runOnIdle { vm.openSession(two) }
        ui.runOnIdle { assertEquals(two, vm.currentId.value); assertEquals("第二段保留这句", vm.drafts.forSession(two).value.text) }
        ui.waitUntil(6_000) { ui.onNodeWithTag("direct-compose-input").fetchSemanticsNode().config
            .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.EditableText)?.text=="第二段保留这句" }
        ui.onNodeWithTag("direct-compose-input").assertTextEquals("第二段保留这句")
    }

    @Test fun ambiguousSteerIsNotReplayedAndManualRetryStaysWithOriginalFilesAndRoom() {
        val base = Hoshino.client
        val one=runBlocking { base.createSession("ws-default","standard",PermissionTier.ReadOnly).id }
        val two=runBlocking { base.createSession("ws-default","standard",PermissionTier.ReadOnly).id }
        val calls=CopyOnWriteArrayList<Triple<String,String,List<Attachment>>>()
        var uncertain=true
        val message="请求未完成：连接断开，未收到回执"
        Hoshino.client=object: HarnessClient by base {
            override val connection = MutableStateFlow(ConnectionState.Connected)
            override fun describeFailure(failure:Throwable)=message
            override suspend fun steer(sessionId:String,text:String,attachments:List<Attachment>) {
                calls.add(Triple(sessionId,text,attachments)); if(uncertain) throw java.io.IOException("ack lost")
            }
            override suspend fun send(sessionId:String,text:String,attachments:List<Attachment>,options:TurnOptions) {
                calls.add(Triple(sessionId,text,attachments)); if(uncertain) throw java.io.IOException("ack lost")
            }
        }
        Hoshino.resetStore()
        lateinit var vm:ChatViewModel
        val selected=Attachment("original","轨道.csv",AttachmentKind.File)
        val other=Attachment("other","另一份.csv",AttachmentKind.File)
        val complete=CompletableDeferred<Boolean>()
        ui.runOnUiThread {
            vm=ChatViewModel();vm.openSession(one);vm.setModel(ModelRef("fixture","local"))
            Hoshino.store.dispatch(HarnessEvent.TurnStarted(one,"active"))
            vm.attach(selected);vm.send("只取原文件") {complete.complete(it)}
        }
        ui.waitUntil(6000){complete.isCompleted}
        assertFalse(runBlocking { complete.await() })
        assertTrue(Hoshino.store.state(one).value.queued.isEmpty())
        ui.runOnIdle {
            assertTrue(vm.canRetry(message));vm.openSession(two)
            assertFalse(vm.canRetry(message));vm.retryLast(message)
            assertEquals(1,calls.size)
            uncertain=false;vm.openSession(one);vm.attach(other);vm.retryLast(message)
        }
        ui.waitUntil(6000){calls.size==2}
        assertEquals(Triple(one,"只取原文件",listOf(selected)),calls.last())
        assertEquals(listOf(other),vm.composer.value.attachments)
    }

    @Test fun lateCreationDoesNotSwitchBackOrClearTheNewConversation() {
        val base=Hoshino.client
        val other=runBlocking { base.createSession("ws-default","standard",PermissionTier.ReadOnly).id }
        val createStarted=CompletableDeferred<Unit>();val mayCreate=CompletableDeferred<Unit>()
        val sent=CompletableDeferred<String>();val done=CompletableDeferred<Boolean>()
        Hoshino.client=object: HarnessClient by base {
            override val connection=MutableStateFlow(ConnectionState.Connected)
            override suspend fun createSession(workspaceId:String,presetId:String,tier:PermissionTier):SessionInfo {
                createStarted.complete(Unit);mayCreate.await()
                return base.createSession(workspaceId,presetId,tier)
            }
            override suspend fun send(sessionId:String,text:String,attachments:List<Attachment>,options:TurnOptions) {sent.complete(sessionId)}
        }
        Hoshino.resetStore()
        lateinit var vm:ChatViewModel
        ui.runOnUiThread {
            vm=ChatViewModel();vm.newSession();vm.setModel(ModelRef("fixture","local"))
            vm.send("起草第一封信") {done.complete(it)}
        }
        ui.waitUntil(6000){createStarted.isCompleted}
        ui.runOnIdle {
            vm.openSession(other)
            vm.drafts.forSession(other).value=androidx.compose.ui.text.input.TextFieldValue("这个草稿要保留")
            mayCreate.complete(Unit)
        }
        ui.waitUntil(6000){done.isCompleted}
        assertTrue(runBlocking {done.await()});assertNotEquals(other,runBlocking {sent.await()})
        assertEquals(other,vm.currentId.value);assertEquals("这个草稿要保留",vm.drafts.forSession(other).value.text)
    }
}
