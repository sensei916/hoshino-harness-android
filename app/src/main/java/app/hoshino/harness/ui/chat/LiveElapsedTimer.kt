package app.hoshino.harness.ui.chat

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn

internal fun elapsedSince(startedAt: Long, now: Long): Long = (now - startedAt).coerceAtLeast(0)

internal fun formatLiveElapsed(ms: Long): String {
    if (ms >= 60_000) return formatElapsed(ms)
    val tenths = ms.coerceAtLeast(0) / 100
    return "${tenths / 10}.${tenths % 10}s"
}

internal fun elapsedTicks(clock: () -> Long) = flow {
    while (true) {
        val now = clock()
        emit(now)
        delay(100 - Math.floorMod(now, 100L))
    }
}

// One clock for visible Compose leaves. With no started lifecycle collectors it has no wakeups.
private val liveClock by lazy {
    elapsedTicks(SystemClock::elapsedRealtime).shareIn(
        Hoshino.appScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1,
    )
}

@Composable
internal fun LiveElapsedTimer(startedAt: Long, style: TextStyle, color: Color) {
    val now by liveClock.collectAsStateWithLifecycle(initialValue = SystemClock.elapsedRealtime())
    val width = with(LocalDensity.current) { (style.fontSize * 5).toDp() }
    Text(
        formatLiveElapsed(elapsedSince(startedAt, now)),
        modifier = Modifier.widthIn(min = width),
        style = style.copy(fontFeatureSettings = "tnum"),
        textAlign = TextAlign.End,
        color = color,
        maxLines = 1,
    )
}

@Composable
internal fun WaitingForStep(lastProgress: Long, showOutput: Boolean, onOpen: () -> Unit) {
    val now by liveClock.collectAsStateWithLifecycle(initialValue = SystemClock.elapsedRealtime())
    if (elapsedSince(lastProgress, now) < 15_000) return
    Row(Modifier.padding(start = 28.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("仍在等待响应…", style = HoshinoTheme.type.footnote, color = HoshinoTheme.colors.text3)
        if (showOutput) DetailLink("查看输出", onOpen)
    }
}
