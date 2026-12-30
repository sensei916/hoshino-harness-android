package app.hoshino.harness.phone

import kotlin.math.roundToInt

/** Tool coordinates describe the current full virtual display, independent of preview zoom and main-screen insets. */
internal object TapGeometry {
    fun pixel(value: Int, size: Int): Int =
        ((value.coerceIn(0, 999).toLong() * (size - 1).coerceAtLeast(0) + 499) / 999).toInt()

    /** Round outwards for the semantic tree, keep the exact rectangle for hit testing. */
    fun bounds(rect: PxRect, width: Int, height: Int): List<Int> {
        fun edge(v: Int, size: Int, end: Boolean) =
            ((v.toLong() * 999 + if (end) size - 1 else 0) / size.coerceAtLeast(1)).toInt().coerceIn(0, 999)
        return listOf(edge(rect.x, width, false), edge(rect.y, height, false),
            edge(rect.x + rect.w, width, true), edge(rect.y + rect.h, height, true))
    }

    private fun rect(e: UiElement, w: Int, h: Int): PxRect? {
        e.pixels?.let { return it }
        val b = e.bounds
        if (b.size != 4 || b[0] >= b[2] || b[1] >= b[3]) return null
        val x = pixel(b[0], w)
        val y = pixel(b[1], h)
        return PxRect(x, y, pixel(b[2], w) - x + 1, pixel(b[3], h) - y + 1)
    }

    fun isPoint(step: PhoneStep) = step.ref == null && step.target == null && step.resourceId == null &&
        step.x != null && step.y != null

    /** An explicit point inside a container stays there. Only a nearby small-button miss snaps to its centre. */
    fun point(step: PhoneStep, target: UiElement?, w: Int, h: Int): Pair<Int, Int>? {
        if (w <= 0 || h <= 0) return null
        if (isPoint(step)) {
            val x = pixel(step.x!!, w)
            val y = pixel(step.y!!, h)
            val r = target?.let { rect(it, w, h) }
            if (r == null || r.contains(x, y) || step.kind !in taps) return x to y
        }
        return target?.let { center(it, w, h) }
    }

    fun center(target: UiElement, w: Int, h: Int): Pair<Int, Int>? {
        if (w <= 0 || h <= 0) return null
        target.pixels?.let {
            return (it.x + it.w / 2).coerceIn(0, w - 1) to (it.y + it.h / 2).coerceIn(0, h - 1)
        }
        if (target.px != 0 || target.py != 0)
            return target.px.coerceIn(0, w - 1) to target.py.coerceIn(0, h - 1)
        if (target.bounds.size != 4) return null
        return pixel(target.cx, w) to pixel(target.cy, h)
    }

    private val taps = setOf(StepKind.tap, StepKind.long_press)

    private fun PxRect.contains(px: Int, py: Int) = px in x until x + w && py in y until y + h

    /** Front windows come first. A direct hit beats every neighbour, except a container around the small control. */
    fun hit(step: PhoneStep, screen: ScreenSnapshot): UiElement? {
        val x = pixel(step.x ?: return null, screen.width)
        val y = pixel(step.y ?: return null, screen.height)
        val dp = screen.density.coerceIn(0.5f, maxOf(0.5f, minOf(screen.width, screen.height) / 320f))
        val minSide = (48 * dp).roundToInt()
        val limit = (10 * dp).roundToInt()
        var direct: UiElement? = null
        var area = Long.MAX_VALUE
        var near: UiElement? = null
        var best = Int.MAX_VALUE
        var tied = false
        var window: Int? = null
        var blocked = false
        for (e in screen.elements) {
            if (!e.clickable && !e.editable && !(e.longClickable && step.kind in taps)) continue
            val r = rect(e, screen.width, screen.height) ?: continue
            if (r.w <= 0 || r.h <= 0 || window != null && e.windowId != window) continue
            if (r.contains(x, y)) {
                window = e.windowId
                if (!e.enabled) {
                    blocked = true
                    continue
                }
                val a = r.w.toLong() * r.h
                if (a < area || a == area && e.level > (direct?.level ?: -1)) {
                    direct = e
                    area = a
                }
                continue
            }
            if (step.kind !in taps || !e.enabled || e.editable || e.ocr || maxOf(r.w, r.h) > minSide) continue
            val dx = maxOf(0, r.x - x, x - (r.x + r.w - 1))
            val dy = maxOf(0, r.y - y, y - (r.y + r.h - 1))
            if (dx > minOf(limit, (minSide - r.w + 1) / 2) || dy > minOf(limit, (minSide - r.h + 1) / 2)) continue
            val distance = dx * dx + dy * dy
            if (distance < best) {
                near = e
                best = distance
                tied = false
            } else if (distance == best) tied = true
        }
        if (near == null || blocked || tied || window != null && near.windowId != window) return direct
        return if (direct == null || !direct.editable && ScreenCompressor.inside(near, direct)) near else direct
    }
}
