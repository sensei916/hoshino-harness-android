package app.hoshino.harness.phone

/** Decisions are driven by real display signals. A quiet but unchanged frame is not proof of success. */
object AdaptiveChangeWait {
    private val loading = Regex("(?i)loading|progressbar|skeleton|加载中|正在载入|请稍候|正在刷新")

    fun busy(screen: ScreenSnapshot?): Boolean =
        screen?.elements?.any { loading.containsMatchIn(it.role) || !it.password && loading.containsMatchIn(it.name) } == true

    fun quietMs(events: Long): Long = when {
        events < 3 -> 75L
        events < 9 -> 85L
        else -> 95L
    }

    suspend fun awaitStableChange(
        now: () -> Long,
        sleep: suspend (Long) -> Unit,
        frame: () -> IntArray?,
        quietForMs: () -> Long,
        treeChanged: () -> Boolean,
        beforeFrame: IntArray?,
        capMs: Long,
        eventsSinceAction: () -> Long,
        noEventCapMs: Long,
        loading: () -> Boolean = { false },
    ): ChangeWait.Result {
        val start = now()
        val cap = capMs.coerceIn(0, ChangeWait.CAP_MS)
        var previous = beforeFrame
        while (true) {
            val events = eventsSinceAction()
            val quiet = quietMs(events)
            val elapsed = now() - start
            val left = cap - elapsed
            if (left > 0) sleep(minOf(left, (quiet - quietForMs()).coerceIn(8, 32)))
            val current = frame()
            val changed = FrameMath.differs(beforeFrame, current)
            val still = if (previous == null || current == null) previous == null && current == null
                else !FrameMath.differs(previous, current)
            val count = eventsSinceAction()
            val settled = quietForMs() >= quietMs(count)
            val time = now() - start
            val tree = treeChanged()
            val pending = loading()
            val changedAndQuiet = settled && (tree || changed && still)
            val silent = count == 0L && !changed && !tree && still
            if (time >= cap || !pending && (changedAndQuiet || silent && time >= noEventCapMs)) {
                return ChangeWait.Result(tree || changed, tree, changed, settled && (tree || still) && !pending, time)
            }
            previous = current
            // Avoid a high frequency spin on delayed navigation or a loading skeleton.
            if (settled && (pending || silent)) sleep(minOf(55L, (cap - time).coerceAtLeast(0)))
        }
    }
}
