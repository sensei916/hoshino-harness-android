package app.hoshino.harness.phone

import app.hoshino.harness.phone.StepRunner.Companion.Resolved

internal object StepTargetResolver {
    /** Finds the element a step acts on. Text targets prefer exact, then contained, then clickable; ambiguity fails. */
    fun resolve(step: PhoneStep, s: ScreenSnapshot): Resolved {
        step.ref?.let { r ->
            return s.byRef(r)?.let { Resolved.Ok(it) } ?: Resolved.Fail("$r is not on the current screen; read the screen again")
        }
        step.resourceId?.let { id ->
            val matches = s.elements.filter { it.exactResourceId == id && it.enabled }
            val target = matches.singleOrNull() ?: return Resolved.Fail("Resource $id is missing or ambiguous")
            return Resolved.Ok(target)
        }
        step.target?.let { t ->
            val n = t.filterNot(Char::isWhitespace).lowercase()
            fun key(e: UiElement) = e.name.filterNot(Char::isWhitespace).lowercase()
            val exact = s.elements.filter { key(it) == n }
            val pool = exact.ifEmpty { s.elements.filter { key(it).contains(n) && n.isNotEmpty() } }
            if (pool.isEmpty()) return Resolved.Fail("no element shows \"$t\"")
            val enabled = pool.filter { it.enabled }.ifEmpty { pool }
            val preferred = enabled.filter { it.clickable || it.editable || it.longClickable }.ifEmpty { enabled }
            val distinct = preferred.distinctBy { "${it.cx / 20},${it.cy / 20}" }
            if (distinct.size > 1 && exact.size != 1) return Resolved.Fail("\"$t\" matches ${distinct.size} elements: " + distinct.take(5).joinToString { "${it.ref} \"${it.name.take(20)}\"" })
            return Resolved.Ok(distinct.first())
        }
        if (step.x != null && step.y != null && step.kind != StepKind.swipe) {
            return Resolved.Ok(TapGeometry.hit(step, s))
        }
        return Resolved.Ok(null)
    }
}
