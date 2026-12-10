package app.hoshino.harness.core

/**
 * 审批档。键与插件 hoshino-m2 的 approval.json `mode` 一致。
 * 审批档只决定「要不要弹确认卡」，权限档（只读 / 工作区 / 完全访问）的边界由内核插件先行判定，任何审批档都放宽不了。
 */
enum class ApprovalMode(val key: String, val label: String, val description: String) {
    Manual("manual", "手动", "每次写文件、执行命令、联网等操作都先弹卡确认。"),
    Rules("rules", "规则", "按你写的规则自动允许或拒绝，没有命中的仍弹卡。"),
    Model("model", "审批模型", "由你指定的审批模型判断，失败或超时仍交给你。"),
    Auto("auto", "自动", "按策略自动放行；删除、重置、安装插件、自更新，以及手机上的发送/删除/下单/提交等高危操作仍要确认。");

    companion object {
        val Default = Manual
        fun of(key: String?): ApprovalMode? = entries.firstOrNull { it.key == key }
    }
}

/** 某个会话此刻的审批设置：全局默认、本会话覆盖（可能没有）、实际生效的档。 */
data class ApprovalState(
    val defaultMode: ApprovalMode = ApprovalMode.Default,
    val sessionMode: ApprovalMode? = null,
    val effective: ApprovalMode = sessionMode ?: defaultMode,
) {
    /** 本会话是否跟随默认（没有单独设置）。 */
    val followsDefault: Boolean get() = sessionMode == null
}

/** 切换审批档时应用到哪里。 */
enum class ApprovalScope(val key: String, val label: String) {
    Session("session", "仅本会话"),
    Default("default", "设为默认（新会话和未单独设置的会话）"),
    /** 清除本会话的单独设置，回到跟随默认。 */
    FollowDefault("clear", "跟随默认"),
}

object ApprovalModeRules {
    /** 选了某档后本地预估的新状态（真实结果以内核返回为准，用于乐观更新和新会话尚未创建时）。 */
    fun apply(state: ApprovalState, mode: ApprovalMode, scope: ApprovalScope): ApprovalState = when (scope) {
        ApprovalScope.Session -> state.copy(sessionMode = mode, effective = mode)
        ApprovalScope.Default -> state.copy(defaultMode = mode, sessionMode = null, effective = mode)
        ApprovalScope.FollowDefault -> state.copy(sessionMode = null, effective = state.defaultMode)
    }

    const val SYSTEM_LIMITS = "发送、删除、下单、提交等高风险操作每次都要确认；付款、密码和验证码由你亲自处理。"

}

/**
 * 审批档的内存账本，语义与插件 approval.json 相同（默认档 + 每会话覆盖，会话覆盖优先）。
 * 演示客户端用它实现切换；单测用它验证切换规则与插件一致。
 */
class ApprovalBook(private var defaultMode: ApprovalMode = ApprovalMode.Default) {
    private val overrides = LinkedHashMap<String, ApprovalMode>()
    @Synchronized fun state(sessionId: String?): ApprovalState {
        val own = sessionId?.let { overrides[it] }
        return ApprovalState(defaultMode, own, own ?: defaultMode)
    }
    @Synchronized fun set(sessionId: String?, mode: ApprovalMode, scope: ApprovalScope): ApprovalState {
        when (scope) {
            ApprovalScope.Default -> { defaultMode = mode; sessionId?.let { overrides.remove(it) } }
            ApprovalScope.Session -> overrides[requireNotNull(sessionId) { "缺少会话" }] = mode
            ApprovalScope.FollowDefault -> overrides.remove(requireNotNull(sessionId) { "缺少会话" })
        }
        return state(sessionId)
    }
    @Synchronized fun forget(sessionIds: Collection<String>) { sessionIds.forEach { overrides.remove(it) } }
}
