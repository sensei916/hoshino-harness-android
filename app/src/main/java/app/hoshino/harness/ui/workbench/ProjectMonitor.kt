package app.hoshino.harness.ui.workbench

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.*
import org.json.JSONObject

internal data class CodeView(val path: String, val sha: String, val rows: List<String>, val line: Int, val total: Int,
    val marked: Boolean, val clipped: Boolean, val picture: Bitmap?, val note: String)

internal suspend fun readCodeView(q: JSONObject): CodeView=withContext(Dispatchers.Default) {
    val image=q.optString("webp").takeIf { it.isNotEmpty() }?.let {
        require(it.length<=1_100_000)
        val b=Base64.decode(it,Base64.DEFAULT)
        BitmapFactory.decodeByteArray(b,0,b.size)
    }
    CodeView(q.getString("path"),q.getString("sha256"),q.optJSONArray("lines").strings(),q.getInt("line"),
        q.getInt("total"),q.optBoolean("masked"),q.optBoolean("clipped"),image,q.optString("previewNote"))
}

/** Read-only local source monitor. Never evaluate project code in a WebView. */
@Composable
internal fun ProjectMonitor(id: String, revision: Int, writing: Boolean) {
    var selected by remember(id) { mutableStateOf("") }
    var files by remember(id) { mutableStateOf<List<String>?>(null) }
    var page by remember(id,selected) { mutableIntStateOf(1) }
    var fileError by remember(id) { mutableStateOf("") }
    var previewError by remember(id,selected) { mutableStateOf("") }
    var result by remember(id,selected,page) { mutableStateOf<CodeView?>(null) }
    var expanded by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id,revision,writing) {
        do {
            try {
                files=controlM4(id,"project-view",JSONObject().put("action","list")).items("files").map { it.getString("path") }
                fileError=""
                if(selected.isEmpty()) selected=files?.firstOrNull().orEmpty()
                if(selected.isNotBlank() && files?.contains(selected)==false) fileError="当前文件已不在最近列表，请选择其他文件或刷新。"
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { fileError="项目列表暂不可用，请检查连接。" }
            if(!writing) break
            delay(8500)
        } while(true)
    }
    LaunchedEffect(id,selected,page,revision,writing) {
        if(selected.isBlank()) return@LaunchedEffect
        do {
            try {
                val q=JSONObject().put("action","read").put("path",selected).put("line",page)
                result?.let { q.put("sha256",it.sha) }
                val reply=controlM4(id,"project-view",q)
                if(!reply.optBoolean("unchanged")) {
                    val data=readCodeView(reply)
                    if(data.path==selected) result=data
                }
                previewError=""
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { result=null;previewError="无法查看当前版本，文件可能已更新、过大或不是文本。" }
            delay(if(writing) 1250L else 6500L)
        } while(true)
    }
    M4Card {
        M4Heading("项目源码",HIcons.Code,if(writing) "跟随写入" else "只读")
        if(fileError.isNotBlank()) M4Note(fileError,tint=HoshinoTheme.colors.warning)
        val paths=files
        if(paths==null) {
            if(fileError.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth(),color=M4Mint)
        } else if(paths.isEmpty()) M4Note("暂无可预览文件。可查看最近的文本和 SVG，每个文件上限 384 KiB。")
        else Box {
            M4Action(selected.ifEmpty { "选择文件" },Modifier.fillMaxWidth().testTag("desk-files"),HIcons.Folder) { expanded=true }
            DropdownMenu(expanded=expanded,onDismissRequest={ expanded=false },modifier=Modifier.heightIn(max=410.dp)) {
                for(path in paths) DropdownMenuItem(text={
                    Text(path,maxLines=2,overflow=TextOverflow.Ellipsis,style=HoshinoTheme.type.codeSmall)
                },onClick={ selected=path;page=1;expanded=false })
            }
        }
        if(previewError.isNotBlank()) M4Note(previewError,tint=HoshinoTheme.colors.warning)
        result?.let { CodeCanvas(it) { p -> page=p } }
    }
}

@Composable
internal fun CodeCanvas(value: CodeView, changePage: (Int)->Unit) {
    val c=HoshinoTheme.colors
    val t=HoshinoTheme.type
    val start=value.line
    val end=start+value.rows.size-1
    if(value.picture!=null) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.fill),contentAlignment=Alignment.Center) {
            Image(value.picture.asImageBitmap(),"静态 SVG 预览",Modifier.fillMaxWidth().heightIn(min=145.dp,max=350.dp)
                .aspectRatio((value.picture.width.toFloat()/value.picture.height).coerceIn(.75f,2f)),contentScale=ContentScale.Fit)
        }
    }
    if(value.note.isNotBlank()) M4Note(value.note)
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text("${start}–${end} / ${value.total} 行",Modifier.weight(1f),style=t.footnote,color=c.text2)
        M4Label(value.sha.take(9),M4Blue)
    }
    if(value.marked||value.clipped) M4Note(listOfNotNull(if(value.marked) "已遮盖敏感字段" else null,
        if(value.clipped) "已折叠超长行" else null).joinToString(" · "))
    key(value.path,start) {
        SelectionContainer {
            Column(Modifier.fillMaxWidth().testTag("desk-source").clip(RoundedCornerShape(12.dp))
                .background(c.fill).horizontalScroll(rememberScrollState()).padding(10.dp)) {
                val digits=maxOf(3,end.toString().length)
                for((i,row) in value.rows.withIndex()) Row {
                    Text((start+i).toString().padStart(digits,' ')+"   ",color=c.text3,style=t.codeSmall)
                    val ink=when {
                        row.trimStart().startsWith("//")||row.trimStart().startsWith("#") -> c.text2
                        row.trimStart().startsWith("<") -> M4Mint
                        row.trimStart().startsWith("import ") -> M4Blue
                        else -> c.text
                    }
                    Text(row.ifEmpty { " " },style=t.codeSmall,color=ink,softWrap=false)
                }
            }
        }
    }
    if(start>1 || end<value.total) Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        M4Action("上页",Modifier.weight(1f),enabled=start>1) { changePage(maxOf(1,start-160)) }
        M4Action("下页",Modifier.weight(1f),enabled=end<value.total) { changePage(end+1) }
    }
}
