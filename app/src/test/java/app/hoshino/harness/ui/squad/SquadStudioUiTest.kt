package app.hoshino.harness.ui.squad

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.hoshino.harness.preview.PreviewApplication
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Offline only. The fixture exercises the production Compose actions and their error/acceptance
 * paths. It is not a model provider, a captured device session, or evidence of a model answering. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application=PreviewApplication::class,sdk=[36],qualifiers="w390dp-h844dp-port-320dpi")
class SquadStudioUiTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private class Fixture(initial:SquadState) : SquadController {
        override val state=MutableStateFlow(initial)
        val commands=mutableListOf<SquadAction>()
        var reject=false
        override suspend fun perform(action:SquadAction):Result<String?> {
            commands.add(action)
            return when(action){
                is SquadAction.Create->{
                    state.value=state.value.copy(rooms=listOf(SquadRoom("room",action.name,action.members.map{SquadMember(it)},action.mode,rounds=action.rounds)))
                    Result.success("room")
                }
                is SquadAction.Pause->{state.value=state.value.copy(rooms=state.value.rooms.map{it.copy(paused=action.paused)});Result.success(null)}
                is SquadAction.Route->{state.value=state.value.copy(rooms=state.value.rooms.map{it.copy(mode=action.mode,rounds=action.rounds)});Result.success(null)}
                is SquadAction.Delete->{
                    if(state.value.rooms.first{it.id==action.roomId}.busy)Result.failure(IllegalStateException("正在运行"))
                    else {state.value=state.value.copy(rooms=state.value.rooms.filterNot{it.id==action.roomId});Result.success(null)}
                }
                is SquadAction.Rename->{state.value=state.value.copy(rooms=state.value.rooms.map{if(it.id==action.roomId)it.copy(name=action.name)else it});Result.success(null)}
                is SquadAction.EditMember->{
                    if(reject) Result.failure(IllegalStateException("保存暂不可用"))
                    else {state.value=state.value.copy(rooms=state.value.rooms.map{r->if(r.id!=action.roomId)r else
                        r.copy(members=r.members.map{m->if(m.spec.id!=action.memberId)m else m.copy(spec=m.spec.copy(name=action.name,avatar=action.avatar,effort=action.effort))})})
                        Result.success(null)}
                }
                is SquadAction.Send->if(reject) Result.failure(IllegalStateException("内核暂不可用")) else Result.success(null)
                else->Result.success(null)
            }
        }
    }
    private val choices=listOf(SquadModelChoice("one","模型甲","本地甲",listOf("high","max")),SquadModelChoice("two","模型乙","本地乙",listOf("low","high")))
    private val people=listOf(SquadMember(SquadMemberSpec("fe","前端","frontend","one","max")),SquadMember(SquadMemberSpec("qa","验收","qa","two","high")))
    private fun setup(fixture:Fixture,onModels:()->Unit={}) {
        ui.setContent{HoshinoTheme(mode=ThemeMode.Light,motion=MotionLevel.Off){SquadStudioScreen(fixture,{},onModels)}}
        ui.waitForIdle()
    }
    private fun memberName() = ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("squad.profile.name")), useUnmergedTree = true)
    private fun snap(tag:String){System.getProperty("hoshino.previewOut")?.let{p->val d=File(p).apply{mkdirs()};ui.onRoot().captureRoboImage(File(d,"squad-fixture-$tag.png").path)}}

    @Test fun liveRoomProfileSwitchDoesNotPauseAndKeepsOtherSeatUntouched(){
        val old=SquadRoom("r","进行中",people,busy=true)
        val f=Fixture(SquadState(rooms=listOf(old),models=choices));setup(f)
        ui.onNodeWithTag("room.r").performClick()
        ui.onNodeWithTag("squad.member.fe").performClick()
        ui.onNodeWithTag("squad.profile.edit").performScrollTo().performClick()
        memberName().performTextReplacement("前台")
        ui.onNodeWithTag("squad.avatar.owl").performScrollTo().performClick()
        ui.onNodeWithText("自动").performScrollTo().performClick()
        ui.onNodeWithTag("squad.profile.save").performScrollTo().performClick()
        ui.runOnIdle {
            val edit=f.commands.filterIsInstance<SquadAction.EditMember>().single()
            assertEquals(SquadAction.EditMember("r","fe","前台","owl",""),edit)
            assertTrue(f.state.value.rooms.single().busy)
            assertEquals(people[1],f.state.value.rooms.single().members[1])
            assertFalse(f.commands.any{it is SquadAction.Configure || it is SquadAction.Pause || it is SquadAction.Send})
        }
        ui.onNodeWithText("前台").assertExists()
    }

    @Test fun missingModelAllowsProfileOnlyAndRejectsDuplicateNameWithoutSaving(){
        val room=SquadRoom("r","离线成员",people)
        val f=Fixture(SquadState(rooms=listOf(room),models=emptyList()));setup(f)
        ui.onNodeWithTag("room.r").performClick()
        ui.onNodeWithTag("squad.member.fe").performClick()
        ui.onNodeWithTag("squad.profile.edit").performScrollTo().performClick()
        memberName().performTextReplacement("验收")
        ui.onNodeWithTag("squad.profile.save").performScrollTo().assertIsNotEnabled()
        memberName().performScrollTo().performTextReplacement("新称呼")
        ui.onNodeWithTag("squad.profile.save").performScrollTo().performClick()
        ui.runOnIdle{assertEquals("max",f.commands.filterIsInstance<SquadAction.EditMember>().single().effort)}
    }

    @Test fun emptyStateModelsSettingsAndCannotCreateWithoutProvider(){
        var visits=0;val f=Fixture(SquadState());setup(f){visits++}
        ui.onNodeWithText("这里还没有群聊").assertIsDisplayed()
        ui.onNodeWithTag("squad.create").performClick()
        ui.onAllNodes(hasSetTextAction())[0].performTextInput("没有假模型")
        ui.onNodeWithTag("squad.commit").assertIsNotEnabled()
        ui.onNodeWithText("模型设置").performClick()
        ui.runOnIdle{assertEquals(1,visits);assertFalse(f.commands.any{it is SquadAction.Create})}
    }

    @Test fun buildRoomWithConfiguredModelsAndMemberChoices(){
        val f=Fixture(SquadState(models=choices));setup(f)
        ui.onNodeWithTag("squad.create").performClick()
        ui.onAllNodes(hasSetTextAction())[0].performTextInput("工程评审")
        ui.onNodeWithTag("squad.seat.frontend").performScrollTo().performClick()
        ui.onNodeWithTag("squad.member-model").performScrollTo().performClick()
        ui.onNodeWithText("模型乙").performClick()
        ui.onNodeWithText("高").performScrollTo().performClick()
        ui.onNodeWithText("完成设置").performScrollTo().performClick()
        ui.onNodeWithTag("squad.commit").performClick()
        ui.onNodeWithText("工程评审").assertIsDisplayed()
        ui.runOnIdle{
            val create=f.commands.filterIsInstance<SquadAction.Create>().single()
            assertEquals(4,create.members.size)
            assertEquals("two",create.members.single{it.id=="frontend"}.modelId)
            assertEquals("high",create.members.single{it.id=="frontend"}.effort)
        }
        snap("room-created")
    }

    @Test fun sendsExactSelectedHandlesKeepsRejectedDraftPausesAndShowsUnverifiedBoard(){
        val room=SquadRoom("r","本地协作",people,SquadMode.MENTION,
            posts=listOf(SquadPost("p",SquadAuthor.MEMBER,"<think>private-token-canary</think>请核对验收项。","fe")),
            tasks=listOf(SquadTask("q","回归检查","qa",SquadStage.PASS)))
        val f=Fixture(SquadState(rooms=listOf(room),models=choices));setup(f)
        ui.onNodeWithTag("room.r").performClick()
        ui.onNodeWithText("请核对验收项。").assertExists()
        ui.onNodeWithText("private-token-canary",substring=true).assertDoesNotExist()
        ui.onNodeWithTag("squad.send").assertIsNotEnabled()
        ui.onNodeWithTag("squad.input").performTextInput("@前端、@验收 查下这个")
        ui.runOnIdle{f.reject=true}
        ui.onNodeWithTag("squad.send").performClick()
        ui.onNodeWithText("内核暂不可用").assertIsDisplayed()
        ui.onNodeWithTag("squad.input").assertTextContains("@前端、@验收 查下这个")
        ui.runOnIdle{f.reject=false}
        ui.onNodeWithTag("squad.send").performClick()
        ui.runOnIdle{assertEquals(listOf("fe","qa"), f.commands.filterIsInstance<SquadAction.Send>().last().memberIds)}
        ui.onNodeWithTag("squad.pause").performClick()
        ui.onNodeWithContentDescription("恢复全群").assertExists()
        ui.onNodeWithTag("squad.input").performTextInput("暂停时写好的草稿")
        ui.onNodeWithTag("squad.send").assertIsNotEnabled()
        ui.onNodeWithTag("squad.board").performClick()
        ui.onNodeWithText("已标记通过 · 缺少验收记录").assertExists()
        snap("board-no-evidence")
    }
    @Test fun streamingBubbleUpdatesInPlaceAndKeepsDraftInGlassMode() {
        val room=SquadRoom("r","流式工作室",people)
        val f=Fixture(SquadState(rooms=listOf(room),models=choices))
        ui.setContent{HoshinoTheme(mode=ThemeMode.Dark,style=app.hoshino.harness.ui.theme.ThemeStyle.Glass,motion=MotionLevel.Standard){SquadStudioScreen(f,{}, {})}}
        ui.onNodeWithTag("room.r").performClick()
        ui.onNodeWithTag("squad.attach").assertIsDisplayed()
        ui.onNodeWithTag("squad.input").performTextInput("下一句草稿")
        val live=SquadPost("reply",SquadAuthor.MEMBER,"已收到第一段","fe",streaming=true)
        ui.runOnIdle { f.state.value=f.state.value.copy(rooms=listOf(room.copy(posts=listOf(live),busy=true))) }
        ui.onNodeWithText("已收到第一段").assertIsDisplayed()
        ui.onNodeWithTag("squad.reply-status").assertIsDisplayed()
        snap("stream-glass")
        ui.runOnIdle { f.state.value=f.state.value.copy(rooms=listOf(room.copy(posts=listOf(live.copy(text="已收到完整回复",streaming=false))))) }
        ui.onNodeWithText("已收到完整回复").assertIsDisplayed()
        ui.onNodeWithText("已收到第一段").assertDoesNotExist()
        ui.onNodeWithTag("squad.input").assertTextContains("下一句草稿")
    }

    @Test fun handoffPreviewsThenProducesOnlyEditableDraft(){
        val room=SquadRoom("r","同一套执行入口",people,posts=listOf(SquadPost("p",SquadAuthor.USER,"整理文档")))
        val f=Fixture(SquadState(rooms=listOf(room),models=choices))
        var draft:String?=null
        ui.setContent{HoshinoTheme(mode=ThemeMode.Light,motion=MotionLevel.Off){SquadStudioScreen(f,{},{},onHandoff={text,_->draft=text})}}
        ui.onNodeWithTag("room.r").performClick()
        ui.onNodeWithTag("squad.handoff").performClick()
        ui.onNodeWithText("确认转到单聊").assertExists()
        ui.runOnIdle{assertNull(draft)}
        ui.onNodeWithTag("squad.confirm-handoff").performClick()
        ui.runOnIdle{
            assertTrue(draft.orEmpty().contains("整理文档"))
            assertFalse(f.commands.any{it is SquadAction.Send})
        }
    }

    @Test fun localFailureShowsItsReasonAndRetryStartsAsUnsentDraft(){
        val room=SquadRoom("r","错误复现群",people,posts=listOf(
            SquadPost("p",SquadAuthor.USER,"@验收 看日志"),
            SquadPost("a",SquadAuthor.MEMBER,"## 已正常回复","qa")),
            tasks=listOf(SquadTask("bad","成员会话","fe",SquadStage.BLOCK,note="本地会话事件订阅：没有收到确认，未发送。"),
                SquadTask("good","讨论","qa",SquadStage.REVIEW)))
        val f=Fixture(SquadState(rooms=listOf(room),models=choices));setup(f)
        ui.onNodeWithTag("room.r").performClick()
        ui.onNodeWithText("已正常回复").assertIsDisplayed()
        ui.onNodeWithText("查看原因").performClick()
        ui.onNodeWithTag("squad.error-reason").assertTextContains("本地会话事件订阅：没有收到确认，未发送。")
        ui.onNodeWithText("点名后再问").performClick()
        ui.onNodeWithTag("squad.input").assertTextContains("@前端 看日志")
        ui.runOnIdle{assertFalse(f.commands.any{it is SquadAction.Send})}
    }

    @Test fun managementCannotDeleteActiveOrWrongRoomAndRequiresExplicitConfirmation() {
        val first=SquadRoom("remove","同名房间",people,busy=true)
        val second=SquadRoom("keep","同名房间",people)
        val f=Fixture(SquadState(rooms=listOf(first,second),models=choices));setup(f)
        ui.onNodeWithTag("room.manage.remove").performScrollTo().performClick()
        ui.onNodeWithTag("squad.remove").assertIsNotEnabled()
        ui.runOnIdle { assertTrue(f.commands.none{it is SquadAction.Delete});f.state.value=f.state.value.copy(rooms=listOf(first.copy(busy=false),second)) }
        ui.onNodeWithTag("squad.remove").performClick()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { assertTrue(f.commands.none{it is SquadAction.Delete});assertEquals(2,f.state.value.rooms.size) }
        ui.onNodeWithTag("room.manage.remove").performScrollTo().performClick()
        ui.onNodeWithTag("squad.remove").performClick()
        ui.onNodeWithText("删除群聊",useUnmergedTree=true).performClick()
        ui.onNodeWithTag("room.remove").assertDoesNotExist()
        ui.onNodeWithTag("room.keep").assertExists()
        ui.runOnIdle {assertEquals(listOf(SquadAction.Delete("remove")),f.commands.filterIsInstance<SquadAction.Delete>())}
    }

    @Test fun perMemberRailShowsOnlyActualWorkerBeforeDuringAndAfterText() {
        val task=SquadTask("work","检查","fe",SquadStage.ACTIVE,note="准备成员会话")
        val waiting=people[1].copy(phase=SquadPhase.WAITING_FOR_OPENING)
        val room=SquadRoom("r","两人群聊",listOf(people[0],waiting),SquadMode.DISCUSS,rounds=1,busy=true,
            tasks=listOf(task,SquadTask("wait","后续","qa",SquadStage.TODO,note="等待「前端」结束开场")))
        val f=Fixture(SquadState(rooms=listOf(room),models=choices));setup(f)
        ui.onNodeWithTag("room.r").performClick()
        ui.onNodeWithText("前端 · 正在连接").assertIsDisplayed()
        ui.onNodeWithText("等候开场 · 模型乙").assertExists()
        ui.onNodeWithTag("squad.responding.qa").assertDoesNotExist()
        ui.runOnIdle {f.state.value=f.state.value.copy(rooms=listOf(room.copy(tasks=listOf(task.copy(note="正在回复")))))}
        ui.onNodeWithText("前端 · 等待首字").assertIsDisplayed()
        val live=SquadPost("p",SquadAuthor.MEMBER,"已经看到",memberId="fe",streaming=true)
        ui.runOnIdle {f.state.value=f.state.value.copy(rooms=listOf(room.copy(posts=listOf(live))))}
        ui.onNodeWithText("前端 · 正在回复").assertIsDisplayed()
        ui.onNodeWithTag("squad.responding.qa").assertDoesNotExist()
        ui.runOnIdle {f.state.value=f.state.value.copy(rooms=listOf(room.copy(posts=listOf(live.copy(streaming=false)),
            members=listOf(people[0],waiting.copy(phase=SquadPhase.QUEUED)),
            tasks=listOf(task.copy(stage=SquadStage.REVIEW),room.tasks.last().copy(note="")))))}
        ui.onNodeWithTag("squad.responses").assertDoesNotExist()
        ui.onNodeWithText("等候开场 · 模型乙").assertDoesNotExist()
        ui.onNodeWithText("排队 · 模型乙").assertExists()
        ui.onNodeWithText("已经看到").assertExists()
    }
}
