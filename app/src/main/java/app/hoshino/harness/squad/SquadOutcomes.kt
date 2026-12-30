package app.hoshino.harness.squad

import dev.hoshino.bridge.KernelRpcException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import app.hoshino.harness.squad.SquadCoordinator.TurnAborted

internal fun SquadCoordinator.classify(e: Exception, step: SquadDispatchStep): SquadDispatchException {
    if (e is SquadDispatchException) {
        val kernelCode = (e.cause as? KernelRpcException)?.code
        if (e.step.notYetPrompted && kernelCode in setOf("session/not-found", "session/session-not-found"))
            return SquadDispatchException(SquadDispatchStep.OpenSession,
                "原成员会话已不存在。下次手动发送会新建；本次没有重发", invalidatesSession = true, cause = e)
        return e
    }
    if (e is TurnAborted) return SquadDispatchException(SquadDispatchStep.TurnEnd, "内核确认本轮已取消；没有补跑")
    if (e is KernelRpcException) {
        val code = e.code.takeIf { it.matches(Regex("[a-zA-Z0-9/_.-]{1,80}")) }
        return when (code) {
            "session/not-found", "session/session-not-found" -> SquadDispatchException(SquadDispatchStep.OpenSession,
                "原成员会话已不存在。下次手动发送会新建；本次没有重发", invalidatesSession = true)
            "session/model-unavailable" -> SquadDispatchException(SquadDispatchStep.ModelSelection,
                "内核没有接受这个成员选择的模型；未切换、未重发")
            else -> SquadDispatchException(step,
                "本地内核操作被拒绝${code?.let { "（$it）" }.orEmpty()}；没有自动重发")
        }
    }
    val detail = when (step) {
        SquadDispatchStep.Connection -> "本地内核未就绪；没有发送"
        SquadDispatchStep.Config -> "成员配置不可用；没有发送"
        SquadDispatchStep.OpenSession -> "没有建好成员会话；没有发送"
        SquadDispatchStep.FollowSession -> "没有接通成员的事件流；没有发送"
        SquadDispatchStep.Isolation -> "只读隔离未确认；没有发送"
        SquadDispatchStep.ModelSelection -> "没能选中原配置的模型；没有改用其他模型"
        SquadDispatchStep.Attachment -> "附件没能准备好；没有发送"
        SquadDispatchStep.Submit -> if (!transport.connected)
            "本地内核连接断开，发送状态未确认；不会自动补发"
            else "本地内核没有确认收下这条消息；不会自动补发"
        SquadDispatchStep.EventStart -> "未收到成员开始事件；不会自动补发"
        SquadDispatchStep.TurnEnd -> "轮次状态没有确认；不会自动补发"
        SquadDispatchStep.Storage -> "群聊记录没能写入本机"
    }
    return SquadDispatchException(step,detail,cause=e)
}

internal suspend fun <T : Any> SquadCoordinator.deadline(step: SquadDispatchStep, ms: Long, message: String,
                                       work: suspend () -> T): T =
    withTimeoutOrNull(ms) { work() } ?: throw SquadDispatchException(step,message)
