package app.hoshino.harness.phone

import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import app.hoshino.harness.phone.PhoneTrace.Phase
import app.hoshino.harness.phone.PhoneLane.GuardedPort
import app.hoshino.harness.phone.PhoneController.Companion.GRANT_MS
import app.hoshino.harness.phone.PhoneController.Companion.WAKE_MS

internal suspend fun PhoneLane.steps(sessionId: String, body: JSONObject, ticket: PhoneDispatches.Ticket): JSONObject {
    trace.mark(Phase.START)
    val callStart = SystemClock.elapsedRealtime()
    val steps = if(body.has("program"))MacroVm.decode(body.getString("program")) else PhoneStep.parseAll(body.getJSONArray("steps"))
    requireReady()
    awaitUnlock(sessionId, callStart, requireNotNull(ticket))?.let { return it }
    return lock.withLock { runSteps(sessionId, body, routeSteps(body,steps), callStart, ticket) }
}

internal suspend fun PhoneLane.runSteps(sessionId: String, body: JSONObject, steps: List<PhoneStep>, callStart: Long, ticket: PhoneDispatches.Ticket): JSONObject {
    val shell = requireReady()
    val s = screenFor(shell)
    claim(sessionId)
    touchIdle()
    val wake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hoshino:phone-task")
    wake.acquire(WAKE_MS)
    _state.update { it.copy(sessionId = sessionId, status = PhoneTaskState.Status.Working, reason = null) }
    return try {
        val before = s.last
        val enforceGates = body.optBoolean("enforce_gates", false)
        val noApproval = if (!enforceGates || body.optBoolean("no_approval", false)) {
            NoApprovalBypass { why, pkg -> consent.audit("no-approval pass reason=$why pkg=${pkg ?: "?"}") }
        } else null
        val port = GuardedPort(s, sessionId, callStart, ticket)
        if (body.has("moving_app")) {
            val d = _display.value
            port.moving = MovingTargetGuard(body.getString("moving_app"),
                "${d?.displayId}:${d?.generation}:${manual.generation}", body.optString("moving_previous").ifBlank { null })
        }
        val runner = StepRunner(
            port,
            { fp -> consumeGrant(sessionId, fp) },
            noApproval = noApproval,
            stopRequested = port::stopped,
            enforceGates = enforceGates,
            macro = body.has("program"),
        )
        val r = runner.run(steps, body.optString("app_label").takeIf { it.isNotBlank() })
        for (x in r.results) x.timing?.let { t ->
            val kind = steps[x.index].kind.name
            telemetry.record(kind, x.ok, t)
            consent.audit(t.auditLine(kind, x.ok))
        }
        val after = r.screen
        val effect = ActionEffects.of(r.initialScreen ?: before, after, r.frameChanged)
        val unchanged = effect.effect == Effect.no_effect
        if (r.results.isNotEmpty()) screenMisses = if (unchanged) (screenMisses + 1).coerceAtMost(8) else 0
        val prev = shown[sessionId]
        after?.let { shown[sessionId] = it }
        val out = JSONObject().put("ok", r.completed).put("completed", r.completed)
            .put("results", JSONArray(r.results.map { x -> JSONObject().put("index", x.index).put("step", x.step).put("ok", x.ok).put("detail", x.detail ?: JSONObject.NULL).put("waited_ms", x.waitedMs).put("met", x.met ?: JSONObject.NULL).apply { x.timing?.let { put("ms", it.json()) }; x.change?.let { put("changed", it.changed); if (it.frameChanged && !it.treeChanged) put("frame_only", true) }; x.openedInMs?.let { put("opened_in_ms", it) } } }))
            .put("effect", effect.effect.name).put("tree_blind", effect.treeBlind)
        effect.limitReached?.let { out.put("limit_reached", it) }
        port.moving?.last?.let { out.put("moving_last", it) }
        r.stoppedAt?.let { out.put("stopped_at", it).put("reason", r.reason ?: "") }
        r.pending?.let { p ->
            out.put("pending", JSONObject().put("index", p.index).put("step", p.step).put("action", p.action.name).put("matched", p.matched).put("fingerprint", p.fingerprint).put("app", p.packageName ?: JSONObject.NULL))
            _state.update { it.copy(status = PhoneTaskState.Status.Approval, reason = "${p.action.name}: ${p.matched}") }
        }
        r.chooser?.let { c -> out.put("chooser", JSONObject().put("title", c.title).put("options", JSONArray(c.options.map { o -> JSONObject().put("ref", o.ref).put("label", o.label).put("clone", o.clone ?: JSONObject.NULL) }))) }
        r.needsUser?.let { n ->
            out.put("needs_user", JSONObject().put("reason", n.reason))
        }
        if (after != null) out.put("app", after.packageName ?: JSONObject.NULL).put("screen", ScreenDiff.render(prev, after)).put("secure", after.secure).put("observation_id", after.snapshotId)
        val expect = steps.lastOrNull()?.expect
        if (expect != null && after != null && !after.secure) {
            val matched = !expect.app.isNullOrBlank() && expect.app == after.packageName
            val checked = r.completed && (expect.text != null || expect.gone != null) && StepRunner.conditionsMet(expect, after)
            val audit = consent.appendAudit("delivery package=$matched postcondition=$checked steps=${r.results.size}")
            out.put("delivery", JSONObject().put("package", matched).put("state", checked).put("audit", audit))
        }
        attachAppNotes(sessionId, after?.packageName, out)
        out.put("total_ms", SystemClock.elapsedRealtime() - callStart)
        if(body.has("program"))out.put("macro_steps",r.results.size).put("model_calls_in_vm",0)
        if (r.pending == null) _state.update {
            if (it.status == PhoneTaskState.Status.TakenOver) it else it.copy(status = PhoneTaskState.Status.Idle)
        }
        trace.mark(Phase.RESULT)
        out
    } catch (e: Exception) {
        _state.update { it.copy(status = PhoneTaskState.Status.Idle, reason = e.message) }
        throw e
    } finally {
        if (wake.isHeld) wake.release()
    }
}

/**
 * WP-4 composite reads. query/extract read the current screen once; find/collect scroll on the phone (each scroll goes
 * through [GuardedPort]) until done and come back once.
 */
internal suspend fun PhoneLane.read(sessionId: String, action: String, body: JSONObject, ticket: PhoneDispatches.Ticket? = null): JSONObject {
    val query = if (action == "query") ElementQuery.parse(body) else null
    val extract = if (action == "extract") ExtractParams.parse(body) else null
    val find = if (action == "find") FindParams.parse(body) else null
    val collect = if (action == "collect") CollectParams.parse(body) else null
    val scrolling = find != null || collect != null
    val callStart = SystemClock.elapsedRealtime()
    if (scrolling) {
        requireReady()
        awaitUnlock(sessionId, callStart, requireNotNull(ticket))?.let { return it }
    }
    return lock.withLock {
        val shell = requireReady()
        val s = screenFor(shell)
        claim(sessionId)
        touchIdle()
        val wake = if (scrolling) context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hoshino:phone-read").also { it.acquire(WAKE_MS) } else null
        if (scrolling) _state.update { it.copy(sessionId = sessionId, status = PhoneTaskState.Status.Working, reason = null) }
        try {
            val reader = ScreenReader(GuardedPort(s, sessionId, callStart, ticket)) { ticket?.stopped(manual) }
            val out = JSONObject().put("ok", true)
            val last: ScreenSnapshot = when {
                query != null -> s.read().also { snap ->
                    val (ms, total) = ScreenQueries.query(snap, query)
                    out.put("total", total).put("shown", ms.size).put("screen", ScreenQueries.renderMatches(ms).ifEmpty { "no match" })
                }
                extract != null -> s.read().also { snap -> out.put("mode", extract.mode.name).put("screen", ScreenQueries.extract(snap, extract).ifEmpty { "(empty)" }) }
                find != null -> reader.find(find).let { r ->
                    out.put("ok", r.matches.isNotEmpty()).put("found", r.matches.isNotEmpty()).put("total", r.total).put("scrolls", r.scrolls).put("stop", r.stop)
                    r.detail?.let { out.put("detail", it) }
                    if (r.matches.isNotEmpty()) out.put("screen", ScreenQueries.renderMatches(r.matches))
                    r.screen
                }
                else -> reader.collect(collect!!).let { r ->
                    out.put("items", r.rows.size).put("screens", r.screens).put("scrolls", r.scrolls).put("stop", r.stop)
                    r.detail?.let { out.put("detail", it) }
                    if (r.cursorLost) out.put("cursor_lost", true)
                    r.cursor?.let { out.put("cursor", it.encode()) }
                    out.put("screen", r.rows.indices.joinToString("\n") { i -> r.keys[i] + " " + r.rows[i].text }.ifEmpty { "(no rows)" })
                    r.screen
                }
            }
            out.put("app", last.packageName ?: JSONObject.NULL).put("observation_id", last.snapshotId)
            if (last.secure) out.put("secure", true).put("hint", "secure screen: use phone_handoff")
            SystemScreens.needsUser(last)?.let { n -> out.put("needs_user", JSONObject().put("reason", n.reason)) }
            shown[sessionId] = last
            _state.update { it.copy(sessionId = sessionId, app = last.packageName) }
            out
        } finally {
            if (scrolling) _state.update { if (it.status == PhoneTaskState.Status.Working) it.copy(status = PhoneTaskState.Status.Idle) else it }
            if (wake?.isHeld == true) wake.release()
        }
    }
}

/** Called by the plugin after the kernel's approval policy approved one pending irreversible step. */
internal fun PhoneLane.grant(sessionId: String, fingerprint: String): JSONObject {
    require(fingerprint.matches(Regex("[0-9a-f]{32}"))) { "bad fingerprint" }
    grants["$sessionId:$fingerprint"] = SystemClock.elapsedRealtime() + GRANT_MS
    _state.update { if (it.status == PhoneTaskState.Status.Approval) it.copy(status = PhoneTaskState.Status.Working, reason = null) else it }
    return JSONObject().put("ok", true).put("expires_in_ms", GRANT_MS)
}

/** One-shot: the grant is removed whether or not it is still valid. */
private fun PhoneLane.consumeGrant(sessionId: String, fp: String): Boolean {
    val until = grants.remove("$sessionId:$fp") ?: return false
    return SystemClock.elapsedRealtime() <= until
}

internal fun PhoneLane.listApps(query: String): JSONObject {
    val apps = PhoneApps.list(context).filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }.take(300)
    return JSONObject().put("ok", true).put("apps", JSONArray(apps.map { JSONObject().put("label", it.label).put("package", it.packageName) }))
}
