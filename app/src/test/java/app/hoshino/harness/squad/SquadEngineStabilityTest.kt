package app.hoshino.harness.squad

import app.hoshino.harness.core.ConnectionState
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.SquadTurnReceipt
import dev.hoshino.bridge.KernelRpcException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk=[36])
class SquadEngineStabilityTest {
    @get:Rule val folder = TemporaryFolder()
    internal val a = RoomMember(Seat("a","计划","plan"),ModelRef("a-provider","shared-model"),ReasoningEffort.Off)
    internal val b = RoomMember(Seat("b","前端","frontend"),ModelRef("b-provider","shared-model"),ReasoningEffort.High)
    internal val c = RoomMember(Seat("c","后端","backend"),ModelRef("c-provider","shared-model"),ReasoningEffort.Max)
    internal val d = RoomMember(Seat("d","复核","qa"),ModelRef("d-provider","shared-model"),ReasoningEffort.High)
    internal val seats = listOf(a,b,c,d)

    internal data class Input(val session: String, val turn: String, val model: ModelRef, val effort: ReasoningEffort, val body: String)
    internal class Fixture(
        val run: suspend Fixture.(Input) -> Unit = { succeed(it) },
    ) : SquadTransport {
        override val connectionState = MutableStateFlow(ConnectionState.Connected)
        override val connected get() = connectionState.value == ConnectionState.Connected
        override val events = MutableSharedFlow<HarnessEvent>(extraBufferCapacity = 64)
        @Volatile var disabled: Set<String> = emptySet()
        @Volatile var brokenEfforts: Set<String> = emptySet()
        @Volatile var brokenOpen: Set<String> = emptySet()
        val opened = CopyOnWriteArrayList<String>()
        private val next = AtomicInteger()
        val requests = CopyOnWriteArrayList<Input>()
        val stops = CopyOnWriteArrayList<String>()
        val receipts = java.util.concurrent.ConcurrentHashMap<Pair<String,String>, SquadTurnReceipt>()
        val receiptChecks = kotlinx.coroutines.channels.Channel<Pair<String,String>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val steers = CopyOnWriteArrayList<String>()
        val lastExpiredSessions = mutableSetOf<String>()
        val ready = MutableStateFlow<List<Input>>(emptyList())
        override fun effortChoices(model: ModelRef): List<String> {
            if (model.providerId in brokenEfforts) throw IllegalStateException("fixture raw metadata")
            return listOf("off","low","medium","high")
        }
        override fun available(model: ModelRef) = model.providerId !in disabled
        override suspend fun open(title: String): String {
            if(title in brokenOpen) throw SquadDispatchException(SquadDispatchStep.OpenSession,
                "本机没有建立成员会话。")
            val id="s-${next.incrementAndGet()}"
            opened += id
            return id
        }
        override suspend fun send(id: String, body: String, model: ModelRef, effort: SquadEffortDecision) {
            val input=Input(id,"turn-${next.incrementAndGet()}",model,effort.localLevel,body)
            requests += input
            if (synchronized(lastExpiredSessions) { id in lastExpiredSessions })
                throw KernelRpcException("session/not-found","fixture private message")
            run(input)
        }
        suspend fun start(i: Input) {
            events.emit(HarnessEvent.TurnStarted(i.session,i.turn))
            ready.update { it+i }
        }
        suspend fun finish(i: Input, failed: String? = null, reconnected: Boolean = false, cancelled: Boolean = false) {
            events.emit(HarnessEvent.TurnFinished(i.session,i.turn,cancelled,failure=failed,replayed=reconnected))
        }
        suspend fun succeed(i: Input) {
            start(i)
            events.emit(HarnessEvent.AssistantDelta(i.session,"${i.turn}:result","完成 ${i.model.providerId}"))
            finish(i)
        }
        override suspend fun steer(id: String, body: String) { steers+=id }
        override suspend fun stop(id: String) { stops+=id }
        override suspend fun recover(id: String, observedTurn: String): SquadTurnReceipt? {
            val receipt=receipts[id to observedTurn]
            receiptChecks.trySend(id to observedTurn)
            return receipt
        }
        override fun safeError(t: Throwable) = "RAW_PROVIDER_CREDENTIAL_CANARY"
    }

    internal suspend fun settled(engine: SquadEngine): SquadRoom = withTimeout(5000) {
        engine.rooms.first { rooms -> rooms.single().lines.lastOrNull()?.let {
            it.note && (it.body.startsWith("讨论已结束") || it.body.startsWith("本次完成"))
        }==true }.single()
    }

    internal fun view(engine: SquadEngine) = engine.rooms.value.single().let { room ->
        presentSquadRoom(room, engine.streaming.value[room.id].orEmpty()) { it.modelId }
    }

    @Test fun oneDisabledMemberDoesNotPreventOtherExplicitMentionsAndNeverRoutesElsewhere() = scenarioOneDisabledMemberDoesNotPreventOtherExplicitMentionsAndNeverRoutesElsewhere()

    @Test fun localConversationSetupFailureLeavesSiblingAndHealthyLaterVoiceIntact() = scenarioLocalConversationSetupFailureLeavesSiblingAndHealthyLaterVoiceIntact()

    @Test fun failureTerminalIsNotTreatedAsSuccessEvenWithPublicPartialAndOtherBranchKeepsAnswering() = scenarioFailureTerminalIsNotTreatedAsSuccessEvenWithPublicPartialAndOtherBranchKeepsAnswering()

    @Test fun missingStartIsReportedAsLocalEventsEvenAfterOtherMemberAlreadySucceeded() = scenarioMissingStartIsReportedAsLocalEventsEvenAfterOtherMemberAlreadySucceeded()

    @Test fun routeToExpiredSessionNeverRetriesButAFutureExplicitSendCanCreateFreshSession() = scenarioRouteToExpiredSessionNeverRetriesButAFutureExplicitSendCanCreateFreshSession()

    @Test fun reconnectSnapshotCanSettleOnlyExactTurnAndCancellationDoesNotSteerOrReplay() = scenarioReconnectSnapshotCanSettleOnlyExactTurnAndCancellationDoesNotSteerOrReplay()

    @Test fun realLocalDisconnectIsNotAnUpstreamErrorAndReconnectDoesNotResend() = scenarioRealLocalDisconnectIsNotAnUpstreamErrorAndReconnectDoesNotResend()

    @Test fun activeStreamIsNotLimitedToOneSilenceWindowAndRecoversOnlyExactObservedTurn() = scenarioActiveStreamIsNotLimitedToOneSilenceWindowAndRecoversOnlyExactObservedTurn()

    @Test fun oneConfirmedOpeningThenTwoConcurrentDistinctResponses() = scenarioOneConfirmedOpeningThenTwoConcurrentDistinctResponses()

    @Test fun failedOpeningCannotLeakHalfAnswerOrRetryOrSilenceOtherMembers() = scenarioFailedOpeningCannotLeakHalfAnswerOrRetryOrSilenceOtherMembers()

    @Test fun pausedOpeningNeverDispatchesFollowersAfterLateCompletion() = scenarioPausedOpeningNeverDispatchesFollowersAfterLateCompletion()

    @Test fun slowOpeningReleasesLaneAndSecondPassRespondsWithoutWaitingOrReplaying() = scenarioSlowOpeningReleasesLaneAndSecondPassRespondsWithoutWaitingOrReplaying()

    @Test fun memberMetadataFailureDoesNotCancelSiblingOrTriggerRetry() = scenarioMemberMetadataFailureDoesNotCancelSiblingOrTriggerRetry()

    @Test fun missingPlannerCannotSilenceHealthyWorkersOrBeSilentlyRetriedForSynthesis() = scenarioMissingPlannerCannotSilenceHealthyWorkersOrBeSilentlyRetriedForSynthesis()

    @Test fun busyContinuationsKeepUserAndEachCurrentVoiceButNoOtherRoomOrUnfinishedText() = scenarioBusyContinuationsKeepUserAndEachCurrentVoiceButNoOtherRoomOrUnfinishedText()

    @Test fun shortDisconnectRejoinsTheOriginalTurnAndReplacesPartialFromItsDurableRecord() = scenarioShortDisconnectRejoinsTheOriginalTurnAndReplacesPartialFromItsDurableRecord()

    @Test fun matchingEndAfterGapWithoutFullReceiptNeverPromotesPartialToHandoff() = scenarioMatchingEndAfterGapWithoutFullReceiptNeverPromotesPartialToHandoff()
}
