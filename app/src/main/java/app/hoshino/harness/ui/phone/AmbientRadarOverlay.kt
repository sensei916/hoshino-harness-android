package app.hoshino.harness.ui.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.hoshino.harness.MainActivity
import app.hoshino.harness.phone.ocr.OcrModels
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.workbench.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.hoshino.harness.phone.LocalIntents

/** Explicit Android PROCESS_TEXT / SEND and in-app paste. Does not subscribe to global clipboard changes. */
class AmbientRadarOverlay : ComponentActivity() {
    private var initial by mutableStateOf("")
    private var message by mutableStateOf("")
    private var recognizing by mutableStateOf(false)
    private val replacement get() = intent.action == Intent.ACTION_PROCESS_TEXT &&
        !intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        initial = when (intent.action) {
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
            Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            else -> null
        }?.toString()?.take(32000).orEmpty()
        if (intent.action==Intent.ACTION_SEND && intent.type?.startsWith("image/")==true) {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { recognize(it) }
        }
        setContent {
            HoshinoTheme {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(.25f)).systemBarsPadding().imePadding().padding(14.dp),
                    contentAlignment = Alignment.BottomCenter) {
                    Column(Modifier.widthIn(max=580.dp).verticalScroll(rememberScrollState())) {
                        AmbientRadarContent(initial,recognizing,message,replacement,
                            onPaste = {
                                val clip=getSystemService(ClipboardManager::class.java).primaryClip
                                val value=if (clip!=null && clip.itemCount>0) clip.getItemAt(0).text?.toString().orEmpty() else ""
                                if (value.isNotEmpty()) initial=value.take(32000) else message="剪贴板没有可用的文字"
                            }, onDone={ output ->
                                if (replacement) setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, output))
                                else getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("本机处理结果",output))
                                finish()
                            }, onDraft={ text ->
                                startActivity(Intent(this@AmbientRadarOverlay,MainActivity::class.java)
                                    .putExtra("hoshino.prompt",text).putExtra("hoshino.new",true))
                                finish()
                            }, close=::finish)
                    }
                }
            }
        }
    }
    private fun recognize(uri: Uri) {
        recognizing=true
        lifecycleScope.launch {
            try {
                initial = withContext(Dispatchers.IO) {
                    require(uri.scheme=="content" && contentResolver.getType(uri)?.startsWith("image/")==true)
                    val decoder = ImageDecoder.createSource(contentResolver,uri)
                    val b = ImageDecoder.decodeBitmap(decoder) { d,info,_ ->
                        d.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                        val size=info.size
                        val factor=maxOf(size.width,size.height)/1600f
                        if (factor>1) d.setTargetSize((size.width/factor).toInt().coerceAtLeast(1),(size.height/factor).toInt().coerceAtLeast(1))
                    }
                    try {
                        val model=checkNotNull(OcrModels.engine(applicationContext))
                        model.recognize(b).filter { it.confidence>.55f }.sortedWith(compareBy({it.top},{it.left}))
                            .joinToString("\n") { it.text }.take(32000)
                    } finally { b.recycle() }
                }
                if (initial.isBlank()) message="未识别出清晰文字"
            } catch (_: Exception) { message="无法在本机读取该图片或识别文字。" }
            finally { recognizing=false }
        }
    }
}

@Composable
internal fun AmbientRadarContent(input:String,busy:Boolean,message:String,canReplace:Boolean,
    onPaste:()->Unit,onDone:(String)->Unit,onDraft:(String)->Unit,close:()->Unit) {
    var output by remember(input) { mutableStateOf(input) }
    val options=remember(input) { LocalIntents.choices(input) }
    M4Card {
        M4Heading("意图雷达",HIcons.Target,"本机处理")
        if (input.length>=32000) M4Note("仅载入了前 32,000 个字符，后续内容不会写回。")
        if (busy) M4Note("正在离线识别图片…")
        if (message.isNotBlank()) M4Note(message)
        OutlinedTextField(value=output,onValueChange={output=it.take(32000)},minLines=3,maxLines=7,
            label={Text("选中文字或截图文字")},modifier=Modifier.fillMaxWidth())
        options.chunked(2).forEach { pair ->
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                for ((name,result) in pair) M4Action(name,Modifier.weight(1f),active=output==result) {output=result}
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            M4Action("粘贴",Modifier.weight(1f),enabled=!busy,click=onPaste)
            M4Action("恢复",Modifier.weight(1f),enabled=!busy) {output=input}
            M4Action("关闭",Modifier.weight(1f),click=close)
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            M4Action("写入草稿",Modifier.weight(1f),enabled=output.isNotBlank()&&!busy) {onDraft(output)}
            M4Action(if(canReplace) "替换所选文字" else "复制结果",Modifier.weight(1f),active=true,
                enabled=output.isNotBlank()&&!busy&&(!canReplace||input.length<32000)) {onDone(output)}
        }
    }
}
