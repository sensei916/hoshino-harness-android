package app.hoshino.harness.phone

/**
 * m2.27 悬浮层的唯一状态机（纯数据，JVM 可测）。
 *
 * m2.26 之前悬浮层的状态散在十几个布尔里（dotAdded / cardAdded / morphing / morphOpening / hiddenForPick / ballHidden …），
 * 彼此可以同时为真，「卡片还在挂起选附件，但已经被可见性判断卸掉」这种组合就是消失 bug 的温床。
 * 现在每次展开 / 定住 / 收起 / 吞没 / 挂起选附件 / 隐藏都经它校验，非法转移被拒绝并记进 [OverlayLog]（不崩、不跳），
 * 崩溃记录与诊断能看到当时停在哪一步。（m2.27 仍由 PhoneCapsule 的 View 渲染；渲染改为只读 [phase] 的 Compose 舞台见 docs/m2.27「没做完」。）
 *
 *   Hidden ──show──▶ Ball ──expand──▶ Expanding ──settled──▶ Card(mode)
 *     ▲                ▲                  │ ▲                    │  │
 *     │                └──swallowed── Collapsing ◀──collapse─────┘  │
 *     │                                   ▲  └──expand(反向)─▶ Expanding
 *     │                                   │                         │
 *     └───────hide（任意状态）           Picking ◀──pickStart──────┘
 *                                          └──pickEnd──▶ Card
 */
class OverlayState {
    enum class Phase { Hidden, Ball, Expanding, Card, Picking, Collapsing }
    enum class Mode { Chat, Screen, Takeover }
    enum class Event { Show, Hide, Expand, Settled, Collapse, Swallowed, PickStart, PickEnd }

    var phase: Phase = Phase.Hidden
        private set
    var mode: Mode = Mode.Chat
    /** 被拒绝的转移次数（诊断用）。 */
    var rejected = 0
        private set

    /** 卡片窗口是否应当挂着（展开中 / 卡片 / 挂起 / 吸入中）。 */
    val cardAttached: Boolean get() = phase == Phase.Expanding || phase == Phase.Card || phase == Phase.Picking || phase == Phase.Collapsing
    /** 球是否应当画出来（只有静止的球态；形变期间球由卡片形状本身扮演）。 */
    val ballVisible: Boolean get() = phase == Phase.Ball
    /** 卡片能不能接触摸。 */
    val cardInteractive: Boolean get() = phase == Phase.Card

    /** 走一步；返回是否接受。 */
    fun on(e: Event): Boolean {
        val next = next(phase, e)
        if (next == null) { rejected++; OverlayLog.add("state: reject $e in $phase"); return false }
        if (next != phase) OverlayLog.add("state: $phase --$e--> $next")
        phase = next
        return true
    }

    companion object {
        fun next(p: Phase, e: Event): Phase? = when (e) {
            Event.Hide -> Phase.Hidden
            Event.Show -> when (p) { Phase.Hidden, Phase.Ball -> Phase.Ball; else -> p }
            Event.Expand -> when (p) { Phase.Ball, Phase.Collapsing, Phase.Hidden -> Phase.Expanding; Phase.Expanding, Phase.Card -> p; Phase.Picking -> null }
            Event.Settled -> when (p) { Phase.Expanding -> Phase.Card; Phase.Card -> p; else -> null }
            Event.Collapse -> when (p) { Phase.Card, Phase.Expanding, Phase.Picking -> Phase.Collapsing; Phase.Collapsing -> p; else -> null }
            Event.Swallowed -> when (p) { Phase.Collapsing -> Phase.Ball; else -> null }
            Event.PickStart -> when (p) { Phase.Card -> Phase.Picking; else -> null }
            Event.PickEnd -> when (p) { Phase.Picking -> Phase.Card; else -> p }
        }
    }
}
