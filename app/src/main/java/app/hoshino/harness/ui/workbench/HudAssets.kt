package app.hoshino.harness.ui.workbench

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.preview.GlbLoader
import app.hoshino.harness.ui.preview.GlbMesh
import app.hoshino.harness.ui.preview.GlbViewer
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private fun assetType(path: String) = when (path.substringAfterLast('.').lowercase()) {
    "glb" -> 1
    "mp4","m4v","webm","mov","mkv" -> 2
    else -> 0
}

private fun image(file: File): Bitmap {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeFile(file.path,opts)
    require(opts.outWidth in 1..64000 && opts.outHeight in 1..64000)
    opts.inJustDecodeBounds=false
    while (maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize.coerceAtLeast(1)>1800) {
        opts.inSampleSize=opts.inSampleSize.coerceAtLeast(1)*2
    }
    return checkNotNull(BitmapFactory.decodeFile(file.path,opts))
}

private data class ImagePair(val one: Bitmap, val two: Bitmap?)

@Composable
internal fun HudAssets(id: String, revision: Int) {
    var update by remember(id) { mutableIntStateOf(0) }
    var history by remember(id) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var export by remember(id) { mutableStateOf("") }
    var index by remember(id) { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember(id) { mutableStateOf("") }
    var category by remember(id) { mutableIntStateOf(-1) }
    var selected by remember(id) { mutableStateOf("") }
    var reference by remember(id) { mutableStateOf("") }
    var objectValue by remember(id) { mutableStateOf<Any?>(null) }
    var filter by remember(id) { mutableStateOf("") }
    LaunchedEffect(id, revision, update) {
        try {
            val result=controlM4(id,"assets")
            val rows=result.items("media")
            index=rows
            error=""
            history=result.items("inspections")
            if (category<0) category=rows.firstOrNull()?.let { assetType(it.optString("path")) } ?: 0
            if (rows.none { it.optString("path")==selected }) selected=""
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error="尚未载入工作区，请打开相应会话并刷新。" }
    }
    val available=index.orEmpty().filter { assetType(it.optString("path"))==category }
    val viewports=listOf("390","844","1280").filter { w -> available.any { it.optString("path").contains(w) } }
    val matches=available.filter { it.optString("path").contains(filter) }
    val visible=selected.takeIf { s -> matches.any { it.optString("path")==s } } ?: matches.firstOrNull()?.optString("path").orEmpty()
    val other=reference.takeIf { s -> matches.any { it.optString("path")==s } && s!=visible }
    LaunchedEffect(id,visible,other,revision) {
        objectValue=null
        if (visible.isEmpty()) return@LaunchedEffect
        error=""
        try {
            objectValue=withContext(Dispatchers.IO) {
                val fs=M4Client.files
                val file=fs.resolve(visible)
                when(assetType(visible)) {
                    1 -> {
                        require(file.length() in 36..48L*1024*1024)
                        GlbLoader(file.readBytes()).parse()
                    }
                    2 -> try { extractMovie(file) }
                    catch(e: CancellationException) { throw e }
                    catch(_: Exception) { false }
                    else -> ImagePair(image(file),other?.let { image(fs.resolve(it)) })
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error="该文件暂时无法预览。请检查文件是否完整、格式和大小是否受支持。" }
    }
    M4Card {
        M4Heading("工作区产物", HIcons.Folder, index?.size?.let { "最近 ${it} 项" }.orEmpty())
        Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            listOf("图片","三维","视频").forEachIndexed { i,name ->
                M4Action(name,Modifier.weight(1f),active=i==category) {
                    category=i;filter="";selected="";reference="";error=""
                }
            }
        }
        if (category==0 && viewports.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            for (w in listOf("")+viewports) M4Action(w.ifBlank { "所有视口" },active=filter==w) { filter=w;reference="" }
        }
        if (visible.isNotEmpty()) {
            Text(visible, color=HoshinoTheme.colors.text2, style=HoshinoTheme.type.codeSmall)
            when(val v=objectValue) {
                is GlbMesh -> GlbViewer(v)
                is MovieFrames -> MediaFrameScrubber(v)
                false -> M4Note("系统解码器无法读取缩略图，仍可尝试 FFmpeg 逐帧检查。")
                is ImagePair -> if (v.two!=null) ManualComparison(v.two,v.one,other.orEmpty(),visible) else {
                    Image(v.one.asImageBitmap(),"工作区图片",Modifier.fillMaxWidth().height(320.dp)
                        .background(Color(0xFF121D2A),ModuleShape),contentScale=ContentScale.Fit)
                    M4Note("在下方将另一张图片设为左图，即可拖动对照。")
                }
                else -> if (error.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth(), color=M4Mint)
            }
        } else if (index!=null) M4Note("当前分类暂无文件。生成图片、GLB 或视频后刷新即可预览。")
        if (error.isNotBlank()) M4Note(error,tint=HoshinoTheme.colors.danger)
    }
    if (category==2 && visible.isNotEmpty()) M4Card {
        MovieTimelinePane(id,visible,objectValue as? MovieFrames,revision) { export=it;update++ }
        if (export.isNotEmpty() && export!=visible && matches.any { it.optString("path")==export })
            M4Action("查看刚导出的片段",Modifier.fillMaxWidth()) { selected=export }
    }
    if (category==0) CraftCompareSheet(history,revision)
    if (matches.isNotEmpty()) M4Card {
        M4Heading("切换文件",HIcons.File)
        matches.forEach { r ->
            val path=r.optString("path")
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                M4Action(r.optString("name"),Modifier.weight(1f), active=path==visible) {
                    if(path==reference)reference=""
                    selected=path
                }
                if (category==0 && path!=visible) M4Action(if (path==other) "取消对照" else "设为左图",active=path==other) {
                    reference=if (path==other) "" else path
                }
            }
        }
    }
}
