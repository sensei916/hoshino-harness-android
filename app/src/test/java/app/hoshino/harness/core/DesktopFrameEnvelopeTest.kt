package app.hoshino.harness.core

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class DesktopFrameEnvelopeTest {
    private val bytes = byteArrayOf(44)
    @Test fun exactFrameThenPatchAndIdle() {
        val full = DesktopFrameEnvelope.read(null,"0","full",null,null,bytes) as DesktopFramePacket.Full
        assertEquals(0L,full.sequence)
        val patch = DesktopFrameEnvelope.read(0,"1","patch","0","3,4,7,10",bytes) as DesktopFramePacket.Patch
        assertEquals(0L,patch.base)
        assertEquals(FrameRect(3,4,7,10),patch.rect)
        assertEquals(DesktopFramePacket.Idle(1),DesktopFrameEnvelope.read(1,"1",null,null,null,null))
    }
    @Test fun mismatchRequestsOneKeyframeRatherThanCompositing() {
        assertSame(DesktopFramePacket.Resync,DesktopFrameEnvelope.read(5,"7","patch","6","2,4,12,9",bytes))
        assertFalse(FrameRect(761,426,8,8).fits(768,432))
        assertTrue(FrameRect(761,425,7,7).fits(768,432))
    }
    @Test fun badHeadersAndReplayFailClosed() {
        for (params in listOf(
            Triple("6","5","0,0,2000,2"), Triple("5","4","0,0,2,2"),
            Triple("06","5","0,0,2,2"), Triple("6","5","-1,0,2,2"))) {
            assertThrows(IOException::class.java) {
                DesktopFrameEnvelope.read(5,params.first,"patch",params.second,params.third,bytes)
            }
        }
        assertThrows(IOException::class.java) { DesktopFrameEnvelope.read(0,"1",null,null,null,null) }
        assertThrows(IOException::class.java) { DesktopFrameEnvelope.read(null,"1","patch","0","0,0,2,2",bytes) }
    }
    @Test fun idleSamplesBackOffAndCanWakeAgain() {
        assertEquals(160L,DesktopFrameEnvelope.idleDelay(0))
        assertEquals(330L,DesktopFrameEnvelope.idleDelay(4))
        assertEquals(650L,DesktopFrameEnvelope.idleDelay(8))
    }
}
