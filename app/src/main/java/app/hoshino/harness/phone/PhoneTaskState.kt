package app.hoshino.harness.phone

/** What the capsule, the chat picture-in-picture and notifications show about the running phone task. */
data class PhoneTaskState(
    val sessionId: String? = null,
    val status: Status = Status.Idle,
    val app: String? = null,
    /** The last three steps, with separate summaries for users and developers. */
    val recent: List<String> = emptyList(),
    /** Why the user is needed / why it stopped. */
    val reason: String? = null,
    /** m2.12: phone steps executed in this process (monotonic); the ball shows the delta since its task began. */
    val stepCount: Int = 0,
    val recentDebug: List<String> = emptyList(),
) {
    enum class Status { Idle, Working, NeedsUser, Approval, WaitingForUser, TakenOver,
        /** m2.10: the phone is locked or dark; the action waits and continues by itself after unlock ([LockGate]). */
        WaitingUnlock }

    fun stepsForDisplay(debug: Boolean): List<String> = if (debug) recentDebug else recent
}

/** Pure guard rules (AP7, RT14), unit-tested. */
object PhoneGuards {
    fun refuse(screenPackage: String?, ownPackage: String, allowSelf: Boolean, locked: Boolean, step: PhoneStep): String? = when {
        locked -> "locked: the phone is locked; actions wait until it is unlocked"
        !allowSelf && screenPackage == ownPackage && step.kind != StepKind.open_app && step.kind != StepKind.wait -> "own_app: Hoshino does not operate its own screens (allow it in 设置手机操作 if you really want this)"
        !allowSelf && step.kind == StepKind.open_app && step.app == ownPackage -> "own_app: Hoshino does not operate its own screens"
        else -> null
    }
}
