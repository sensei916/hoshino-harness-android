package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.util.UUID

/**
 * m3.5-beta.3: `session/selectModel` answers session/model-unavailable when the kernel has no usable route for the model
 * (see [ModelUnavailable]). The kernel's provider set can lag behind the app's (a refused reload, a capability update
 * stored after the last reload), so reload it once and ask again; a second refusal becomes a Chinese explanation.
 */
internal suspend fun DshClientState.bindStudioSession(sid:String,id:String) {
    val row=control("custom-ai",JSONObject().put("op","bind").put("id",id).put("sessionId",sid))
    check(row.optJSONObject("profile")?.optString("id")==id){"当前智能体不可用"}
    metadata.edit().putString("studio-profile:$sid",id).apply()
}

internal suspend fun DshClientState.sendWithStudioMention(sid:String,id:String,text:String,attachments:List<Attachment>,options:TurnOptions) {
    check(connection.value==ConnectionState.Connected && currentTurn[sid]==null){"本轮结束并连接内核后才能切换智能体"}
    val binding=control("custom-ai",JSONObject().put("op","bind").put("id",id).put("sessionId",sid).put("once",true))
    val profile=binding.getJSONObject("profile")
    var submitted=false
    try {sendOnce(sid,text,attachments,options,transientStudio=profile,beforeSubmit={submitted=true})}
    catch(e:Exception){
        // A timeout after submission has indeterminate acceptance. The plugin releases one-turn policy on turn/end.
        val token=binding.optString("bindingToken");if(!submitted && token.isNotBlank() && currentTurn[sid]==null) runCatching{control("custom-ai",JSONObject().put("op","cancel_once").put("sessionId",sid).put("bindingToken",token))}
        throw e
    }
}

internal suspend fun DshClientState.submitStudioTrial(sid:String, draft:JSONObject, input:String):JSONObject {
    val bound=control("custom-ai",JSONObject().put("op","bind_trial").put("sessionId",sid).put("profile",draft))
    val profile=bound.getJSONObject("profile")
    val route=StudioRoute.from(profile,providers.value,null)
    check(bound.optBoolean("trial") && bound.optInt("hiddenTools",-1)>=0){"内核未确认试跑隔离，本次未发送"}
    sendOnce(sid,input,emptyList(),TurnOptions("chat",PermissionTier.ReadOnly,route.ref,route.local,false),
        backgroundRequest=UUID.randomUUID().toString(),preserveProviderSettings=true,allowRecovery=false,transientStudio=profile)
    return JSONObject().put("providerId",route.ref.providerId).put("modelId",route.ref.modelId).put("protocol",route.protocol)
        .put("effort",route.local.key).put("wireEffort",route.wire?:JSONObject.NULL)
        .put("toolsHidden",bound.opt("hiddenTools")?:JSONObject.NULL).put("estimatedTokens",bound.opt("tokens")?:JSONObject.NULL)
        .put("outputCap",profile.opt("outputCap")?:JSONObject.NULL)
}

/** Safe actions have explicit schemas. Never pass through arbitrary tool arguments, files, shell or endpoints. */
internal suspend fun DshClientState.runLiveStatus(sid:String, payload:JSONObject):String {
    val tool=payload.getString("tool")
    val profile=if(tool=="audio_master_switch_profile")payload.optString("profile").also{require(it in setOf("flat","quiet","soft"))} else null
    val safeTool=when(tool){"phone_status"->"phone_device_status";"audio_master_status","audio_master_switch_profile"->tool;else->error("卡片不允许执行这个工具")}
    val label=when(tool){"phone_status"->"查看手机连接状态";"audio_master_status"->"查看调音大师状态";else->"保存调音预设 $profile；若已启用当前音效，将同步应用。不改变系统音量。"}
    val request=JSONObject().put("sessionId",sid).put("tool",safeTool)
    suspend fun authorize(){
        check(connection.value==ConnectionState.Connected && sid==activeSession && !metadata.getBoolean("squad:$sid",false) && unlockedForApproval(context)){"请在解锁的原会话内操作"}
        check(app.hoshino.harness.phone.IrreversibleDetector.matchName(label)==null)
        check(control("studio-card-permission",request).optBoolean("allowed")){"当前智能体、工具权限或会话模式不允许"}
    }
    authorize()
    val tuning=if(profile!=null)app.hoshino.harness.audio.TuningMaster.of(context)else null
    val prepared=if(tuning!=null)withContext(Dispatchers.Main){tuning.prepare(JSONObject().put("action","preset").put("profile",profile))}else null
    val args=if(prepared!=null)JSONObject().put("profile",profile).put("anchors",prepared.curve.json())else JSONObject()
    val approval=requestApproval(JSONObject().put("sessionId",sid).put("tool",tool).put("command",label).put("arguments",args),true,"微工具执行确认")
    check(approval.optBoolean("approved")){"未执行：没有本次操作的确认"}
    authorize()
    val result=when(tool){
        "phone_status"->app.hoshino.harness.phone.PhoneController.of(context).handle(JSONObject().put("action","status").put("sessionId",sid))
        "audio_master_status"->withContext(Dispatchers.Main){app.hoshino.harness.audio.TuningMaster.of(context).result()}
        "audio_master_switch_profile"->withContext(Dispatchers.Main){checkNotNull(tuning).apply(checkNotNull(prepared))}
        else->error("未授权")
    }
    return vault.redact(result.toString()).take(1200)
}
