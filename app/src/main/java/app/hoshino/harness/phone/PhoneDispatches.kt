package app.hoshino.harness.phone

/** One ticket spans manual takeover, lock waits (including bridge retries), mutex queues and input. */
internal class PhoneDispatches {
    class Ticket(val session: String, val id: String, private val hand: Long) {
        val cancelled = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
        var reason: String?
            get() = cancelled.value
            set(value) { cancelled.value = value }
        @Volatile var valid:(()->Boolean)?=null
        fun stopped(manual: ManualTakeover): String? = reason ?: when {
            valid?.invoke()==false -> "stopped"
            !manual.aiMayAct || manual.generation != hand -> "user_takeover"
            else -> null
        }
    }

    private val active = mutableMapOf<Pair<String, String>, Ticket>()
    private val retired = linkedSetOf<Pair<String, String>>()
    private val waiting = linkedSetOf<Pair<String, String>>()

    @Synchronized fun begin(session: String, id: String, manual: ManualTakeover): Ticket {
        val key = session to id
        waiting.remove(key)
        return active.getOrPut(key) {
            Ticket(session, id, manual.generation).also { if (key in retired) it.reason = "stopped" }
        }
    }

    // A crashed bridge may never request the next unlock slice. Keep only a bounded retry history.
    @Synchronized fun pause(ticket: Ticket) {
        if (ticket.reason != null) return finish(ticket)
        ticket.valid=null
        waiting.add(ticket.session to ticket.id)
        if (waiting.size > 512) active[waiting.first()]?.let { finish(it) }
    }

    @Synchronized fun finish(ticket: Ticket) {
        val key = ticket.session to ticket.id
        waiting.remove(key)
        active.remove(key, ticket)
        retire(key)
    }

    private fun retire(key: Pair<String, String>) {
        retired.add(key)
        if (retired.size > 512) retired.remove(retired.first())
    }

    @Synchronized fun stopAll(why:String) {
        active.keys.map { it.first }.distinct().forEach { stop(it,why) }
    }

    @Synchronized fun stop(session: String, why: String, id: String? = null): Boolean {
        if (id != null) retire(session to id) // cancellation can reach Android before the input request
        var matched = false
        for (ticket in active.values) if (ticket.session == session && (id == null || ticket.id == id)) {
            ticket.reason = "stopped: $why"
            matched = true
        }
        waiting.filter { it.first == session && (id == null || it.second == id) }
            .forEach { key -> active[key]?.let { finish(it) } }
        return matched
    }
}
