package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.util.UUID

internal suspend fun DshClientState.requestApproval(body: JSONObject, forceOneShot: Boolean = false, explicitTitle:String="调音变更确认"): JSONObject {
    val session=body.optString("sessionId").ifEmpty { activeSession }
    check(session.isNotEmpty())
    if (!forceOneShot && ApprovalModeRules.autoAnswer(approvalStates.value[session]) != null) {
        return JSONObject().put("approved", true).put("remember", false)
    }
    // Explicit audio delegation is separate from the generic session approval mode.
    val id=UUID.randomUUID().toString();val decision=CompletableDeferred<ApprovalDecision>()
    val network=body.optString("kind")=="network"
    val detail=if(network) "向所选模型接口发送本次上下文" else vault.redact(listOf(body.optString("path"),body.optString("before"),body.optString("after"),body.optJSONObject("arguments")?.toString(2).orEmpty()).filter {it.isNotBlank() && it!="null"}.joinToString("\n").take(12000))
    val tool=body.optString("tool");val phoneStep=tool=="phone_irreversible"
    val oneShot=forceOneShot||tool in ONE_SHOT_APPROVAL_TOOLS||body.optJSONObject("arguments")?.optBoolean("once")==true
    val title=when{forceOneShot->explicitTitle;network->"模型网络请求";phoneStep->"手机不可逆操作";else->"工具执行审批"}
    val command=if(network) "发送到当前 provider" else vault.redact(body.optString("command").ifEmpty{tool}).take(12000)
    if (oneShot) singleUseApprovals.add(id)
    if (forceOneShot) explicitNativeApprovals.add(id)
    approvalOwners[id]=session;approvals[id]=decision
    val card=ChatItem.Approval(id,title,detail,command,null,oneShot)
    val surface=M2Notifications.ledger.register(session,card,SurfacePolicy.from(body),decision,liveApprovalTurns[session])
    return try {
        publish(HarnessEvent.ApprovalRequested(session,id,title,detail,command,oneShot))
        M2Notifications.postApproval(context,surface)
        val chosen=withTimeoutOrNull(ApprovalSurfaceLedger.LIFETIME_MS) { decision.await() } ?: ApprovalDecision.Deny
        publish(HarnessEvent.ApprovalResolved(session,id,chosen))
        JSONObject().put("approved",if (forceOneShot) chosen == ApprovalDecision.AllowOnce && unlockedForApproval(context) else chosen != ApprovalDecision.Deny).put("remember",chosen==ApprovalDecision.AllowSession&&!oneShot)
    } finally {
        M2Notifications.dismissApproval(context,surface)
        approvals.remove(id);approvalOwners.remove(id);singleUseApprovals.remove(id);explicitNativeApprovals.remove(id)
    }
}

internal suspend fun DshClientState.respondApproval(sessionId: String,approvalId: String,decision: ApprovalDecision) {
    if(approvalOwners[approvalId] != sessionId || (decision == ApprovalDecision.AllowSession && approvalId in singleUseApprovals)) return
    approvals[approvalId]?.complete(decision)
}

internal suspend fun DshClientState.answerQuestion(sessionId:String,questionId:String,answer:String){questions[questionId]?.complete(answer.take(32000))}
