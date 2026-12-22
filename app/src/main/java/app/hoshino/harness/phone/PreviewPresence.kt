package app.hoshino.harness.phone

/** Local UI proof, scoped to one live display instance and generation. Never populated by tools. */
internal class PreviewPresence {
    enum class State(val wire: String) {
        NOT_VISIBLE("not_visible"), WAITING_FRAME("waiting_frame"), READY("ready")
    }
    private data class View(val display: Any, val generation: Long, val ready: Boolean = false)
    private val views = mutableMapOf<Any, View>()

    @Synchronized fun mount(token: Any, display: Any, generation: Long) {
        views[token] = View(display, generation)
    }

    @Synchronized fun frame(token: Any, ready: Boolean): Boolean {
        val before = views[token] ?: return false
        views[token] = before.copy(ready = ready)
        return before.ready && !ready && state(before.display, before.generation) != State.READY
    }

    @Synchronized fun unmount(token: Any): Boolean {
        val before = views.remove(token) ?: return false
        return before.ready && state(before.display, before.generation) != State.READY
    }

    @Synchronized fun state(display: Any, generation: Long): State {
        val matching = views.values.filter { it.display === display && it.generation == generation }
        return when {
            matching.any { it.ready } -> State.READY
            matching.isNotEmpty() -> State.WAITING_FRAME
            else -> State.NOT_VISIBLE
        }
    }
}
