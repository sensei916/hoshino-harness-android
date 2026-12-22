package app.hoshino.harness.phone

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Local-only proof. No tool argument can open a turn or answer a review. */
internal class ControlArbiter(private val now: () -> Long) {
    data class Turn(val session: String, val number: Long)
    class Lease(val turn: Turn, val display: Int, val generation: Long, val pkg: String, val expires: Long, val window: Int, val service: Any?, val helper: Any?)
    class Review(val lease: Lease, val summary: String, val delayMs: Long) {
        internal val answer = CompletableDeferred<Boolean>()
        internal var shownAt: Long? = null
    }

    private var turn: Turn? = null
    private var lastStarted: Turn? = null
    private var lease: Lease? = null
    private var inFlight = false
    private val pending = MutableStateFlow<Review?>(null)
    val review = pending.asStateFlow()

    @Synchronized fun start(t: Turn) {
        if (lastStarted == t) return
        lastStarted = t
        close()
        turn = t
    }

    @Synchronized fun close(session: String? = null) {
        if (session != null && turn?.session != session) return
        turn = null
        lease = null
        pending.value?.answer?.complete(false)
        pending.value = null
    }

    @Synchronized fun open(t: Turn, display: Int, generation: Long, pkg: String, window: Int = 0, service: Any? = null, helper: Any? = null): Lease? {
        if (turn != t || display <= 0 || pkg.isBlank() || inFlight) return null
        lease?.let { return it.takeIf { valid(it) && it.pkg == pkg && it.display == display && it.generation == generation && it.window == window && it.service === service && it.helper === helper } }
        return Lease(t, display, generation, pkg, now() + 60_000, window, service, helper).also { lease = it }
    }

    @Synchronized fun valid(l: Lease) = lease === l && l.turn == turn && now() < l.expires
    @Synchronized fun displayed(r: Review) {
        if (pending.value === r && r.shownAt == null) r.shownAt = now()
    }
    @Synchronized fun answer(r: Review, allow: Boolean): Boolean {
        if (pending.value !== r || !valid(r.lease)) return false
        if (allow && now() - (r.shownAt ?: return false) < r.delayMs) return false
        if (!allow) { close(); return true }
        return r.answer.complete(true)
    }

    suspend fun ask(l: Lease, summary: String, writing: Boolean): Boolean {
        val r = Review(l, summary, if (writing) 3_000 else 0)
        synchronized(this) {
            if (!valid(l) || pending.value != null) return false
            pending.value = r
        }
        try {
            return withTimeoutOrNull(minOf(30_000L, l.expires - now())) { r.answer.await() } == true && valid(l)
        } finally {
            synchronized(this) { if (pending.value === r) pending.value = null }
        }
    }

    /** Linearization point. Never hold the stop lock during a Binder call. */
    fun dispatch(l: Lease, input: () -> Boolean): Boolean {
        synchronized(this) {
            if (!valid(l) || inFlight || pending.value != null) return false
            inFlight = true
        }
        return try { input() } finally { synchronized(this) { inFlight = false } }
    }

    @Synchronized fun busy() = inFlight
}

internal object PlanGuard {
    fun safe(s: ScreenSnapshot, pkg: String) = s.packageName == pkg && !s.secure &&
        s.overlayPackages.isEmpty() && s.elements.none { it.password } &&
        SystemScreens.chooser(s) == null && SystemScreens.needsUser(s) == null

    fun same(a: ScreenSnapshot, b: ScreenSnapshot) =
        a.packageName == b.packageName && a.hash == b.hash && a.width == b.width &&
            a.height == b.height && a.elements == b.elements && a.keyboardShown == b.keyboardShown

    fun exact(step: PhoneStep, s: ScreenSnapshot): UiElement? {
        if (step.x != null || step.y != null || step.enter || step.cold ||
            listOfNotNull(step.target, step.ref, step.resourceId).size != 1) return null
        val t = s.elements.singleOrNull {
            when {
                step.ref != null -> it.ref == step.ref
                step.resourceId != null -> it.exactResourceId == step.resourceId
                else -> it.name == step.target
            }
        } ?: return null
        if (t.ocr || !t.enabled || t.password || t.bounds.size != 4) return null
        return t.takeIf {
            when (step.kind) {
                StepKind.tap -> it.clickable && it.name.isNotBlank()
                StepKind.type, StepKind.clear -> it.editable && it.focused
                StepKind.scroll -> it.scrollable && step.direction in setOf("up","down")
                else -> false
            }
        }
    }

    // Future targets are human-readable exact labels. A successful previous
    // transition must reveal that label uniquely before we may resolve it.
    fun legal(steps: List<PhoneStep>, pkg: String): Boolean =
        steps.size in 1..PhoneStep.MAX_STEPS && steps.withIndex().all { (i, step) ->
            val next = steps.getOrNull(i + 1)
            val label = step.target
            val expect = step.expect
            (expect?.app == null || expect.app == pkg) &&
                (next == null || (next.target != null && expect?.text == next.target && expect?.quiet == false)) &&
                (steps.size == 1 || (step.kind == StepKind.tap && !label.isNullOrBlank() &&
                    label.length <= 64 && label.none { it.isISOControl() || Character.getType(it) == 16 } &&
                    step.ref == null && step.resourceId == null && step.x == null && step.y == null))
        }
}

/** No strings from tools, apps or sessions are retained in the trace. */
internal class PhoneTrace(private val now: () -> Long) {
    enum class Phase { START, TREE, APPROVED, DISPATCH, ACCEPTED, RESULT, STOP, DRAINED }
    data class Mark(val batch: Long, val phase: Phase, val ns: Long)
    private var seq = 0L
    private val ring = ArrayDeque<Mark>()
    @Synchronized fun mark(phase: Phase) {
        if (phase == Phase.START) seq++
        if (ring.size == 256) ring.removeFirst()
        ring.addLast(Mark(seq, phase, now()))
    }
    @Synchronized fun snapshot() = ring.toList()
}
