package app.hoshino.harness.core

import app.hoshino.harness.squad.SquadDispatchStep
import app.hoshino.harness.workbench.LocalWorkbench
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal suspend fun DshClientState.sendOnce(
    sessionId: String, text: String, attachments: List<Attachment>, options: TurnOptions,
    backgroundRequest: String? = null,
    preserveProviderSettings: Boolean = false,
    squadImages: List<app.hoshino.harness.squad.SquadFileInfo> = emptyList(),
    allowRecovery: Boolean = true,
    squadReasoning: app.hoshino.harness.squad.SquadEffortDecision? = null,
    transientStudio:org.json.JSONObject?=null,
    beforeSubmit:(()->Unit)?=null,
) {
    if(runtime.state.value.phase!="已连接"){
        check(backgroundRequest == null && transientStudio==null) { "内核已离线；没有把临时角色的消息改用普通身份发送" }
        val id="waiting:"+UUID.randomUUID();outbox.add(PendingKernelMessages.Pending(id,sessionId,text,attachments,options,workspaceRows.value.firstOrNull{it.id==sessionRows.value.firstOrNull{s->s.id==sessionId}?.workspaceId}?.path?:"/root/workspace"));Hoshino.store.enqueue(sessionId,QueuedMessage(id,text,attachments));persistCache();startKernel();return
    }
    val bound=metadata.getString("studio-profile:$sessionId",null)
    val studioOpts=transientStudio ?: if(bound!=null && !preserveProviderSettings) {
        val value=control("custom-ai",JSONObject().put("op","bind").put("id",bound).put("sessionId",sessionId))
        value.optJSONObject("profile") ?: error("未能验证智能体设置，本轮未发送")
    } else null
    val effective=studioOpts?.let { profile ->
        val binding=StudioRoute.from(profile,providers.value,options.model,interactive=backgroundRequest==null)
        options.copy(model=binding.ref,effort=binding.local)
    } ?: options
    val studioWire=studioOpts?.let{StudioRoute.from(it,providers.value,options.model,interactive=backgroundRequest==null).wire}
    val client=if(allowRecovery)api() else squadApi()
    if (backgroundRequest == null) activeSession=sessionId
    if(!allowRecovery)squadStep(SquadDispatchStep.FollowSession,"没有收到成员的消息订阅确认，未发送。",reset=true){
        client.followReady(sessionId)
    }
    val localDeadline=if(allowRecovery)0L else 8L
    val bWithoutDshModel = effective.model == null && backgroundRequest == null && transientStudio == null &&
        runCatching { client.mobile("executor", JSONObject().put("action", "status").put("sessionId", sessionId), timeoutSeconds = 5L).optString("driver") == "B" }.getOrDefault(false)
    if (bWithoutDshModel) {
        val ultra = reasoningPrefs.ultra()
        val localPreferences = withContext(Dispatchers.IO) {
            LocalWorkbench.of(context).agentPreferences().map {
                JSONObject().put("name", it.key).put("description", it.description)
            }
        }
        val phoneModel = PhoneModelPrefs(context)
        val executor = phoneModel.executor()?.takeIf { ref ->
            providers.value.any { provider -> provider.enabled && provider.id == ref.providerId && provider.models.any { it.id == ref.modelId } }
        }
        val optionBody = JSONObject().put("sessionId", sessionId).put("tier", effective.tier.key).put("planMode", effective.planMode).put("mode", effective.presetId).put("model", "codex-app-server")
            .put("phoneAdapter", phoneModel.mode().key)
            .put("phoneExecutorProvider", executor?.providerId.orEmpty()).put("phoneExecutorModel", executor?.modelId.orEmpty())
            .put("reasoning", effective.effort.key).put("nativeReasoning", false).put("wireEffort", JSONObject.NULL)
            .put("preferences", JSONArray(localPreferences)).put("ultraConcurrency", ultra.concurrency).put("ultraFloor", ultra.floor.key)
        squadStep(SquadDispatchStep.Isolation, "内核未确认本轮的会话权限和设置，未发送。", group = false) {
            client.mobile("control", JSONObject().put("action", "session-options").put("request", optionBody), timeoutSeconds = localDeadline)
        }
        if (sessionRows.value.firstOrNull { it.id == sessionId }?.tier != effective.tier) syncLocalTier(sessionId, effective.tier)
        val content = promptContent(client, sessionId, text, attachments)
        if (allowRecovery) metadata.edit().putBoolean("pending:$sessionId", true).apply()
        try {
            squadStep(SquadDispatchStep.Submit, "没有收到内核受理确认；不会自动再发。", group = false) {
                beforeSubmit?.invoke()
                client.rpc("session/prompt", JSONObject().put("sessionId", sessionId)
                    .put("requestId", pendingRequestIds[sessionId] ?: UUID.randomUUID().toString())
                    .put("mode", "queue").put("content", content), timeoutSeconds = 0)
            }
        } catch (failure: Exception) { metadata.edit().remove("pending:$sessionId").apply(); throw failure }
        return
    }
    val model=effective.model ?: error("请先配置模型供应商")
    val provider=providers.value.first{it.id==model.providerId}
    metadata.edit().putString("session-provider:$sessionId",provider.id).apply()
    val modelInfo=provider.models.first{it.id==model.modelId}
    // m2.32: Max and Ultra both run the model's top reasoning level (ReasoningMap). Models whose 推理 switch is off get no
    // reasoning parameter at all — the kernel's deep-think prompt carries the level instead (plugins/hoshino-reasoning) —
    // so a level no longer silently flips a non-reasoning model to reasoning=true (that 400'd on APIs without the field).
    val top=effective.effort==ReasoningEffort.Max||effective.effort==ReasoningEffort.Ultra
    // Native Gemini's outputTokenLimit is the provider's ceiling, not an app preference to raise.
    val maxBudget=if(top&&modelInfo.reasoning&&provider.protocol!=ProviderProtocol.GeminiNative)maxOf(modelInfo.maxOutput,minOf(32768,(modelInfo.contextLength-1024).coerceAtLeast(modelInfo.maxOutput))) else modelInfo.maxOutput
    if(!preserveProviderSettings && studioOpts==null && modelInfo.reasoning && (maxBudget!=modelInfo.maxOutput || provider.protocol==ProviderProtocol.Anthropic && top && modelInfo.defaultEffort!=ReasoningEffort.Max))
        upsertProvider(provider.copy(models=provider.models.map{if(it.id==model.modelId)it.copy(defaultEffort=if(top)ReasoningEffort.Max else it.defaultEffort,maxOutput=maxBudget) else it}))
    if (squadReasoning?.key != null) check(squadReasoning.key in app.hoshino.harness.squad.SquadReasoning.choices(modelInfo, provider)) {
        "成员模型的推理能力在本次派发前已变化；未发送"
    }
    val wire=if(studioOpts!=null) studioWire else if (squadReasoning != null) squadReasoning.key else ReasoningMap.wireEffort(effective.effort,modelInfo.reasoning,availableReasoningLevels(modelInfo.id,modelInfo.reasoningLevels,modelInfo.defaultEffort))
    val ultra=reasoningPrefs.ultra()
    val localPreferences = withContext(Dispatchers.IO) {
        LocalWorkbench.of(context).agentPreferences().map {
            JSONObject().put("name", it.key).put("description", it.description)
        }
    }
    require(attachments.none{it.kind==AttachmentKind.Image || it.kind==AttachmentKind.Camera} || modelInfo.vision){"当前模型未开启视觉，请在模型设置开启或切换模型"}
    val phoneModel = PhoneModelPrefs(context)
    val executor = phoneModel.executor()?.takeIf { ref ->
        providers.value.any { provider -> provider.enabled && provider.id == ref.providerId && provider.models.any { it.id == ref.modelId } }
    }
    val optionBody=JSONObject().put("sessionId",sessionId).put("tier",effective.tier.key).put("planMode",effective.planMode).put("mode",effective.presetId).put("model",model.modelId)
        .put("phoneAdapter",phoneModel.mode().key)
        .put("phoneExecutorProvider",executor?.providerId.orEmpty()).put("phoneExecutorModel",executor?.modelId.orEmpty())
        .put("reasoning",effective.effort.key).put("nativeReasoning",modelInfo.reasoning).put("wireEffort",wire ?: JSONObject.NULL).put("preferences", JSONArray(localPreferences)).put("ultraConcurrency",ultra.concurrency).put("ultraFloor",ultra.floor.key)
    squadStep(SquadDispatchStep.Isolation,"内核未确认本轮的会话权限和设置，未发送。",group=!allowRecovery){
        client.mobile("control",JSONObject().put("action","session-options").put("request",optionBody),timeoutSeconds=localDeadline)
    }
    // The kernel now holds this turn's tier; keep the local row in step so system-shell callbacks agree with it.
    if(sessionRows.value.firstOrNull{it.id==sessionId}?.tier!=effective.tier)syncLocalTier(sessionId,effective.tier)
    // A relay model whose hosted search was detected on Responses is served by its "<id>--responses" route (plugins/android-api/routes.ts).
    val route=if(provider.protocol==ProviderProtocol.OpenAICompatible&&provider.id!="openai-codex"&&modelInfo.webSearchMode!="off"&&modelInfo.webSearchMethod.startsWith("responses:"))provider.id+"--responses" else model.providerId
    val selection=JSONObject().put("sessionId",sessionId).put("provider",route).put("model",model.modelId)
    // dsh exposes no reasoning capability for a non-reasoning model; even
    // sending "off" then causes session/model-unavailable before any HTTP call.
    if(studioOpts!=null){if(wire!=null)selection.put("reasoningEffort",wire)}
    else if (squadReasoning != null) squadReasoning.applyTo(selection)
    else if(providerRows.value.firstOrNull{it.id==model.providerId}?.models?.firstOrNull{it.id==model.modelId}?.reasoning==true)
        selection.put("reasoningEffort",wire ?: "off")
    squadStep(SquadDispatchStep.ModelSelection,"内核未能选中该成员的模型。请检查该成员的模型和登录。",group=!allowRecovery){
        selectModelOrExplain(client,selection,provider,modelInfo,localDeadline)
    }
    val content=promptContent(client,sessionId,text,attachments)
    if(squadImages.isNotEmpty()) {
        check(preserveProviderSettings && backgroundRequest!=null && modelInfo.vision &&
            squadImages.size <= app.hoshino.harness.squad.SQUAD_MAX_FILES)
        val blocks=squadStep(SquadDispatchStep.Attachment,"本地图片无法读取或编码，未发送。"){
            withContext(Dispatchers.IO){
                val storage=app.hoshino.harness.squad.squadStorage(context)
                val media=AppMedia(context)
                squadImages.map{ storage.selectedImageBlock(it,media,vault.redact(it.name)) }
            }
        }
        blocks.forEach{content.put(it)}
    }
    if(allowRecovery)metadata.edit().putBoolean("pending:$sessionId",true).apply()
    try {
        squadStep(SquadDispatchStep.Submit,"没有收到内核受理确认；不会自动再发。",group=!allowRecovery){
            beforeSubmit?.invoke()
            client.rpc("session/prompt",JSONObject().put("sessionId",sessionId)
                .put("requestId",backgroundRequest ?: pendingRequestIds[sessionId] ?: UUID.randomUUID().toString())
                .put("mode","queue").put("content",content),timeoutSeconds=if(allowRecovery)0 else 12)
        }
    }catch(failure:Exception){metadata.edit().remove("pending:$sessionId").apply();throw failure}
}
