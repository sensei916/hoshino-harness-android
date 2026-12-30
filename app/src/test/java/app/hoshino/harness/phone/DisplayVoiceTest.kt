package app.hoshino.harness.phone

import dev.hoshino.bridge.voice.*
import dev.hoshino.bridge.voice.ScreenCommand.Kind
import org.junit.Assert.*
import org.junit.Test

class DisplayVoiceTest {
    @Test fun shortLocalCommandsNoChatRouting() {
        assertEquals(ScreenCommand(Kind.Swipe,"上",3),ScreenGrammar.parse("请向上滑三次。"))
        assertEquals(ScreenCommand(Kind.Swipe,"右"),ScreenGrammar.parse("往右滑动"))
        assertEquals(ScreenCommand(Kind.Lane,count=2),ScreenGrammar.parse("切换到二号屏"))
        assertEquals(Kind.Resize, ScreenGrammar.parse("放大一点")?.kind)
        assertEquals(Kind.Pause, ScreenGrammar.parse("暂停")?.kind)
        assertEquals(Kind.Back, ScreenGrammar.parse("返回上一级")?.kind)
        assertEquals(ScreenCommand(Kind.Hold,"通话"),ScreenGrammar.parse("长按通话"))
        assertEquals(ScreenCommand(Kind.Tap,"搜索"),ScreenGrammar.parse("点击搜索"))
        assertEquals("现在见",ScreenGrammar.parse("输入现在见")?.arg)
        assertFalse(ScreenGrammar.parse("输入现在见").toString().contains("现在见"))
        for (s in listOf("","不要返回","如何暂停","切换到四号屏","关闭手机","输入","请","点机取消","点击搜索嘛","点击左上角？","按电源键","今天怎么样？"))
            assertNull(s,ScreenGrammar.parse(s))
        for (phrase in ScreenGrammar.vocabulary()) assertNotNull(phrase,ScreenGrammar.parse(phrase))
    }

    @Test fun voiceOnlyTakesOverOnUserActionAndCanBeLockedOrReleased() {
        val m = AutoTakeoverModel()
        assertEquals(AutoTakeoverModel.Action.None,m.touchDown(0))
        m.touchUp(80)
        assertEquals(AutoTakeoverModel.Action.Begin,m.voiceDown(120))
        m.startedElsewhere(120)
        assertEquals(AutoTakeoverModel.Mode.Auto,m.mode)
        assertEquals(AutoTakeoverModel.Action.None,m.tick(10000))
        m.touchUp(10100)
        assertEquals(AutoTakeoverModel.Action.End,m.tick(14101))
        assertEquals(AutoTakeoverModel.Action.Begin,m.voiceDown(15000))
        m.button(15002);m.touchUp(15004)
        assertEquals(AutoTakeoverModel.Mode.Sticky,m.mode)
        assertEquals(AutoTakeoverModel.Action.None,m.tick(29000))
        assertEquals(AutoTakeoverModel.Action.End,m.button(29001))
    }

    @Test fun noDefaultScreenOrStaleCommand() {
        fun allowed(id:Int=2, gen:Long=30,stop:Long=6,take:Long=7,visible:Boolean=true,owner:Boolean=true) =
            VoiceTarget.isCurrent(id,30,gen,6,stop,7,take,visible,owner)
        assertTrue(allowed())
        assertFalse(allowed(id=0));assertFalse(allowed(gen=31))
        assertFalse(allowed(stop=7));assertFalse(allowed(take=8))
        assertFalse(allowed(visible=false));assertFalse(allowed(owner=false))
        assertNull(VoiceTarget.stroke("坏",720,1280))
        for (w in listOf(360,720,1080,1920)) for (d in "上下左右") {
            val (x,y)=requireNotNull(VoiceTarget.stroke(d.toString(),w,1280))
            assertEquals(7,x.size)
            assertTrue(x.all { it in 1 until w });assertTrue(y.all { it in 1 until 1280 })
            when (d) {
                '上' -> assertTrue(y.first()>y.last())
                '下' -> assertTrue(y.first()<y.last())
                '左' -> assertTrue(x.first()>x.last())
                '右' -> assertTrue(x.first()<x.last())
            }
        }
    }

    @Test fun noGuessingHiddenOrAmbiguousLabel() {
        val e=UiElement("q","button","搜索",listOf(10,20,100,150),35,51)
        val s=ScreenSnapshot("1","app.example",400,800,listOf(e))
        assertEquals(e,VoiceTarget.target(s,"搜索"))
        assertNull(VoiceTarget.target(s.copy(secure=true),"搜索"))
        assertNull(VoiceTarget.target(s.copy(elements=listOf(e,e.copy(ref="b"))),"搜索"))
        for (x in listOf(e.copy(password=true),e.copy(hint=true),e.copy(enabled=false),e.copy(py=-1)))
            assertNull(VoiceTarget.target(s.copy(elements=listOf(x)),"搜索"))
    }

    @Test fun limitedMicrophoneWindowAndClearing() {
        val silent=ShortArray(800)
        val voice=ShortArray(800) { if(it%12<6) 1400 else -1400 }
        val none=VoiceWindow()
        repeat(61) { none.offer(silent) }
        assertNull(none.finish())
        val blip=VoiceWindow()
        blip.offer(voice);repeat(20) {blip.offer(silent)}
        assertNull(blip.finish())
        val speech=VoiceWindow()
        repeat(4){speech.offer(silent)}
        repeat(26){speech.offer(voice)}
        repeat(12){speech.offer(silent)}
        assertEquals(VoiceWindow.Phase.Complete,speech.state)
        assertTrue(requireNotNull(speech.finish()).size in 19000..32000)
        assertNull(speech.finish())
        val continuous=VoiceWindow()
        repeat(200){continuous.offer(voice)}
        assertTrue(requireNotNull(continuous.finish()).size <= 96000)
        assertEquals(VoiceWindow.Phase.Quiet,continuous.state)
        assertTrue(LogMel80.compute(ShortArray(16000)).all { it.isFinite() && it < -12 })
    }
}
