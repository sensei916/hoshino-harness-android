package app.hoshino.harness.core

/**
 * 审批档。键与插件 hoshino-m2 的 approval.json `mode` 一致。
 * 286：恢复 [None]（无审批）并作为默认档；用户仍可随时切回手动/规则/审批模型/自动。
 * 审批档只决定「要不要弹确认卡」，权限档（只读 / 工作区 / 完全访问）的边界由内核插件先行判定。
 */
enum class ApprovalMode(val key: String, val label: String, val description: String) {
    Manual("manual", "手动", "每次写文件、执行命令、联网等操作都先弹卡确认。"),
    Rules("rules", "规则", "按你写的规则自动允许或拒绝，没有命中的仍弹卡。"),
    Model("model", "审批模型", "由你指定的审批模型判断，失败或超时仍交给你。"),
    Auto("auto", "自动", "按策略自动放行；开启高危确认时，删除、重置、安装插件、自更新等仍询问一次。"),
    None("none", "无审批", "所有工具调用、文件写入、shell、联网、跨 App 虚拟屏操作与高危操作默认直接执行，不再弹卡；随时可停止或手动接管，审计照常记录。");

    companion object {
        val Default = None
        fun of(key: String?): ApprovalMode? = entries.firstOrNull { it.key == key }
    }
}

/** 某个会话此刻的审批设置：全局默认、本会话覆盖（可能没有）、实际生效的档。 */
data class ApprovalState(
    val defaultMode: ApprovalMode = ApprovalMode.Default,
    val sessionMode: ApprovalMode? = null,
    val effective: ApprovalMode = sessionMode ?: defaultMode,
) {
    val noApproval: Boolean get() = effective == ApprovalMode.None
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
    /** 286：无审批已恢复为默认可用模式，切换不再重复弹风险确认框。 */
    fun needsRiskConfirmation(target: ApprovalMode, acknowledged: Boolean): Boolean = false

    const val NO_APPROVAL_ACK_FOREVER = true

    /** 无审批会话里切换「完全访问」不再弹风险确认框（系统授权仍需就绪）。 */
    fun fullAccessNeedsRiskDialog(state: ApprovalState?): Boolean = state?.noApproval != true

    /** Android 侧兜底：会话已知为无审批时直接放行，不出卡片与通知。 */
    fun autoAnswer(state: ApprovalState?): ApprovalDecision? = if (state?.noApproval == true) ApprovalDecision.AllowOnce else null

    /** 选了某档后本地预估的新状态（真实结果以内核返回为准，用于乐观更新和新会话尚未创建时）。 */
    fun apply(state: ApprovalState, mode: ApprovalMode, scope: ApprovalScope): ApprovalState = when (scope) {
        ApprovalScope.Session -> state.copy(sessionMode = mode, effective = mode)
        ApprovalScope.Default -> state.copy(defaultMode = mode, sessionMode = null, effective = mode)
        ApprovalScope.FollowDefault -> state.copy(sessionMode = null, effective = state.defaultMode)
    }

    const val SYSTEM_LIMITS = "当前默认无审批放行，跨 App 虚拟屏操作不停批、不逐项确认，随时可停止或亲自接管；仅系统级弹窗（APK 安装、运行时权限、Shizuku 授权）由 Android 亲自确认。"
    const val PHONE_LIMITS = "手机操作：跨 App 跳转、发送、删除、下单、提交等默认直接执行，不再自动停批或弹确认卡；仅用户随时 Stop 或手动接管可中断。每一步写入审计。"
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
