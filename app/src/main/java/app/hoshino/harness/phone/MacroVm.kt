package app.hoshino.harness.phone

import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

/** H4M1 opcodes are stable across PhoneStep enum reordering. All actions execute through the normal StepRunner. */
object MacroVm {
    private val opcodes = listOf("tap","long_press","type","clear","scroll","swipe","back","key","open_app","wait")

    internal fun opcode(action: String): Int = (opcodes.indexOf(action)+1).also { require(it>0) }

    fun decode(encoded: String): List<PhoneStep> {
        require(encoded.length in 48..88_000)
        val bytes = Base64.getDecoder().decode(encoded)
        val end = bytes.size - 32
        require(end in 10..65_536)
        val checksum = MessageDigest.getInstance("SHA-256").run { update(bytes,0,end);digest() }
        require(MessageDigest.isEqual(checksum,bytes.copyOfRange(end,bytes.size))) { "宏完整性校验失败" }
        val b = ByteBuffer.wrap(bytes,0,end)
        require(b.int == 0x48344d01)
        val n = b.get().toInt()
        require(n in 1..20)
        val steps = List(n) {
            require(b.remaining() >= 3)
            val i = b.get().toInt() - 1
            val len = b.short.toInt() and 0xffff
            require(i in opcodes.indices && len in 2..minOf(b.remaining(),8192))
            val arg = ByteArray(len)
            b.get(arg)
            PhoneStep.parse(JSONObject(arg.decodeToString(throwOnInvalidSequence = true)).put("action",opcodes[i]))
        }
        require(!b.hasRemaining())
        return steps
    }

    /** A changed ref may be repaired only by a unique resource id or an exact, unambiguous label. */
    fun repair(step: PhoneStep, screen: ScreenSnapshot): PhoneStep {
        if (step.ref == null || screen.secure || screen.byRef(step.ref) != null) return step
        val match = screen.elements.singleOrNull { e ->
            !e.password && e.enabled && when {
                !step.resourceId.isNullOrBlank() -> e.resourceId == step.resourceId || e.exactResourceId == step.resourceId
                !step.target.isNullOrBlank() -> e.name == step.target
                else -> false
            }
        } ?: return step
        return step.copy(ref=match.ref)
    }
}
