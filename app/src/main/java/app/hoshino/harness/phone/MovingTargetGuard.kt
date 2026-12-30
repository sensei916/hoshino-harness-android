package app.hoshino.harness.phone

/** Optional precondition for an explicitly requested moving target. The 291 runner still owns all input. */
internal class MovingTargetGuard(
    private val app: String,
    private val generation: String,
    previous: String?,
) {
    var last: String? = previous
        private set

    fun accepts(step: PhoneStep, target: UiElement?, screen: ScreenSnapshot?): Boolean {
        if (screen == null || screen.packageName != app || screen.overlayPackages.isNotEmpty() ||
            target == null || step.target != target.name || step.kind != StepKind.tap ||
            target.bounds.size != 4 || !target.enabled || screen.elements.singleOrNull { it.name == target.name } != target) return false
        val point = TapGeometry.point(step, target, screen.width, screen.height) ?: return false
        val position = "$generation/${point.first},${point.second}"
        val before = last
        if (before != null && before.substringBefore('/') != generation) return false
        if (step.retry != null) return before == position
        if (position == before) return false
        last = position
        return true
    }
}
