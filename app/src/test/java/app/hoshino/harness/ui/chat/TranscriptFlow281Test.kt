package app.hoshino.harness.ui.chat

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.hoshino.harness.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class TranscriptFlow281Test {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = SessionStore(object: UnavailableHarnessClient() {}, scope, coalesceMs = 60_000)
    private val sid = "fixture"
    private fun part(id: Int, closed: Boolean) {
        store.dispatch(HarnessEvent.TurnStarted(sid, "turn:$id", id + 10L))
        store.dispatch(HarnessEvent.UserMessage(sid, "u$id", "第 ${id} 轮", emptyList()))
        store.dispatch(HarnessEvent.AssistantDelta(sid, "a$id", "答复")); store.flushNow()
        if (closed) {
            store.dispatch(HarnessEvent.AssistantDone(sid, "a$id"))
            store.dispatch(HarnessEvent.TurnFinished(sid, "turn:$id", cancelled = false))
        }
    }
    @After fun cleanUp() = scope.cancel()

    @Test fun archivedRowsAreNeverRevisitedDuring180ActualStoreFrames() {
        repeat(240) { part(it, true) }
        part(240, false)
        val presenter = TurnPresenter()
        val index = TranscriptIndex()
        fun frame() = index.frame(presenter.present(store.state(sid).value, true))
        val initial = frame()
        val oldVisited = presenter.historyTurnsVisited
        val oldIndexed = index.historyRowsIndexed
        val firstSnapshot = store.state(sid).value.turns as TailSnapshot
        var legacyVisits = 0L; var legacyRowCopies = 0L
        repeat(180) {
            store.dispatch(HarnessEvent.AssistantDelta(sid, "a240", if (it % 2 == 0) "雪" else "🌊")); store.flushNow()
            val snapshot = store.state(sid).value
            val view = presenter.present(snapshot, true)
            val optimized = index.frame(view)
            // v280 paths, exercised against the exact same accepted snapshots, not a wall-clock guess.
            val before = flattenRowsReversed(view)
            legacyVisits += view.size - 1
            legacyRowCopies += before.size - view.last().rows.size
            assertEquals(before, optimized.rows)
            for (n in listOf(0, 3, 8, 24, 100)) assertEquals(turnJumps(before, n), optimized.jumps(n))
            assertSame(firstSnapshot.prefix, (snapshot.turns as TailSnapshot).prefix)
            assertSame(initial.rows.last(), optimized.rows.last())
        }
        assertEquals(43_200L, legacyVisits)
        assertEquals(86_400L, legacyRowCopies)
        assertEquals(0L, presenter.historyTurnsVisited - oldVisited)
        assertEquals(0L, index.historyRowsIndexed - oldIndexed)
        val oldAnswer = initial.rows.filterIsInstance<ChatRow.ItemRow>().first().item as ChatItem.Assistant
        assertEquals("答复", oldAnswer.markdown) // a held frame remains an immutable snapshot
        assertEquals("答复" + "雪🌊".repeat(90), store.state(sid).value.items.filterIsInstance<ChatItem.Assistant>().last().markdown)
        println("240 history turns × 180 deltas: historical turn visits $legacyVisits -> 0; historical row copies $legacyRowCopies -> 0")
    }

    @Test fun historicalChangesAndLateDeliveriesInvalidateOnlySafeCaches() {
        repeat(5) { part(it, true) }
        val p = TurnPresenter()
        val i = TranscriptIndex()
        fun add(s: SessionState): TranscriptIndex.Frame {
            val turns = p.present(s, true)
            val f = i.frame(turns)
            assertEquals(flattenRowsReversed(turns), f.rows)
            assertEquals(turnJumps(f.rows, 6), f.jumps(6))
            return f
        }
        val s = store.state(sid).value
        val base = add(s)
        store.dispatch(HarnessEvent.FileDelivered(sid, DeliveredFile("d", sid, "/w/n.txt", "n.txt", 3, turnId = "turn:1")))
        val delivered = add(store.state(sid).value)
        assertEquals("u1", delivered.rows.filterIsInstance<ChatRow.FilesRow>().single().turnKey)
        assertTrue(base.rows.none { it is ChatRow.FilesRow })
        val prior = store.state(sid).value
        val replacement = TurnItems("u2", listOf(ChatItem.User("u2","中间这轮已编辑", emptyList(),false)))
        val corrected = prior.copy(turns = prior.turns.mapIndexed { n,g -> if(n == 2) replacement else g })
        val frame = add(corrected)
        assertEquals("中间这轮已编辑", frame.rows.filterIsInstance<ChatRow.UserRow>().first { it.turnKey == "u2" }.item.text)
        assertTrue(frame.rows.none { it.key == "i:a2" })
        assertEquals(emptyList<ChatRow>(), add(SessionState()).rows)
    }

    @Test fun deferredRequestsIntersectBothPermissionDecisionsAndKeepOriginalModelAndEffort() {
        val supported = PermissionTier.entries.toSet()
        for (original in PermissionTier.entries) for (current in PermissionTier.entries) {
            val chosen = TurnOptions("local",original,ModelRef("original-room","model"),ReasoningEffort.High,true)
            val actual = checkNotNull(restrictForFollowup(chosen,current,supported))
            assertEquals(chosen.copy(tier=minOf(original,current)),actual)
            assertNull(restrictForFollowup(chosen,null,supported))
            assertNull(restrictForFollowup(chosen,current,emptySet()))
            assertEquals(PermissionTier.ReadOnly,restrictForFollowup(chosen,current,setOf(PermissionTier.ReadOnly))?.tier)
        }
    }

    @Test fun historyOrDuplicateCompletionCannotReplayAFollowupOrPickAnUnrelatedModel() {
        val picked = TurnOptions("chosen", PermissionTier.ReadOnly, ModelRef("local", "fixture"), ReasoningEffort.Medium, false)
        store.enqueue(sid, QueuedMessage("waiting:native", "offline outbox", emptyList()))
        store.enqueue(sid, QueuedMessage("user:first", "first", emptyList(), picked))
        store.enqueue(sid, QueuedMessage("user:second", "second", emptyList(), picked.copy(effort=ReasoningEffort.High)))
        val finish = HarnessEvent.TurnFinished(sid, "finished", false)
        assertNull(store.claimFollowup(finish.copy(replayed=true)))
        assertNull(store.claimFollowup(finish.copy(cancelled=true)))
        assertNull(store.claimFollowup(finish.copy(failure="network")))
        assertNull(store.claimFollowup(finish.copy(sessionId="other")))
        val first = checkNotNull(store.claimFollowup(finish))
        assertEquals("first", first.text); assertEquals(picked, first.turnOptions)
        assertNull(store.claimFollowup(finish)) // second observer/duplicate close
        assertEquals("second", store.claimFollowup(finish.copy(turnId="next"))?.text)
        assertEquals(listOf("waiting:native"),store.state(sid).value.queued.map { it.id })
    }

    @Test fun prefixSharingDoesNotChangeListEqualityHashOrRetainAChain() {
        var list: List<String> = emptyList()
        repeat(2500) { list = list.addingTail("t$it") }
        val final = list.replacingTail("finished")
        val plain = list.dropLast(1) + "finished"
        assertEquals(plain, final); assertEquals(final, plain)
        assertEquals(plain.hashCode(), final.hashCode())
        assertFalse(final.prefix is TailSnapshot)
        assertSame((list as TailSnapshot).prefix, final.prefix)
        assertNotEquals(list, final)
    }

    @Test fun draftAndLateAcknowledgementNeverCrossConversations() {
        val drafts = ConversationDrafts()
        val scratch = drafts.forSession(null)
        scratch.value = TextFieldValue("發送原稿", TextRange(2))
        val sent = scratch.revision
        drafts.promoteUnbound("one", scratch)
        val fresh = drafts.forSession(null)
        fresh.value = TextFieldValue("新任务的草稿")
        val two = drafts.forSession("two")
        two.value = TextFieldValue("别把这一句发去上一段")
        val first = drafts.forSession("one")
        assertSame(scratch, first)
        assertEquals(TextRange(2), first.value.selection)
        first.value = TextFieldValue("改")
        first.value = TextFieldValue("發送原稿") // identical text but independently retyped
        assertFalse(scratch.clearIfUnchanged(sent))
        assertEquals("發送原稿", first.value.text)
        assertTrue(first.clearIfUnchanged(first.revision))
        assertEquals("新任务的草稿", fresh.value.text)
        assertEquals("别把这一句发去上一段", two.value.text)
        drafts.forget("two")
        assertEquals("", drafts.forSession("two").value.text)
    }
}
