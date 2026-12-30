package app.hoshino.harness.ui.workbench

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal fun readCraftProof(file: File, row: JSONObject): Bitmap {
    val length=row.getInt("bytes")
    require(length in 1..4*1024*1024 && file.isFile && file.length()==length.toLong())
    val bytes=ByteArray(length)
    java.io.DataInputStream(file.inputStream()).use { input ->
        input.readFully(bytes); require(input.read()==-1)
    }
    val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    require(digest==row.getString("sha256"))
    val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true; inSampleSize=1 }
    BitmapFactory.decodeByteArray(bytes,0,length,opts)
    require(opts.outWidth in 1..8192 && opts.outHeight in 1..8192)
    while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>2000) opts.inSampleSize*=2
    opts.inJustDecodeBounds=false
    return checkNotNull(BitmapFactory.decodeByteArray(bytes,0,length,opts))
}

internal data class CraftPlate(val left: Bitmap?, val right: Bitmap, val first: String, val second: String, val kind: String)
@Composable
internal fun CraftCompareContent(value: CraftPlate) {
    val left=value.left
    var swapped by remember(value) { mutableStateOf(false) }
    if (left==null) {
        Image(value.right.asImageBitmap(),value.second,Modifier.fillMaxWidth().height(320.dp)
            .clip(ModuleShape).background(Color(0xFF0A1120)),contentScale=ContentScale.Fit)
    } else {
        val title=when(value.kind) {
            "contest" -> "候选并排复核"
            "repair" -> "初稿与修订"
            "arena" -> "同题对照"
            else -> "画面对比"
        }
        if (swapped) VisualDiffSlider(value.right,left,value.second,value.first,title)
        else VisualDiffSlider(left,value.right,value.first,value.second,title)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            M4Action("左右互换",Modifier.testTag("craft-swap")) { swapped=!swapped }
            M4Note("拖动分隔线，或使用滑块逐步对照同一位置。",Modifier.weight(1f))
        }
    }
}

@Composable
internal fun CraftCompareSheet(inspections: List<JSONObject>, revision: Int) {
    if (inspections.isEmpty()) return
    var selected by remember(inspections) { mutableIntStateOf(0) }
    val item=inspections[selected]
    var plate by remember(item,revision) { mutableStateOf<CraftPlate?>(null) }
    var unavailable by remember(item,revision) { mutableStateOf(false) }
    LaunchedEffect(item,revision) {
        try {
            plate=withContext(Dispatchers.IO) {
                val fs=M4Client.files
                fun decode(q: JSONObject)=readCraftProof(fs.resolve(q.getString("path")),q)
                val a=item.optJSONObject("left")
                val b=item.getJSONObject("right")
                CraftPlate(a?.let { decode(it) },decode(b),a?.optString("name").orEmpty(),
                    b.optString("name"),item.optString("kind"))
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { unavailable=true }
    }
    M4Card {
        M4Heading("本次会话的审片记录",HIcons.Image,"${selected+1} / ${inspections.size}")
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            inspections.forEachIndexed { i,q ->
                val label=when(q.optString("kind")) { "repair" -> "修订"; "contest" -> "候选"; else -> "渲染" }
                M4Action("${i+1} · $label",Modifier.testTag("craft-$i"),active=selected==i) { selected=i }
            }
        }
        val state=when(item.optString("state")) {
            "NEEDS_FIX" -> "待修正"; "SELECTED" -> "已选定"; "RENDERED" -> "已渲染"
            "ACCEPTED" -> "已采纳"; "NO_VISION" -> "缺少视觉模型"; else -> "检查记录"
        }
        Text(item.optString("label"),style=HoshinoTheme.type.codeSmall,color=HoshinoTheme.colors.text,
            maxLines=2,overflow=TextOverflow.Ellipsis)
        val value=plate
        when {
            unavailable -> M4Note("画面缺失或校验不符，请刷新审片记录。",tint=HoshinoTheme.colors.danger)
            value!=null -> {
                CraftCompareContent(value)
                M4Note("$state · 已核对文件指纹，图像可用于人工复核。")
            }
            else -> LinearProgressIndicator(Modifier.fillMaxWidth(),color=M4Mint)
        }
    }
}

/** Bring any two exported images into a comparison. File names are suggestions only. */
@Composable
internal fun ManualComparison(before: Bitmap, after: Bitmap, a: String, b: String) {
    val auto=remember(a,b) {
        a.substringAfterLast('/').contains("codex",true) && Regex("m4[._-]?5",RegexOption.IGNORE_CASE).containsMatchIn(b.substringAfterLast('/'))
    }
    var arena by remember(a,b) { mutableStateOf(auto) }
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp),modifier=Modifier.horizontalScroll(rememberScrollState())) {
        M4Action("初稿与修订",active=!arena) { arena=false }
        M4Action("Codex 与 M4.5",active=arena) { arena=true }
    }
    M4Note("左 · ${a.substringAfterLast('/')}\n右 · ${b.substringAfterLast('/')}")
    if(arena) M4Note("标签按所选顺序展示。请核对同题、模型和推理档位，单凭图片无法判定胜负。")
    val plate=remember(before,after,arena) {
        if(arena) CraftPlate(before,after,"独立 Codex","M4.5","arena")
        else CraftPlate(before,after,"初稿","修订稿","repair")
    }
    CraftCompareContent(plate)
}
