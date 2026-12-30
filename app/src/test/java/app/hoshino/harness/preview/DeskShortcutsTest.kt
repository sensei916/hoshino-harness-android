package app.hoshino.harness.preview

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.hoshino.harness.ui.theme.*
import app.hoshino.harness.ui.workbench.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application=PreviewApplication::class,sdk=[36],qualifiers="w1280dp-h800dp-land-mdpi")
class DeskShortcutsTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    @Test fun explicitModifiersAndUnavailableCores() {
        assertEquals(DeskCommand.SelectCore,deskShortcut(KeyEvent.KEYCODE_M,true,true,false,false))
        assertEquals(DeskCommand.Palette,deskShortcut(KeyEvent.KEYCODE_K,true,false,false,false))
        assertEquals(DeskCommand.Display1,deskShortcut(KeyEvent.KEYCODE_NUMPAD_1,false,false,true,false))
        assertEquals(DeskCommand.Display2,deskShortcut(KeyEvent.KEYCODE_2,false,false,true,false))
        assertEquals(DeskCommand.Display3,deskShortcut(KeyEvent.KEYCODE_3,false,false,true,false))
        assertEquals(DeskCommand.Abort,deskShortcut(KeyEvent.KEYCODE_ESCAPE,false,false,false,false))
        assertNull(deskShortcut(KeyEvent.KEYCODE_M,true,false,false,false))
        assertNull(deskShortcut(KeyEvent.KEYCODE_K,true,false,true,false))
        assertNull(deskShortcut(KeyEvent.KEYCODE_ESCAPE,false,true,false,false))
        assertNull(deskShortcut(KeyEvent.KEYCODE_1,false,false,false,false))
        assertNull(deskShortcut(KeyEvent.KEYCODE_K,true,false,false,true))
        assertEquals("dsh",nextCore("auto",false))
        assertEquals("codex",nextCore("auto",true))
        assertEquals("dsh",nextCore("codex",true))
        assertEquals("auto",nextCore("dsh",true))
    }
    @Test fun nativeDispatchCommandPaletteAndLaneSelection() {
        val history=mutableListOf<DeskCommand>()
        val state=DeskState()
        val run:(DeskCommand)->Unit={ action->
            history.add(action)
            when(action) {
                DeskCommand.Palette -> state.palette=true
                DeskCommand.Display1,DeskCommand.Display2,DeskCommand.Display3 ->
                    state.display(action.ordinal-DeskCommand.Display1.ordinal+1)
                DeskCommand.Diff -> state.select(DeskPage.Timeline)
                else -> Unit
            }
        }
        ui.setContent {
            HoshinoTheme(mode=ThemeMode.Dark,motion=MotionLevel.Off) {
                DeskFocusKeys(run) {
                    DeskShell(state,"测试工作区","双核自动",true,false,run,
                        { Text("左栏会话") },{ Text("左栏任务") },{ p->Text(p.name,Modifier.fillMaxWidth()) },
                        { _,_ ->Text("虚拟屏 "+state.lane,Modifier.testTag("lane")) })
                }
                if(state.palette) CommandPalette(run) { state.palette=false }
            }
        }
        fun dispatch(key:Int, meta:Int=0, repeat:Int=0) {
            ui.waitForIdle()
            ui.runOnUiThread {
                val now=android.os.SystemClock.uptimeMillis()
                val event=KeyEvent(now,now,KeyEvent.ACTION_DOWN,key,repeat,meta)
                assertTrue(ui.activity.dispatchKeyEvent(event))
                ui.activity.dispatchKeyEvent(KeyEvent.changeAction(event,KeyEvent.ACTION_UP))
            }
        }
        for(tag in listOf("desk-left","desk-center","desk-right"))ui.onNodeWithTag(tag).assertIsDisplayed()
        ui.onNodeWithTag("desk-left-tab-1").performClick()
        ui.onNodeWithText("左栏任务").assertIsDisplayed()
        ui.onNodeWithTag("desk-left-tab-0").performClick()
        ui.onNodeWithText("左栏会话").assertIsDisplayed()
        for(lane in 1..3) {
            dispatch(KeyEvent.KEYCODE_0+lane,KeyEvent.META_ALT_ON)
            ui.onNodeWithTag("lane").assertTextEquals("虚拟屏 $lane")
        }
        dispatch(KeyEvent.KEYCODE_ESCAPE)
        dispatch(KeyEvent.KEYCODE_ESCAPE,repeat=2)
        assertEquals(1,history.count { it==DeskCommand.Abort })
        dispatch(KeyEvent.KEYCODE_M,KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        assertEquals(DeskCommand.SelectCore,history.last())
        dispatch(KeyEvent.KEYCODE_K,KeyEvent.META_CTRL_ON)
        ui.onNodeWithTag("desk-palette").assertIsDisplayed()
        ui.onNodeWithTag("desk-search").performTextInput("diff")
        ui.onNodeWithTag("command-Diff").performClick()
        ui.onNodeWithText("Timeline").assertIsDisplayed()
        ui.onNodeWithTag("desk-palette").assertDoesNotExist()
    }
}
