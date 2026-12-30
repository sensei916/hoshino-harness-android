package app.hoshino.harness.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun ExternalExecutorScreen(back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val client = Hoshino.client as? DshHarnessClient
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var bearer by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var hash by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    suspend fun call(action: String, body: JSONObject = JSONObject(), token: String = ""): JSONObject =
        client?.executorControl(body.put("action", action), token) ?: error("内核未连接")

    val refreshOrder = remember { ExecutorRefreshOrder() }
    suspend fun refresh() {
        val request = refreshOrder.begin()
        val s = call("status")
        if (!refreshOrder.current(request)) return
        val first = status == null
        status = s
        if (first && address.isBlank() && !s.isNull("endpoint")) address = s.optString("endpoint")
    }

    suspend fun syncInputIfChanged() {
        val trimmed = address.trim()
        ExecutorForm.addressProblem(trimmed)?.let { error(it) }
        if (ExecutorForm.inputChanged(status, trimmed, bearer)) {
            val submitted = bearer
            call(
                "configure",
                JSONObject().put("endpoint", trimmed),
                if (ExecutorForm.supportsBearerToken(trimmed)) bearer.trim() else "",
            )
            if (address.trim() == trimmed && bearer == submitted) bearer = ""
        }
    }

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch { try { block() } catch (e: Exception) { message = e.message ?: "操作失败" } finally { busy = false } }
    }

    LaunchedEffect(client) { runCatching { refresh() }.onFailure { message = it.message ?: "无法读取外部执行器状态" } }

    PageScaffold("Codex App Server 与外部执行器", back, subtitle = "直接开启真 Codex App Server（B 模式），沿用 291 手机操作层与默认无审批自由度") {
        SectionLabel("当前会话内核")
        GroupCard {
            val driver = status?.optString("selectedDriver", status?.optString("driver", "A"))
            val defaultDriver = status?.optString("selectedDefault", status?.optString("defaultDriver", "A"))
            val hasSession = status?.optBoolean("hasSession") == true
            val selectable = !busy && hasSession
            val dirty = ExecutorForm.inputChanged(status, address, bearer)
            val ready = dirty && ExecutorForm.canProbeInput(address, bearer)
            fun choose(value: String) = run {
                if (value == "B") message = "正在执行 B 模式 6 项门禁校验并切换…"
                try {
                    if (value == "B") syncInputIfChanged()
                    call("select", JSONObject().put("driver", value))
                    message = if (value == "B") "已开启 B · Codex App Server，下一轮生效（保持无审批自由度）" else "已切换为 $value，下一轮生效"
                } finally {
                    runCatching { refresh() }
                }
            }
            fun chooseDefault(value: String) = run {
                if (value == "B") message = "正在校验 B 模式门禁并设为默认…"
                try {
                    if (value == "B") syncInputIfChanged()
                    call("set_default", JSONObject().put("driver", value))
                    message = if (value == "B") "新会话默认内核已设为 B · Codex App Server" else "新会话默认内核已恢复为 A · DSH 编排"
                } finally {
                    runCatching { refresh() }
                }
            }
            ListRow("A · DSH 编排", subtitle = "默认内置编排。关闭可回到 291。切换会停止当前回合，保留会话与未核实记录。", trailing = {
                HSettingsSwitch(driver == "A", { choose(if (it) "A" else "291") }, enabled = selectable)
            })
            Hairline()
            ListRow(
                "B · Codex App Server",
                subtitle = if (dirty) "开启时按当前输入保存并检测" else status?.optString("reason") ?: "读取门禁状态中",
                value = if (dirty) "配置已修改，待检测" else if (driver == "B" && status?.optString("driver") == "A") "已选 B，当前回退 A" else ExecutorForm.bGateBadge(status),
                trailing = {
                    HSettingsSwitch(
                        driver == "B",
                        { choose(if (it) "B" else "A") },
                        enabled = !busy && (ExecutorForm.canToggleB(status, hasSession, driver) || hasSession && ready),
                    )
                },
            )
            Hairline()
            ListRow(
                "新会话默认使用 B",
                subtitle = "开启后新建会话直接进入真 Codex App Server 模式；若地址移除或门禁失效，安全回退为 A。",
                trailing = {
                    HSettingsSwitch(
                        defaultDriver == "B",
                        { chooseDefault(if (it) "B" else "A") },
                        enabled = !busy && (defaultDriver == "B" || ExecutorForm.canToggleDefaultB(status) || ready),
                    )
                },
            )
            Hairline()
            ListRow(
                "数据与执行位置",
                subtitle = "所有手机操作、工作区文件与本地命令仍在本机宿主统一链路执行（默认无审批、不缩自由度）。远端 wss:// 对端会接收任务、截图和工具结果并在对端只读沙箱运行内置工具。",
            )
        }

        val probe = status?.takeUnless { ExecutorForm.inputChanged(it, address, bearer) }?.optJSONObject("probe")
        val checks = probe?.optJSONArray("checks")
        val lastErr = status?.takeUnless { it.isNull("lastTurnError") || ExecutorForm.inputChanged(it, address, bearer) }?.optString("lastTurnError").orEmpty()
        if ((checks != null && checks.length() > 0) || lastErr.isNotBlank()) {
            SectionLabel("B 模式门禁状态")
            GroupCard {
                if (checks != null) {
                    for (i in 0 until checks.length()) {
                        val c = checks.getJSONObject(i)
                        if (i > 0) Hairline()
                        ListRow(
                            c.optString("label"),
                            subtitle = c.optString("detail"),
                            value = if (c.optBoolean("ok")) "通过" else "未通过",
                        )
                    }
                }
                if (lastErr.isNotBlank()) {
                    if (checks != null && checks.length() > 0) Hairline()
                    ListRow("最近回合异常", subtitle = lastErr)
                }
            }
        }

        SectionLabel("地址与 Keystore 令牌")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val addrHint = ExecutorForm.addressProblem(address).takeIf { address.isNotBlank() }
                ?: ExecutorForm.bModeAddressNote(address)
            HTextField(
                address,
                { if (address.trim() != it.trim()) bearer = ""; address = it },
                Modifier.fillMaxWidth(),
                label = "Codex App Server 地址",
                placeholder = "/usr/local/bin/codex 或 ws://127.0.0.1:8765 或 wss://host:4500",
                mono = true,
                hint = addrHint,
            )
            if (ExecutorForm.supportsBearerToken(address)) {
                val hasToken = status?.optBoolean("hasToken") == true && address.trim() == status?.optString("endpoint")
                val tokenLabel = when {
                    address.trim().startsWith("wss://") && hasToken -> "B 专用访问令牌（Keystore 已保存，留空保留）"
                    address.trim().startsWith("wss://") -> "B 专用访问令牌（wss:// 必填，仅存 Android Keystore）"
                    hasToken -> "本机回环访问令牌（可选，Keystore 已保存）"
                    else -> "本机回环访问令牌（可选，留空无令牌）"
                }
                HTextField(bearer, { bearer = it }, Modifier.fillMaxWidth(), label = tokenLabel, password = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HButton("保存", {
                    val trimmed = address.trim()
                    ExecutorForm.addressProblem(trimmed)?.let { message = it } ?: run {
                        syncInputIfChanged()
                        refresh()
                        message = "已保存地址（可点击「检测 B 门禁」或直接打开 B 开关）"
                    }
                }, compact = true)
                HButton("检测 B 门禁", {
                    run {
                        message = "正在执行 6 项门禁校验…"
                        try {
                            syncInputIfChanged()
                            val r = call("probe")
                            val p = r.optJSONObject("probe")
                            message = if (r.optBoolean("ok")) {
                                "门禁全部通过（${p?.optLong("latencyMs") ?: 0} ms）：${p?.optString("reason") ?: ""}"
                            } else {
                                "门禁未通过：${p?.optString("reason") ?: "请检查配置"}"
                            }
                        } finally {
                            runCatching { refresh() }
                        }
                    }
                }, compact = true)
                HButton("测试连接", {
                    run {
                        message = "正在连接…"
                        try {
                            syncInputIfChanged()
                            val r = call("test")
                            message = if (r.optBoolean("bModeReady")) {
                                "连接与 B 门禁均通过，用时 ${r.optLong("ms")} ms"
                            } else {
                                "连接成功，用时 ${r.optLong("ms")} ms"
                            }
                        } finally {
                            runCatching { refresh() }
                        }
                    }
                }, compact = true)
            }
            if (ExecutorForm.supportsBearerToken(address) && status?.optBoolean("hasToken") == true && address.trim() == status?.optString("endpoint")) {
                HButton("清除已保存令牌", {
                    run {
                        call("configure", JSONObject().put("endpoint", address.trim()).put("clearToken", true))
                        bearer = ""
                        refresh()
                        message = "已清除该地址的 Keystore 访问令牌"
                    }
                }, compact = true)
            }
        }

        SectionLabel("可选委派（external_executor 工具）")
        GroupCard {
            ListRow("启用委派工具", subtitle = "默认关闭。仅控制 A 内核能否主动调用 external_executor 委派工具，不影响上方 B 模式开关。", trailing = {
                HSettingsSwitch(status?.optBoolean("enabled") == true, { on -> run { call("enable", JSONObject().put("enabled", on)); refresh() } }, enabled = !busy && status != null)
            })
            Hairline()
            ListRow("协议版本", value = status?.optString("protocol")?.ifBlank { null } ?: "—")
            Hairline()
            ListRow("最低服务端版本", value = status?.optString("minVersion")?.ifBlank { null } ?: status?.optString("version")?.ifBlank { null } ?: "—")
            Hairline()
            ListRow("连接状态", value = ExecutorForm.connectionLabel(status))
        }

        SectionLabel("下载执行器（可选）")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ListRow("Hoshino 不附带任何执行器程序。你可以填一个下载地址和它公布的 SHA-256，下载完校验一致才会启用；不一致会直接删除。")
            HTextField(url, { url = it }, Modifier.fillMaxWidth(), label = "下载地址", placeholder = "https://…", mono = true, hint = ExecutorForm.urlProblem(url).takeIf { url.isNotBlank() })
            HTextField(hash, { hash = it }, Modifier.fillMaxWidth(), label = "SHA-256 校验值", placeholder = "64 位十六进制", mono = true, hint = ExecutorForm.hashProblem(hash).takeIf { hash.isNotBlank() })
            HButton("下载并校验", {
                val problem = ExecutorForm.urlProblem(url) ?: ExecutorForm.hashProblem(hash)
                if (problem != null) message = problem
                else run { message = "正在下载…"; val r = call("download", JSONObject().put("url", url.trim()).put("sha256", hash.trim())); bearer = ""; address = r.optString("path"); message = "校验通过，已启用下载的程序（${r.optLong("bytes") / 1024} KB）"; refresh() }
            }, compact = true)
        }
        if (message.isNotBlank()) GroupCard { ListRow(message) }
    }
}
