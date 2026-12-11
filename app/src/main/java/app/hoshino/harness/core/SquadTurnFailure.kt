package app.hoshino.harness.core

import org.json.JSONObject

/** A public terminal summary, not opaque vendor text; the raw response never enters the common room. */
internal fun squadTurnFailure(kind: String?, failure: JSONObject?): String? {
    if(kind in setOf(null,"completed","aborted"))return null
    if(kind=="interrupted")return "内核连接中断，本轮没有自动补发。"
    if(kind in setOf("max-tokens","max_tokens","length"))return "回复达到了模型的输出上限，已保留收到的部分。"
    if(kind!="error")return "内核以非完成状态结束本轮。"
    val status=failure?.optInt("status")?.takeIf{it in 100..599}
    val code=failure?.optString("code").orEmpty()
    val (reason,_)=StabilityErrors.describe(code,status,failure?.optString("message"))
    val short=reason.substringBefore("（已自动重试过）")
    return when {
        status!=null -> "模型服务返回 HTTP $status：$short"
        code.equals("TRANSPORT",true) || short.contains("网络") -> "连接模型服务时网络中断。"
        code.equals("TIMEOUT",true) -> "连接模型服务或等待回复时超时。"
        short!="请求没有完成" -> "模型请求未完成：$short"
        else -> "内核结束了本轮，但没有返回可确认的服务商错误。"
    }
}


/** No replay for group members or for an ambiguous legacy owner. Direct chat keeps its existing policy. */
internal fun automaticRecoveryAllowed(group:Boolean, ownershipVerified:Boolean, pending:Boolean, running:Boolean):Boolean =
    !group && ownershipVerified && pending && !running
