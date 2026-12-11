package app.hoshino.harness.core

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Marks private kernel sessions by identity before opening them. A display name is never evidence
 * of ownership. A null initial projection prevents old cached rows flashing during room migration. */
internal class SquadSessionDirectory(private val prefs: SharedPreferences, mayHaveOldRooms: Boolean) {
    private fun marked() = prefs.all.mapNotNullTo(hashSetOf()) { (k,v) ->
        if (k.startsWith("squad:") && v == true) k.removePrefix("squad:") else null
    }
    private val _owned = MutableStateFlow<Set<String>?>(if (mayHaveOldRooms) null else marked())
    val owned = _owned.asStateFlow()

    @Synchronized fun hydrate(rooms: Map<String, Set<String>>) {
        val edit = prefs.edit()
        for ((room,ids) in rooms) for (id in ids) {
            edit.putBoolean("squad:$id", true)
            if (!prefs.contains("squad-room:$id")) edit.putString("squad-room:$id", room)
        }
        edit.apply()
        _owned.value = marked()
    }

    @Synchronized fun claim(room: String, id: String) {
        // Commit on the caller's I/O dispatcher *before* session/create: even a lost reply or
        // process death between create and rename cannot expose a private prompt in direct chat.
        check(prefs.edit().putBoolean("squad:$id",true).putString("squad-room:$id",room)
            .putString("workspace:$id","ws-default").putString("preset:$id","chat")
            .putString("tier:$id",PermissionTier.ReadOnly.key).commit()) { "没有保存群成员归属；未创建会话" }
        _owned.value?.let { _owned.value = it + id }
    }

    fun forRemoval(room: String, candidates: Set<String>, protected: Set<String>): Set<String> {
        val all=prefs.all
        val mapped=all.mapNotNullTo(hashSetOf()) { (k,v) ->
            if(k.startsWith("squad-room:") && v==room) k.removePrefix("squad-room:") else null
        }
        return (mapped+candidates).filterTo(hashSetOf()) { id ->
            id !in protected && all["squad:$id"]==true && (all["squad-room:$id"]==null || all["squad-room:$id"]==room)
        }
    }
}
internal fun isDirectSession(id:String,owned:Set<String>?,deleted:Set<String>) = owned!=null && id !in owned && id !in deleted
internal fun directSessionHistory(rows: List<SessionInfo>, owned: Set<String>?, deleted: Set<String>, pins: Map<String,Long>): List<SessionInfo> =
    if(owned==null) emptyList() else rows.filter { isDirectSession(it.id,owned,deleted) }.map{it.copy(pinnedAt=pins[it.id]?:0L)}
