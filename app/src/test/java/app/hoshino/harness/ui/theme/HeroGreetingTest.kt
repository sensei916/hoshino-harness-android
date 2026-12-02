package app.hoshino.harness.ui.theme

import app.hoshino.harness.ui.chat.heroGreeting
import org.junit.Assert.assertEquals
import org.junit.Test

class HeroGreetingTest {
    @Test fun greetingsByHour() {
        assertEquals("早上好", heroGreeting(7))
        assertEquals("中午好", heroGreeting(12))
        assertEquals("下午好", heroGreeting(15))
        assertEquals("晚上好", heroGreeting(20))
        assertEquals("夜深了", heroGreeting(2))
        assertEquals("夜深了", heroGreeting(23))
    }
}
