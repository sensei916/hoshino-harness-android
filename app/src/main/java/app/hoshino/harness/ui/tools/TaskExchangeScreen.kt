package app.hoshino.harness.ui.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.M2Intents
import app.hoshino.harness.core.SharedTask
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.SecureKeyScope
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.workbench.PairedTask
import app.hoshino.harness.workbench.PeerMailbox
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.workbench.TaskExchange
import app.hoshino.harness.workbench.capped
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TaskExchangeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val exchange = remember { TaskExchange(context) }
    val mailbox = remember { PeerMailbox(context) }
    val scope = rememberCoroutineScope()
    val colors = HoshinoTheme.colors
    val type = HoshinoTheme.type
    var paired by remember { mutableStateOf(exchange.paired()) }
    var key by remember { mutableStateOf("") }
    var task by remember { mutableStateOf<PairedTask?>(null) }
    var mailboxReceipt by remember { mutableStateOf<String?>(null) }
    var mailboxSettings by remember { mutableStateOf(false) }
    var mailboxAddress by remember { mutableStateOf(mailbox.address()) }
    var automatic by remember { mutableStateOf(mailbox.automatic()) }
    var mailboxToken by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var unpair by remember { mutableStateOf(false) }
    var resultId by remember { mutableStateOf(exchange.latestTask()) }
    var resultText by remember { mutableStateOf("") }
    var image by remember { mutableStateOf<android.net.Uri?>(null) }
    if (key.isNotEmpty() || mailboxToken.isNotEmpty()) SecureKeyScope()

    suspend fun resultPacket(): ByteArray = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val selected = image
        val bytes = selected?.let { file ->
            checkNotNull(resolver.openInputStream(file)).use { it.capped(TaskExchange.MaxImage) }
        }
        exchange.result(resultId.trim(), resultText.trim(), bytes, selected?.let(resolver::getType))
    }

    fun work(failure: String, job: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try {
                job()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = failure
            } finally {
                busy = false
            }
        }
    }
    val importTask = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work("无法导入。请确认任务发给这台手机、尚未过期且从未导入。") {
            mailboxReceipt = null
            task = withContext(Dispatchers.IO) {
                checkNotNull(context.contentResolver.openInputStream(uri)).use(exchange::read)
            }
        }
    }
    val selectImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        image = uri
    }
    val exportResult = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) work("无法保存结果。请检查任务编号和图片，图片最多 2 MB。") {
            val packet = resultPacket()
            withContext(Dispatchers.IO) { checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(packet) } }
            notice = "已保存加密结果"
        }
    }

    PageScaffold("跨设备文件派单", onBack) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("只与你配对的电脑交换加密任务文件。可用数据线、自有局域网共享目录或已有的文件传输工具。收到任务后先检查，再带到对话。", style = type.body, color = colors.text2)
            if (!paired) {
                HButton("创建配对密钥", {
                    work("未能生成配对密钥") {
                        key = withContext(Dispatchers.IO) { exchange.generatePairingKey() }
                        paired = true
                    }
                }, enabled = !busy, style = BtnStyle.Primary)
            } else {
                if (key.isNotEmpty()) {
                    Text("仅将密钥交给自己的电脑，使用 tools/paired-task.mjs 创建任务。", style = type.body, color = colors.text2)
                    HButton("复制密钥", {
                        val clip = ClipData.newPlainText("Hoshino pairing", key)
                        if (Build.VERSION.SDK_INT >= 33) {
                            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                        }
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                    })
                    HButton("关闭密钥显示", { key = "" })
                }
                HButton("导入加密任务", { importTask.launch(arrayOf("*/*")) }, enabled = !busy, style = BtnStyle.Primary)
                HButton("配对收件箱", { mailboxSettings = true }, enabled = !busy)
                if (mailbox.address().isNotBlank() && !mailbox.automatic()) HButton("收取电脑任务", {
                    work("无法从已配对电脑收取任务。") {
                        val oldAck = withContext(Dispatchers.IO) { exchange.pendingMailboxAck() }
                        if (oldAck.isNotBlank()) {
                            mailbox.acknowledge(oldAck)
                            withContext(Dispatchers.IO) { exchange.clearMailboxAck(oldAck) }
                        }
                        val offered = mailbox.getTask(exchange)
                        mailboxReceipt = offered?.receipt
                        task = offered?.task
                        if (task == null) notice = "暂无电脑任务"
                    }
                }, enabled = !busy)
                HButton("解除配对", { unpair = true }, enabled = !busy)
            }
            if (notice.isNotBlank()) Text(notice, style = type.caption, color = colors.text2)
        }
        if (paired) {
            SectionLabel("加密返还结果")
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HTextField(resultId, { resultId = it.take(36) }, Modifier.fillMaxWidth(), label = "任务编号")
                HTextField(resultText, { resultText = it.take(60_000) }, Modifier.fillMaxWidth(), label = "要返还的文字", singleLine = false, minLines = 3)
                GroupCard {
                    ListRow(if (image == null) "选择要返还的图片" else "已选图片 · 点此更换", onClick = {
                        selectImage.launch(arrayOf("image/png", "image/jpeg", "image/webp"))
                    })
                    if (image != null) ListRow("移除图片", onClick = { image = null })
                }
                HButton("保存加密结果", { exportResult.launch("hoshino-result.hoshino") },
                    enabled = !busy && resultId.length == 36 && (resultText.isNotBlank() || image != null))
                if (mailbox.address().isNotBlank()) HButton("加密返还给电脑", {
                    work("对端未确认收件。可检查连接后重试。") {
                        mailbox.returnResult(resultPacket())
                        notice = "电脑已收到加密结果"
                    }
                }, enabled = !busy && resultId.length == 36 && (resultText.isNotBlank() || image != null))
            }
        }
    }
    if (mailboxSettings) HDialog("配置配对收件箱", onDismiss = { mailboxSettings = false; mailboxToken = "" },
        confirmText = "保存", confirmEnabled = !busy, onConfirm = {
            work("无法保存。请检查地址与令牌。") {
                withContext(Dispatchers.IO) { mailbox.configure(mailboxAddress, mailboxToken, automatic) }
                mailboxToken = ""
                mailboxSettings = false
                notice = "已保存收件箱"
            }
        }) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HTextField(mailboxAddress, { mailboxAddress = it.take(426) }, label = "对端地址", placeholder = "https://你的电脑地址")
            HTextField(mailboxToken, { mailboxToken = it.take(512) }, label = "访问令牌", placeholder = "同一地址可留空保留令牌", password = true)
            ListRow("后台自动提交", subtitle = "使用主模型，仍按会话设置审批。安卓休眠时可能延后收取。",
                trailing = { HSwitch(automatic, { automatic = it }) })
        }
    }
    val incoming = task
    if (incoming != null) HDialog(
        "查看电脑发来的任务", onDismiss = { task = null }, confirmText = "带到对话草稿", confirmEnabled = !busy,
        onConfirm = {
            work("未能导入，可能已过期或已导入过。") {
                val receipt = mailboxReceipt
                withContext(Dispatchers.IO) { exchange.accept(incoming, receipt) }
                resultId = incoming.id
                task = null
                M2Intents.pending.value = SharedTask(text = incoming.prompt, newTask = true)
                if (receipt != null && runCatching { mailbox.acknowledge(receipt) }.isSuccess) {
                    withContext(Dispatchers.IO) { exchange.clearMailboxAck(receipt) }
                }
            }
        },
    ) {
        SelectionContainer { Text(incoming.prompt, style = type.body, color = colors.text) }
    }
    if (unpair) HDialog("解除电脑配对？", onDismiss = { unpair = false }, confirmText = "解除", danger = true, onConfirm = {
        unpair = false
        work("未能解除配对") {
            withContext(Dispatchers.IO) { mailbox.clear(); exchange.unpair() }
            mailboxAddress = ""
            automatic = false
            key = ""
            paired = false
        }
    }) { Text("手机将无法打开这把密钥加密的任务。", style = type.body, color = colors.text2) }
}
