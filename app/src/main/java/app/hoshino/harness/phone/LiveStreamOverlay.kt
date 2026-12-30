package app.hoshino.harness.phone

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

class LiveScreenStream {
    @Volatile private var owner: String? = null
    private val marks = MutableStateFlow<List<List<Pair<Float, Float>>>>(emptyList())
    val strokes = marks.asStateFlow()
    val active get() = owner != null

    @Synchronized fun start(sid: String) {
        require(owner == null || owner == sid) { "该路屏幕已由另一会话订阅" }
        owner = sid
    }
    fun check(sid: String) = require(owner == sid) { "请先启动本会话的画面订阅" }

    @Synchronized fun annotate(sid: String, points: JSONArray) {
        check(sid)
        require(points.length() in 4..512 && points.length() % 2 == 0)
        fun coord(i: Int) = points.getDouble(i).also { require(it in 0.0..999.0) }.toFloat() / 999f
        val path = (0 until points.length() step 2).map { coord(it) to coord(it+1) }
        marks.value = marks.value.takeLast(11) + listOf(path)
    }
    @Synchronized fun clear() { owner = null; marks.value = emptyList() }
}

@Composable
fun LiveStreamOverlay(stream: LiveScreenStream, modifier: Modifier = Modifier) {
    val strokes by stream.strokes.collectAsState()
    Canvas(modifier) {
        strokes.forEach { path ->
            path.zipWithNext { a,b ->
                drawLine(Color(0xff5cf5ca), Offset(size.width*a.first,size.height*a.second),
                    Offset(size.width*b.first,size.height*b.second), 3f*density, StrokeCap.Round)
            }
        }
    }
}
