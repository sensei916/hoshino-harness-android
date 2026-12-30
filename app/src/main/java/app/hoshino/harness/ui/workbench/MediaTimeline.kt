package app.hoshino.harness.ui.workbench

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.math.*

internal data class Timeline(
    val sha: String, val size: Int, val us: Long, val rate: Double, val indexed: Boolean,
    val pts: LongArray?, val peak: IntArray, val rms: IntArray
) {
    init {
        require(size in 1..21_000_000 && us in 1..86_400_100_000L && rate.isFinite() && rate>0)
        require(peak.size<=4096 && peak.size==rms.size)
        require(pts==null || (pts.size==size+1 && pts[0]==0L && (1..size).all { pts[it]>=pts[it-1] }))
    }
    val approximate get()=indexed && pts==null
    fun time(n: Int): Long = if (n>=size) us else pts?.get(n) ?: (n*us.toDouble()/size).roundToLong()
    fun fraction(n: Int)=time(n).toDouble()/us
    fun at(value: Double): Int {
        val u=(us*value.coerceIn(0.0,1.0)).roundToLong()
        if (pts==null) return floor(u.toDouble()/us*size).toInt().coerceIn(0,size-1)
        val k=pts.binarySearch(u)
        return (if (k>=0) k else -k-2).coerceIn(0,size-1)
    }
    companion object {
        fun parse(data: JSONObject): Timeline {
            fun samples(key: String): IntArray {
                val a=data.getJSONArray(key)
                require(a.length()<=4096)
                return IntArray(a.length()) { a.getInt(it).coerceIn(0,1000) }
            }
            return Timeline(data.getString("sha256"), data.getInt("frames"), data.getLong("durationUs"),
                data.getDouble("fps"), data.getBoolean("indexed"),data.optJSONArray("ptsUs")?.let { a ->
                    require(a.length()<=16384)
                    LongArray(a.length()) { a.getLong(it) }
                },samples("peak"),samples("rms"))
        }
    }
}

internal data class FrameStill(val n: Int, val us: Long, val bitmap: Bitmap)
internal fun timeLabel(us: Long): String {
    val m=us/1000
    return String.format(Locale.ROOT,"%02d:%02d.%03d",m/60000,m%60000/1000,m%1000)
}

private suspend fun mediaRpc(sid: String, path: String, action: String, args: JSONObject=JSONObject()): JSONObject {
    val job=UUID.randomUUID().toString()
    suspend fun request(kind: String, payload: JSONObject, timeout: Long) = withContext(Dispatchers.IO) {
        payload.put("op","media-timeline").put("sessionId",sid).put("path",path).put("action",kind).put("job",job)
        M4Client.api().mobile("control",JSONObject().put("action","m4").put("request",payload),timeout)
    }
    try {
        return request(action,args,if(action=="cut") 930L else 330L)
    } catch (cancelled: CancellationException) {
        withContext(NonCancellable) { runCatching { request("cancel",JSONObject(),3L) } }
        throw cancelled
    }
}

private suspend fun loadStill(sid: String, path: String, t: Timeline, frame: Int): FrameStill {
    val raw=mediaRpc(sid,path,"frame",JSONObject().put("frame",frame).put("sha256",t.sha))
    return withContext(Dispatchers.Default) {
        require(raw.getInt("frame")==frame)
        val bytes=Base64.decode(raw.getString("jpeg"),Base64.DEFAULT)
        require(bytes.size in 16..2*1024*1024)
        FrameStill(frame,raw.getLong("ptsUs"),checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)))
    }
}

@Composable
internal fun MovieTimelinePane(id: String, path: String, movie: MovieFrames?, revision: Int, onOutput: (String)->Unit) {
    key(id,path,revision) {
        var track by remember { mutableStateOf<Timeline?>(null) }
        var error by remember { mutableStateOf("") }
        var attempt by remember { mutableIntStateOf(0) }
        LaunchedEffect(attempt) {
            error=""
            try { track=Timeline.parse(mediaRpc(id,path,"wave")) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error="暂时无法读取帧序或音轨，请检查格式并重试。" }
        }
        val t=track
        if (t!=null) key(t.sha) {
            var still by remember { mutableStateOf<FrameStill?>(null) }
            var frame by remember { mutableIntStateOf(0) }
            var status by remember { mutableStateOf("") }
            var active by remember { mutableStateOf<Job?>(null) }
            val scope=rememberCoroutineScope()
            LaunchedEffect(frame,attempt) {
                val n=frame
                error=""
                delay(175)
                try { still=loadStill(id,path,t,n) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error="无法核对指定帧。若文件已改动，请刷新。" }
            }
            AudioWaveScrubber(t,movie,still,frame,{ frame=it },active!=null,{ active?.cancel() }) { start,end ->
                if (active==null) {
                    active=scope.launch(start=CoroutineStart.LAZY) {
                    status=""
                    try {
                        val payload=JSONObject().put("sha256",t.sha).put("start_frame",start).put("end_frame",end)
                        val saved=mediaRpc(id,path,"cut",payload)
                        check(saved.getInt("frames")==end-start)
                        val output=saved.getString("path")
                        status="已另存 ${end-start} 帧 · $output"
                        onOutput(output)
                    } catch (e: CancellationException) { status="已请求取消，请在 clips 中核对文件。"; throw e }
                    catch (_: Exception) { status="导出未确认。请检查可写权限、帧率和源文件版本。" }
                    finally { active=null }
                    }
                    active?.start()
                }
            }
            if (status.isNotBlank()) M4Note(status)
        } else if (error.isBlank()) {
            M4Heading("正在分析帧序和音轨",HIcons.Play)
            LinearProgressIndicator(Modifier.fillMaxWidth(),color=M4Mint)
        }
        if (error.isNotEmpty()) {
            M4Note(error,tint=HoshinoTheme.colors.danger)
            M4Action("刷新时间轴",Modifier.testTag("wave-retry")) { track=null; attempt++ }
        }
    }
}
