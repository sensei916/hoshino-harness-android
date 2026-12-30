package app.hoshino.harness.ui.chat

import app.hoshino.harness.core.StudioChoice
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Public entry points used by clients compiled before the chat implementation was split. */
class ChatJvmContractTest {
    @Test fun defaultArgumentCallStillAcceptsTheOriginalViewModelReceiver() {
        val model = ChatViewModel::class.java
        val entry = model.getDeclaredMethod(
            "send\$default",
            model, String::class.java, StudioChoice::class.java, Function1::class.java,
            Integer.TYPE, Any::class.java,
        )
        assertTrue(Modifier.isStatic(entry.modifiers))
        assertTrue(Modifier.isPublic(entry.modifiers))
        assertEquals(Void.TYPE, entry.returnType)
    }

    @Test fun previousComposeFacadeStillExposesBothMessageListOverloads() {
        val facade = Class.forName("app.hoshino.harness.ui.chat.ChatScreenKt", false, javaClass.classLoader)
        val names = facade.declaredMethods.filter { Modifier.isPublic(it.modifiers) }.map { it.name }
        assertEquals(2, names.count { it == "MessageList" })
        assertTrue("getLocalRecomposeProbe" in names)
        assertTrue("ChatScreen" in names)
        assertEquals(Integer.TYPE, facade.getField("WIDE_SCREEN_DP").type)
    }
}
