package app.hoshino.harness.phone

import org.json.JSONArray
import org.json.JSONObject

/** Tree levels in AccessibilityReader are preorder. A change dirties its ancestors as well as the leaf. */
object DeltaTreeEngine {
    private const val OFFSET = -3750763034362895579L
    private const val PRIME = 1099511628211L
    private fun mix(seed: Long, part: Long) = (seed xor part) * PRIME
    fun hash(text: String): Long {
        var h = OFFSET
        for (b in text.toByteArray()) h = mix(h, b.toLong() and 255)
        return h
    }
    data class Digest(val root: Long, val nodes: Map<String, Long>)
    fun digest(screen: ScreenSnapshot): Digest {
        if (screen.secure) return Digest(0, emptyMap())
        val result = linkedMapOf<String, Long>()
        val stack = ArrayDeque<Pair<Int, Long>>()
        var total = hash(listOf(screen.packageName, screen.width, screen.height, screen.keyboardShown).joinToString("|"))
        for (e in screen.elements.asReversed()) {
            var h = hash(listOf(e.ref,e.role,if(e.password) "" else e.name,e.resourceId,e.bounds,e.enabled,
                e.focused,e.selected,e.checked,e.clickable,e.editable,e.scrollable).joinToString("\u001f"))
            while (stack.isNotEmpty() && stack.last().first > e.level) h = mix(h,stack.removeLast().second)
            stack.addLast(e.level to h)
            result[e.ref] = h
            total = mix(total,h)
        }
        return Digest(total,result)
    }
    data class Patch(val before: Long?, val after: Long, val dirty: List<String>, val gone: List<String>) {
        fun json(): JSONObject = JSONObject().put("base",before?.toULong()?.toString(16) ?: JSONObject.NULL)
            .put("hash",after.toULong().toString(16)).put("dirty",JSONArray(dirty)).put("gone",JSONArray(gone))
    }
    fun diff(previous: ScreenSnapshot?, current: ScreenSnapshot): Patch {
        val after = digest(current)
        val base = previous?.takeIf { !current.secure && !it.secure && it.packageName == current.packageName }?.let(::digest)
        return Patch(base?.root,after.root,
            after.nodes.filter { (ref,h) -> base?.nodes?.get(ref) != h }.keys.toList(),
            base?.nodes?.keys?.filterNot(after.nodes::containsKey).orEmpty())
    }
}
