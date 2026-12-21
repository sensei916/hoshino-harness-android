package app.hoshino.harness.ui.chat

import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.core.TurnOptions

/** Delayed/resubmitted work can only keep or lose authority. A missing room is not a grant. */
internal fun restrictForFollowup(chosen: TurnOptions, current: PermissionTier?, supported: Set<PermissionTier>): TurnOptions? {
    if (current == null) return null
    val ordered = listOf(PermissionTier.ReadOnly, PermissionTier.WorkspaceWrite, PermissionTier.FullAccess)
    val ceiling = minOf(ordered.indexOf(current), ordered.indexOf(chosen.tier))
    val allowed = ordered.take(ceiling + 1).lastOrNull { it in supported } ?: return null
    return if (allowed == chosen.tier) chosen else chosen.copy(tier = allowed)
}
