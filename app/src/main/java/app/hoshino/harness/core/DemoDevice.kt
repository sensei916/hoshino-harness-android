package app.hoshino.harness.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update

internal suspend fun DemoClientState.upsertSchedule(schedule: Schedule) = _schedules.update { l ->
    if (l.any { it.id == schedule.id }) l.map { if (it.id == schedule.id) schedule else it } else listOf(schedule) + l
}

internal suspend fun DemoClientState.setScheduleEnabled(scheduleId: String, enabled: Boolean) =
    _schedules.update { l -> l.map { if (it.id == scheduleId) it.copy(enabled = enabled) else it } }

internal suspend fun DemoClientState.runScheduleNow(scheduleId: String) {
    delay(800)
    _schedules.update { l -> l.map { if (it.id == scheduleId) it.copy(runs = listOf(ScheduleRun(now(), true, "手动运行完成（模拟）")) + it.runs) else it } }
}

internal suspend fun DemoClientState.deleteSchedule(scheduleId: String) = _schedules.update { l -> l.filterNot { it.id == scheduleId } }

internal suspend fun DemoClientState.upsertGoal(goal: Goal) = _goals.update { l ->
    if (l.any { it.id == goal.id }) l.map { if (it.id == goal.id) goal else it } else listOf(goal) + l
}

internal suspend fun DemoClientState.setGoalStatus(goalId: String, status: GoalStatus) =
    _goals.update { l -> l.map { if (it.id == goalId) it.copy(status = status, updatedAt = now()) else it } }

internal suspend fun DemoClientState.refreshSystemAccess(): SystemAccessRoute { _systemAccess.value = SystemAccess.route(_shizuku.value == ShizukuStatus.Ready); return _systemAccess.value }

internal suspend fun DemoClientState.refreshShizuku() {
    delay(500)
    // 模拟：用户按引导启动后再次检查
    if (_shizuku.value == ShizukuStatus.NotInstalled) _shizuku.value = ShizukuStatus.NotRunning
    else if (_shizuku.value == ShizukuStatus.NotRunning) _shizuku.value = ShizukuStatus.NotAuthorized
}

internal suspend fun DemoClientState.requestShizukuPermission() {
    delay(700)
    if (_shizuku.value == ShizukuStatus.NotAuthorized) _shizuku.value = ShizukuStatus.Ready
    refreshSystemAccess()
}

internal suspend fun DemoClientState.restartKernel() {
    _kernel.update { it.copy(running = false) }
    _connection.value = ConnectionState.Connecting
    delay(1500)
    _kernel.update { it.copy(running = true) }
    _connection.value = ConnectionState.Connected
    _restart.value = false
}

internal suspend fun DemoClientState.kernelLogs(): List<String> = listOf(
    "[21:40:01] dsh 0.9.4 starting (headless, stdio bridge)",
    "[21:40:01] node v22.11.0 arm64",
    "[21:40:02] plugins loaded: 10 enabled, 1 disabled",
    "[21:40:02] sandbox proot ready: alpine 3.20",
    "[21:40:02] mcp filesystem connected (3 tools)",
    "[21:40:03] mcp github error: 401 Unauthorized",
    "[21:40:03] bridge listening",
)

internal suspend fun DemoClientState.requestCapability(capabilityId: String) {
    delay(300)
    _caps.update { l -> l.map { if (it.id == capabilityId) it.copy(granted = true) else it } }
}

internal suspend fun DemoClientState.openTerminal(): String {
    val id = nid("term")
    val banner = listOf(
        TerminalLine("Welcome to Alpine Linux 3.20 (proot)", TerminalStream.Output),
        TerminalLine("输入 help 查看可用命令（模拟终端）", TerminalStream.Output),
    )
    _terminals.update { it + TerminalSession(id, "shell ${it.size + 1}", banner) }
    return id
}

internal suspend fun DemoClientState.closeTerminal(terminalId: String) = _terminals.update { l -> l.filterNot { it.id == terminalId } }

internal suspend fun DemoClientState.terminalInput(terminalId: String, input: String) {
    fun append(lines: List<TerminalLine>, clear: Boolean = false) = _terminals.update { l ->
        l.map { if (it.id == terminalId) it.copy(lines = if (clear) emptyList() else it.lines + lines) else it }
    }
    append(listOf(TerminalLine("~/workspace $ $input", TerminalStream.Input)))
    delay(120)
    val cmd = input.trim()
    val out = when {
        cmd.isEmpty() -> emptyList()
        cmd == "clear" -> { append(emptyList(), clear = true); return }
        cmd == "help" -> listOf("可用：ls pwd uname whoami date echo clear")
        cmd == "ls" -> listOf("AGENTS.md  README.md  app  package.json  src")
        cmd == "pwd" -> listOf("/root/workspace")
        cmd.startsWith("uname") -> listOf("Linux localhost 5.15.0-android aarch64 Linux")
        cmd == "whoami" -> listOf("root")
        cmd == "date" -> listOf(java.util.Date().toString())
        cmd.startsWith("echo ") -> listOf(cmd.removePrefix("echo "))
        else -> listOf("sh: ${cmd.substringBefore(' ')}: not found")
    }
    val stream = if (out.firstOrNull()?.startsWith("sh:") == true) TerminalStream.Error else TerminalStream.Output
    append(out.map { TerminalLine(it, stream) })
}
