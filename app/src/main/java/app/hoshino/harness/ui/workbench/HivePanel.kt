package app.hoshino.harness.ui.workbench

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

private val keyPattern = Regex("[a-f0-9]{64}")

@Composable
internal fun HivePanel(connected: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(JSONObject()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var primary by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var offers by remember { mutableStateOf(emptyList<JSONObject>()) }
    var mode by remember { mutableIntStateOf(0) }
    var advertise by remember { mutableStateOf(false) }
    val sharing = state.optBoolean("sharing")
    val available = connected && !busy
    val full = Modifier.fillMaxWidth()
    val pub = state.optString("publicKey")
    fun copy(txt: String) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("公开配对信息", txt))
        message = "已复制公开配对信息"
    }
    fun send(action: String, id: String = "") {
        if (!available) return
        busy = true
        message = ""
        scope.launch {
            try {
                val q = JSONObject().put("action", action)
                when (action) {
                    "discover" -> q.put("host", host.trim())
                    "pair" -> q.put("contact", contact.trim()).put("name", label.trim())
                    "share" -> q.put("primary", primary.trim()).put("host", host.trim()).put("mdns", advertise)
                    "forget" -> q.put("id", id)
                }
                val result = controlM4("", "hive", q)
                if (action == "discover") {
                    offers = result.items("offers")
                    message = if (offers.isEmpty()) "没有发现同一网络的节点，可粘贴公开配对卡。" else "选择设备后请再核对指纹。"
                } else {
                    state = result
                    if (host.isBlank()) host = result.optJSONArray("addresses").strings().firstOrNull().orEmpty()
                    when (action) {
                        "pair" -> {
                            mode = 0
                            contact = ""
                            offers = emptyList()
                            label = ""
                            message = "设备身份已核验，配对成功"
                        }
                        "stop" -> { primary = ""; advertise = false; message = "本机已停止接收控制" }
                        "forget" -> message = "已解除本机配对"
                        "probe" -> message = "已更新设备状态"
                        "share" -> primary = ""
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                message = when (action) {
                    "share" -> "共享未启动。检查本机私网地址、端口 17733 和主手机公钥。"
                    "discover" -> "无法在此地址发现设备。可改用配对卡。"
                    "pair" -> "配对失败。请核对指纹、授权和在线状态，最多接入两台备用手机。"
                    else -> "暂时无法读取本机配对状态，请检查内核连接和设备密钥。"
                }
            } finally { busy = false }
        }
    }
    LaunchedEffect(connected) {
        if (connected) send("status") else { state = JSONObject(); offers = emptyList() }
    }
    M4Card(Modifier.testTag("hive-panel")) {
        M4Heading("多设备协作", HIcons.Layers, if (sharing) "共享中" else "私有连接")
        Row(full, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("我的设备", "添加设备", "共享本机").forEachIndexed { i, option ->
                M4Action(option, Modifier.weight(1f), active = mode == i) { mode = i; message = "" }
            }
        }
        if (!connected) M4Note("连接本地内核后，可管理你的设备。")
        if (busy) LinearProgressIndicator(full, color = M4Mint)
        if (message.isNotBlank()) M4Note(message)
        if (sharing) {
            M4Note("本机虚拟屏 1–3 正在接收指定主手机的操作。内核重启后共享自动停止。")
            M4Action("停止共享", full, enabled = available) { send("stop") }
        }
        when (mode) {
            0 -> HiveDeviceRows(state, available) { op, id -> send(op, id) }
            1 -> {
                M4Note("把这台主手机的公钥交给自有电脑，或填到备用手机的「共享本机」。核对配对卡后再连接。")
                if (pub.matches(keyPattern)) {
                    PublicLine(pub)
                    M4Action("复制主手机公钥", full, HIcons.Copy) { copy(pub) }
                }
                HiveField("设备名称（可选）", label) { label = it.take(28) }
                HiveField("公开配对卡", contact, 5) { contact = it.take(1500) }
                val card = remember(contact) { runCatching { JSONObject(contact.trim()) }.getOrNull() }
                val pin = card?.optString("pin").orEmpty()
                if (pin.matches(keyPattern)) {
                    M4Note("请和对端逐位核对此证书指纹")
                    PublicLine(pin)
                }
                M4Action("核对指纹并配对", full, HIcons.Link, active = true,
                    enabled = available && pin.matches(keyPattern) && pub.isNotBlank()) { send("pair") }
                HorizontalDivider()
                HiveField("本机私网 IPv4", host) { host = it.take(15); offers = emptyList() }
                M4Action("查找已启用发现的节点", full, enabled = available && host.isNotBlank()) { send("discover") }
                offers.forEach { p ->
                    M4Action((if (p.optString("role") == "handset") "备用手机" else "电脑") +
                        "  ·  " + p.optString("host") + "  ·  " + p.optString("pin").take(8), full) {
                        contact = p.toString()
                        message = "请和设备上的配对卡核对指纹"
                    }
                }
            }
            2 -> if (!sharing) {
                M4Note("仅在备用手机上开启。主手机可在三个虚拟屏内打开应用、点击、滑动和返回。请先完成系统授权。")
                HiveField("主手机公钥", primary, 3) { primary = it.trim().take(64) }
                HiveField("本机私网 IPv4", host) { host = it.take(15) }
                Row(full, verticalAlignment = Alignment.CenterVertically) {
                    M4Note("让同一局域网发现本机", Modifier.weight(1f))
                    Switch(advertise, { advertise = it }, enabled = available)
                }
                M4Action("向主手机共享虚拟屏", full, active = true, enabled = available &&
                    primary.matches(keyPattern) && primary != pub && host.isNotBlank()) { send("share") }
            } else {
                val card = state.child("contact")
                M4Note(if (state.optBoolean("advertising")) "本机允许局域网发现" else "通过配对卡连接")
                PublicLine(card.optString("pin"))
                M4Action("复制本机配对卡", full, HIcons.Copy, enabled = card.has("pin")) { copy(card.toString()) }
            }
        }
    }
}

@Composable
private fun HiveDeviceRows(state: JSONObject, enabled: Boolean, action: (String, String) -> Unit) {
    val devices = state.items("devices")
    if (devices.isEmpty()) {
        M4Note("添加电脑可分工修改项目或比较两份方案。每台备用手机提供 3 个虚拟屏席位，共可扩展到第 9 屏。")
    } else {
        for (device in devices) {
            val id = device.optString("id")
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(device.optString("name"), Modifier.weight(1f), color = HoshinoTheme.colors.text,
                    style = HoshinoTheme.type.title)
                val caps = device.child("capabilities")
                if (device.optBoolean("online")) M4Label("最近在线")
                else M4Label(if (caps.length() == 0) "待检测" else "已配对", HoshinoTheme.colors.text2)
            }
            val range = if (device.has("firstLane")) "虚拟屏 " + device.optInt("firstLane") + " – " + device.optInt("lastLane")
                else (device.child("capabilities").optJSONArray("tasks").strings() +
                    device.child("capabilities").optJSONArray("drivers").strings()).joinToString(" · ").ifEmpty { "电脑节点" }
            M4Note(range)
            SelectionContainer { M4Note(id) }
            M4Action("解除配对", enabled = enabled) { action("forget", id) }
        }
    }
    M4Action(if (devices.isEmpty()) "刷新设备" else "检测已配对设备", Modifier.fillMaxWidth(), HIcons.Plug,
        enabled = enabled) { action(if (devices.isEmpty()) "status" else "probe", "") }
}

@Composable
private fun PublicLine(value: String) = SelectionContainer {
    Text(value, style = HoshinoTheme.type.codeSmall, color = HoshinoTheme.colors.text)
}

@Composable
private fun HiveField(title: String, value: String, lines: Int = 1, edit: (String) -> Unit) =
    OutlinedTextField(value, edit, Modifier.fillMaxWidth(), label = { Text(title) }, singleLine = lines == 1, maxLines = lines)
