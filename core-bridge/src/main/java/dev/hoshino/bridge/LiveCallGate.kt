package dev.hoshino.bridge

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Event-driven two-channel join. A callback alone is never proof: the independent live session
 * stream must contain the exact turn, sequence, provider call id AND registered tool name.
 * Replayed events must not be fed here. No histories, polling, card contents or unbounded sets.
 */
class LiveCallGate {
    data class Key(val session:String,val turn:Long,val seq:Long,val call:String,val tool:String)
    private data class Slot(val turn:Long,val live:Set<Key> = emptySet())
    private val slots=MutableStateFlow<Map<String,Slot>>(emptyMap())
    @Synchronized fun start(session:String,turn:Long) {
        if(turn<0 || slots.value[session]?.turn==turn) return
        if(session in slots.value || slots.value.size<256) slots.value=slots.value+(session to Slot(turn))
    }
    @Synchronized fun observed(key:Key) {
        val slot=slots.value[key.session] ?: return
        if(key.turn!=slot.turn||key.seq<0||key.call.length !in 1..256||
            key.tool !in setOf("render_interactive_ui","pin_interactive_ui")||slot.live.size>=32)return
        slots.value=slots.value+(key.session to slot.copy(live=slot.live+key))
    }
    @Synchronized fun finished(session:String,turn:Long,call:String) {
        val slot=slots.value[session]?:return
        if(slot.turn==turn && slot.live.any{it.call==call}) slots.value=slots.value+(session to slot.copy(live=slot.live.filterNot{it.call==call}.toSet()))
    }
    @Synchronized fun end(session:String,turn:Long) { if(slots.value[session]?.turn==turn) forget(session) }
    @Synchronized fun forget(session:String){slots.value=slots.value-session}
    @Synchronized fun reset(){slots.value=emptyMap()}
    suspend fun await(key:Key,ms:Long=2400):Boolean =
        withTimeoutOrNull(ms){slots.first{it[key.session]?.live?.contains(key)==true};true}?:false
    /** Recheck immediately at the side effect, atomically claim once and exclude cancellation between check and commit. */
    @Synchronized fun <T:Any> claim(key:Key,commit:()->T):T? {
        val slot=slots.value[key.session] ?: return null
        if(key !in slot.live)return null
        slots.value=slots.value+(key.session to slot.copy(live=slot.live-key))
        return commit()
    }
}
