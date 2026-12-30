package app.hoshino.harness.phone

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/** Each lane owns its own mutex, action history, display generation and dispatch ledger. */
class VirtualDisplayPool(
    private val primary: PhoneController,
    private val factory: (Int) -> PhoneController,
) {
    private val allocated = mutableMapOf<Int,PhoneController>()
    private val leases = mutableMapOf<Int,String>()
    private val active = MutableStateFlow<Map<Int,PhoneController>>(emptyMap())
    val displays = active.asStateFlow()
    private val picked=MutableStateFlow(0)
    val focused=picked.asStateFlow()
    @Synchronized fun focus(n:Int, session:String?=null):Boolean {
        if (n !in 1..3 || active.value[n]?.display?.value==null) return false
        if (session!=null && !available(n,session)) return false
        picked.value=n
        return true
    }
    @Synchronized fun available(n:Int,session:String)=leases[n]?.let { it==session } ?: true
    @Synchronized fun get(index: Int, session: String): PhoneController {
        require(index in 1..3 && session.isNotBlank())
        if(index == 1) return primary
        val c = allocated.getOrPut(index) { factory(index) }
        val current = leases[index]
        require(current == null || current == session) { "该路屏幕正由另一会话使用" }
        leases[index] = session
        return c
    }
    @Synchronized fun changed(n: Int,c: PhoneController,visible: Boolean) {
        if(visible) active.update { it + (n to c) }
        else {
            active.update { it - n }
            if(picked.value==n)picked.value=0
            if(n != 1) leases.remove(n)
        }
    }
    @Synchronized fun list(session: String) = JSONObject().put("ok",true).put("capacity",3)
        .put("displays",JSONArray((1..3).map { lane ->
            val c = displays.value[lane]
            JSONObject().put("lane",lane).put("active",c!=null)
                .put("available",leases[lane]?.let { it==session } ?: true)
                .put("streaming",c?.liveStream?.active==true)
        }))
    @Synchronized fun others() = allocated.values.toList()
    fun stopAll() {
        primary.stop(null,"用户急停")
        (others()+primary).forEach { it.release(null) }
    }
}
