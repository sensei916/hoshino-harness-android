package app.hoshino.harness.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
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
import app.hoshino.harness.MainActivity
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.PortableCapsule
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.SecureKeyScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CapsuleSheet(close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun transfer(uri: Uri?, restore: Boolean) {
        if (uri == null || busy) return
        val secret = password.toCharArray()
        password = ""
        status = ""
        busy = true
        scope.launch {
            try {
                val client = Hoshino.client as? DshHarnessClient ?: error("内核未连接")
                if (restore) {
                    PortableCapsule.restore(context, client, uri, secret)
                    context.startActivity(Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                } else {
                    PortableCapsule.export(context, client, uri, secret)
                    status = "已保存加密配置胶囊。"
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                status = if (restore) "未完成恢复。请检查口令、文件和剩余空间。" else "未完成导出。请暂停正在运行的会话并检查存储。"
            } finally {
                secret.fill('\u0000')
                busy = false
            }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { transfer(it, false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { transfer(it, true) }
    HSheet({ if (!busy) close() }, title = "加密配置胶囊") {
        SecureKeyScope()
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("在本机导出会话、记忆、连接器、MCP、系统调整记录和自动化。恢复前会先在本机保存原有数据。")
            HTextField(password, { password = it.take(128) }, label = "胶囊口令", password = true,
                hint = "至少 8 个字符。恢复时需输入同一个口令。")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HButton("导出", { save.launch("Hoshino-config.hsc") }, style = BtnStyle.Primary, enabled = !busy && password.length >= 8)
                HButton("选择胶囊恢复", { open.launch(arrayOf("application/octet-stream", "*/*")) }, enabled = !busy && password.length >= 8)
            }
            if (busy) Text("正在处理，请稍候…")
            if (status.isNotBlank()) Text(status)
        }
    }
}
