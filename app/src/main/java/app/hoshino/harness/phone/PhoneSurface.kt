// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.hoshino.harness.phone.ocr.PhoneOcr
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicLong

/** 一个显示器一份快照缓存。剪贴板的锁仍由所有显示器共用。 */
internal class PhoneSurface(
    val context: Context,
    val displayId: Int,
    val shell: () -> IHoshinoPhoneShell?,
    val display: AgentDisplay?,
    val ocr: () -> PhoneOcr?,
    val refs: RefStabilizer,
    val yieldOnSharedApp: Boolean,
    val clipMutex: Mutex,
) {
    @Volatile var nodes: Map<String, AccessibilityNodeInfo> = emptyMap()
    @Volatile var last: ScreenSnapshot? = null
    /** OCR result for an unchanged tree hash: scrolling back to a seen screen does not recognise again. */
    var ocrCache: Pair<Pair<Long, Long?>, List<app.hoshino.harness.phone.ocr.OcrLine>>? = null
    val width: Int get() = display?.width ?: context.resources.displayMetrics.widthPixels
    val height: Int get() = display?.height ?: context.resources.displayMetrics.heightPixels
    /** m2.18: the app the agent last opened on its display (for [SharedAppGuard]). */
    @Volatile var agentPkg: String? = null
    /** Time of the last UI event on this display (starts at the subscription) and how many were seen. */
    class EventClock(start: Long) {
        val last = AtomicLong(start)
        val count = MutableStateFlow(0L)
        @Volatile var clicked = false
        fun mark(at: Long, type: Int) {
            if (type == AccessibilityEvent.TYPE_VIEW_CLICKED || type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED)
                clicked = true
            last.set(at)
            count.value = count.value + 1
        }
    }
}
