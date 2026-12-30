package app.hoshino.harness.core

import dev.hoshino.bridge.Provider as StoredProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun DshClientState.approvalState(sessionId:String?):ApprovalState{
    val state=parseApproval(m2Control("approval-state",JSONObject().put("sessionId",sessionId.orEmpty())))
    if(sessionId!=null)approvalStates.update{it+(sessionId to state)}
    return state
}

internal suspend fun DshClientState.setApprovalMode(sessionId:String?,mode:ApprovalMode,scope:ApprovalScope):ApprovalState{
    val request=JSONObject().put("sessionId",sessionId.orEmpty()).put("mode",mode.key).put("scope",scope.key)
    val state=parseApproval(m2Control("approval-mode",request))
    if(sessionId!=null){
        approvalStates.update{it+(sessionId to state)}
        // Ordinary requests follow a mode change; changing the generic mode must not authorize a pending native audio change.
    }
    if(scope==ApprovalScope.Default)approvalStates.update{states->states.mapValues{(_,old)->if(old.sessionMode==null)old.copy(defaultMode=state.defaultMode,effective=state.defaultMode) else old.copy(defaultMode=state.defaultMode)}}
    return state
}

private fun DshClientState.parseApproval(value:JSONObject):ApprovalState{
    val default=ApprovalMode.of(value.optString("defaultMode"))?:ApprovalMode.Default
    val session=if(value.isNull("sessionMode"))null else ApprovalMode.of(value.optString("sessionMode"))
    return ApprovalState(default,session,ApprovalMode.of(value.optString("effective"))?:session?:default)
}

internal fun DshClientState.readProviders(): List<Provider> = vault.list().map { p ->
    val m=p.metadata;val configured=m.optJSONArray("models")?.dshEventRows()?.associateBy { it.getString("id") }.orEmpty()
    Provider(p.id,m.optString("name",p.id),m.optString("catalogId",p.id),storedProviderProtocol(p.type),p.baseURL,if(vault.hasSecret(p.credentialRef)||p.type=="openai-codex"&&chatGptAuth.state.value.signedIn)"••••••••" else "",m.optJSONArray("headerRefs")?.dshEventRows()?.map { it.getString("name") to "••••••••" }.orEmpty(),m.optBoolean("enabled",true),p.models.map { id -> val d=configured[id];ModelInfo(id,d?.optString("displayName",id) ?: id,d?.optInt("contextLength",128000) ?: 128000,d?.optInt("maxOutput",0) ?: 0,d?.optBoolean("vision",inferredModelVision(id)) ?: inferredModelVision(id),d?.optBoolean("reasoning",d.optJSONArray("reasoningLevels")?.let { it.length()>0 } ?: inferredModelReasoning(p.type,id)) ?: inferredModelReasoning(p.type,id),runCatching { ReasoningEffort.valueOf(d?.optString("defaultEffort") ?: if(p.type=="anthropic")"Medium" else "Off") }.getOrDefault(ReasoningEffort.Off),d?.optString("webSearchMode","auto")?.ifBlank{"auto"} ?: "auto",d?.optString("webSearchMethod","").orEmpty(),d?.optJSONArray("reasoningLevels")?.let{a->(0 until a.length()).map{a.optString(it)}.filter{it.isNotBlank()}}.orEmpty(),reasoningAuto=d?.has("reasoning")!=true,visionAuto=d?.has("vision")!=true) })
}

private fun DshClientState.priorModel(prior: StoredProvider?, id: String) = prior?.metadata?.optJSONArray("models")?.dshEventRows()?.firstOrNull { it.optString("id")==id }

private fun DshClientState.chatGptOfflineModels()=JSONArray(context.assets.open("codex-models.json").bufferedReader().use{it.readText()})

/** The Sign-in-with-ChatGPT provider: standard Responses at api.openai.com/v1 (Mika's route); models from the plan's list when known. */
internal fun DshClientState.saveChatGptProvider(enabled:Boolean,models:JSONArray?=null){
    val stored=vault.list().firstOrNull{it.id=="openai-codex"}
    val rows=models ?: stored?.takeIf{it.baseURL==chatGptAuth.endpoints.apiBase}?.metadata?.optJSONArray("models")?.takeIf{it.length()>0} ?: chatGptOfflineModels()
    val previous=stored?.metadata?.optJSONArray("models")?.dshEventRows()?.associateBy{it.optString("id")}.orEmpty()
    // Keep the user's per-model hosted-search override across model list refreshes.
    for(row in rows.dshEventRows())previous[row.optString("id")]?.let{old->row.put("webSearchMode",old.optString("webSearchMode","auto"))}
    val metadata=JSONObject().put("name","ChatGPT").put("catalogId","openai-codex").put("enabled",enabled).put("models",rows)
    vault.save(StoredProvider("openai-codex","openai-codex",chatGptAuth.endpoints.apiBase,rows.dshEventRows().map{it.getString("id")},metadata),"")
}

internal suspend fun DshClientState.setChatGptEnabled(enabled:Boolean){
    saveChatGptProvider(enabled)
    providerRows.value=readProviders();if(runtime.state.value.phase=="已连接")api().reloadProviders()
}

/** Refresh just the account's catalog; no inference and no change to model routing. */
internal suspend fun DshClientState.refreshChatGptModels(): Boolean {
    val stored=vault.list().firstOrNull{it.id=="openai-codex" && it.metadata.optBoolean("enabled",true)} ?: return false
    val listed=try { chatGptAuth.listModels() }
        catch(cancelled: CancellationException) { throw cancelled }
        catch(_: Exception) { return false }
    val merged=dev.hoshino.bridge.chatgpt.ChatGptModels.merge(listed,chatGptOfflineModels())
    if(merged.length()==0)return false
    val current=vault.list().firstOrNull{it.id==stored.id && it.baseURL==stored.baseURL &&
        it.metadata.optBoolean("enabled",true)} ?: return false
    if(!chatGptAuth.state.value.signedIn)return false
    saveChatGptProvider(current.metadata.optBoolean("enabled",true),merged)
    providerRows.value=readProviders();if(runtime.state.value.phase=="已连接")runCatching{api().reloadProviders()}
    return true
}

internal fun DshClientState.beginChatGptLogin(openBrowser:(String)->Unit)=chatGptAuth.beginLogin(openBrowser){refreshChatGptModels()}

internal suspend fun DshClientState.upsertProvider(provider: Provider) {
    if(provider.id=="openai-codex") {
        val stored=vault.list().firstOrNull{it.id==provider.id}?:error("请通过 ChatGPT 入口启用")
        val metadata=JSONObject(stored.metadata.toString()).put("enabled",provider.enabled)
        // Only the per-model hosted-search override is editable here; the model list comes from the plan.
        val modes=provider.models.associate{it.id to it.webSearchMode}
        metadata.optJSONArray("models")?.dshEventRows()?.forEach{row->modes[row.optString("id")]?.let{row.put("webSearchMode",it)}}
        vault.save(stored.copy(metadata=metadata),"");providerRows.value=readProviders();if(runtime.state.value.phase=="已连接")api().reloadProviders();return
    }

    if (provider.protocol==ProviderProtocol.GeminiNative) {
        require(provider.id == dev.hoshino.bridge.GEMINI_ROUTE_ID) { "请通过 Google Gemini（原生）入口添加供应商" }
        dev.hoshino.bridge.providerBaseURL(provider.protocol.storedType(),provider.baseUrl)
        require(provider.models.isNotEmpty() && provider.models.all { dev.hoshino.bridge.isGeminiModelId(it.id) }) { "Gemini 模型请填写模型名称，不加 models/ 前缀" }
    }
    val id=provider.id.takeIf { it.matches(Regex("[a-z][a-z0-9-]*")) } ?: "p-"+provider.id.lowercase().replace(Regex("[^a-z0-9-]"),"-")
    val prior=vault.list().firstOrNull { it.id==id };val oldRefs=prior?.metadata?.optJSONArray("headerRefs")?.dshEventRows().orEmpty()
    val oldValues=oldRefs.associate { it.getString("name") to vault.resolve(it.getString("ref")) }
    val headers=JSONArray(provider.headers.mapIndexed { i,pair -> val ref="HEADER_"+id.uppercase().replace('-','_')+"_$i";if(pair.second!="••••••••")vault.putSecret(ref,pair.second) else oldValues[pair.first]?.let { vault.putSecret(ref,it) };JSONObject().put("name",pair.first).put("ref",ref) })
    val metadata=JSONObject().put("name",provider.name).put("catalogId",provider.catalogId).put("enabled",provider.enabled).put("headerRefs",headers).put("models",JSONArray(provider.models.map { m -> JSONObject().put("id",m.id).put("displayName",m.displayName).put("contextLength",m.contextLength).put("maxOutput",m.maxOutput).apply { if (!m.visionAuto) put("vision",m.vision) }.apply { if (!m.reasoningAuto) put("reasoning",m.reasoning) }.put("defaultEffort",m.defaultEffort.name).put("webSearchMode",m.webSearchMode).put("webSearchMethod",m.webSearchMethod).apply{if(m.reasoningLevels.isNotEmpty() || priorModel(prior,m.id)?.has("reasoningLevels")==true) put("reasoningLevels", JSONArray(m.reasoningLevels))} }))
    vault.save(StoredProvider(id,provider.protocol.storedType(),provider.baseUrl,provider.models.map { it.id },metadata),provider.apiKey.takeUnless { it=="••••••••" }.orEmpty())
    providerRows.value=readProviders();if(connection.value==ConnectionState.Connected)api().reloadProviders()
}

internal suspend fun DshClientState.deleteProvider(providerId: String) {
    if(providerId=="openai-codex"){runCatching{chatGptAuth.signOut()};chatGptAuth.forget()}
    vault.delete(providerId);providerRows.value=readProviders()
    if(providerId==dev.hoshino.bridge.OpenRouterAccount.PROVIDER_ID)openRouterAccount.publish()
    if(connection.value==ConnectionState.Connected)api().reloadProviders()
}

/** People-facing reason for a failed turn. ChatGPT plan errors arrive already explained by plugins/android-api. */
internal fun DshClientState.failureDetail(sid:String,failure:JSONObject?):String {
    val base=providerFailureDetail(sid,failure)
    val message=failure?.optString("message").orEmpty()
    if(failure==null||!dev.hoshino.bridge.isTransportFailure(failure.optString("code"),message))return base
    val proxyActive=runCatching{dev.hoshino.bridge.KernelNetwork.kernelProxyEnvironment(context).isNotEmpty()}.getOrDefault(false)
    return base+"\n"+dev.hoshino.bridge.transportFailureHint(dev.hoshino.bridge.classifyTransportFailure(message),proxyActive)
}

private fun DshClientState.providerFailureDetail(sid:String,failure:JSONObject?):String {
    val raw=vault.redact(failure?.optString("message").orEmpty()).take(1500)
    if(metadata.getString("session-provider:$sid",null)!="openai-codex")return raw.ifBlank{"内核未返回错误详情"}
    val status=failure?.optInt("status")
    return when {
        status==401 -> "ChatGPT 登录已失效，请到设置 → 模型 → ChatGPT 重新登录"
        raw.contains("Plus 或 Pro")||raw.contains("套餐") -> raw
        status==403 -> "这个 ChatGPT 账号不能在 Hoshino 使用套餐额度（需要 ChatGPT Plus 或 Pro；免费版和 Go 不支持）"
        status==429 -> "ChatGPT 套餐额度已用完或受到限流，请稍后重试"
        failure?.optString("code").orEmpty().contains("CREDENTIAL",true)||raw.contains("api key",true) -> chatGptAuth.state.value.error ?: "ChatGPT 未登录或登录已失效，请到设置 → 模型 → ChatGPT 登录"
        else -> raw.ifBlank{"内核未返回错误详情"}
    }
}

internal suspend fun DshClientState.probeWebSearch(provider: Provider, modelId: String): String {
    if(provider.id=="openai-codex")return dev.hoshino.bridge.WebSearchMethods.RESPONSES
    if(provider.protocol==ProviderProtocol.GeminiNative)return "none"
    val stored=vault.list().firstOrNull { it.id==provider.id }
    val key=if(provider.apiKey=="••••••••"||provider.apiKey.isBlank())stored?.let { vault.resolve(it.credentialRef) }.orEmpty() else provider.apiKey
    val existing=stored?.metadata?.optJSONArray("headerRefs")?.dshEventRows()?.associate { it.getString("name") to vault.resolve(it.getString("ref")).orEmpty() }.orEmpty()
    val headers=provider.headers.associate { it.first to if(it.second=="••••••••")existing[it.first].orEmpty() else it.second }
    val result=dev.hoshino.bridge.WebSearchProbe().probe(provider.protocol.storedType(),provider.baseUrl,modelId,key,headers,provider.models.map{it.id})
    val method=result.method ?: throw IllegalStateException("暂时无法判断联网搜索能力："+vault.redact(result.attempts.lastOrNull()?.let{"${it.method} · HTTP ${it.status} ${it.detail}"}.orEmpty()).take(300))
    if(stored!=null&&vault.updateModel(provider.id,modelId){it.put("webSearchMethod",method)}){providerRows.value=readProviders();if(connection.value==ConnectionState.Connected)runCatching{api().reloadProviders()}}
    return method
}

internal suspend fun DshClientState.setProviderEnabled(providerId: String,enabled: Boolean) { upsertProvider(providerRows.value.first { it.id==providerId }.copy(enabled=enabled)) }

internal suspend fun DshClientState.setRouting(routing: ModelRouting) {
    routingRow.value=routing
    fun ref(value:ModelRef?):Any = value?.let{JSONObject().put("providerId",it.providerId).put("modelId",it.modelId)}?:JSONObject.NULL
    val saved=m2Control("config",JSONObject().put("name","routing.json"))
    saved.put("main",ref(routing.main)).put("compact",ref(routing.compact)).put("approval",ref(routing.approval)).put("vision",ref(routing.vision))
    m2Control("config",JSONObject().put("name","routing.json").put("value",saved))
}

internal suspend fun DshClientState.control(action:String,request:JSONObject=JSONObject()):JSONObject=api().mobile("control",JSONObject().put("action",action).put("request",request))

internal suspend fun DshClientState.m2Control(operation:String,request:JSONObject=JSONObject()):JSONObject=control("m2",request.put("operation",operation).apply{if(!has("sessionId"))put("sessionId",activeSession)})

internal suspend fun DshClientState.setSessionPreset(sessionId:String,presetId:String){metadata.edit().putString("preset:$sessionId",presetId).apply();sessionRows.update{rows->rows.map{if(it.id==sessionId)it.copy(presetId=presetId)else it}}}

internal suspend fun DshClientState.upsertPreset(preset:AgentPreset){val current=m2Control("config",JSONObject().put("name","modes.json"));val rows=current.optJSONArray("modes")?:JSONArray();val next=JSONArray();for(i in 0 until rows.length()){val row=rows.getJSONObject(i);if(row.optString("id")!=preset.id)next.put(row)};next.put(presetRow(preset));m2Control("config",JSONObject().put("name","modes.json").put("value",JSONObject().put("modes",next)));refreshControl()}

/** The draft's key and headers, with masked values ("••••••••") resolved from the Keystore. */
private fun DshClientState.credentials(provider: Provider): Pair<String,Map<String,String>> {
    val stored=vault.list().firstOrNull { it.id==provider.id }
    val key=if(provider.apiKey=="••••••••")stored?.let { vault.resolve(it.credentialRef) }.orEmpty() else provider.apiKey
    val existing=stored?.metadata?.optJSONArray("headerRefs")?.dshEventRows()?.associate { it.getString("name") to vault.resolve(it.getString("ref")).orEmpty() }.orEmpty()
    return key to provider.headers.associate { it.first to if(it.second=="••••••••")existing[it.first].orEmpty() else it.second }
}

internal suspend fun DshClientState.fetchModels(provider: Provider): List<ModelInfo> {
    val (key,headers)=credentials(provider)
    val result=try { dev.hoshino.bridge.ProviderProbe().models(StoredProvider(provider.id,provider.protocol.storedType(),provider.baseUrl,emptyList()),key,headers) }
        catch(cancelled: CancellationException) { throw cancelled } catch(e: Exception) { throw IllegalStateException("拉取模型失败：" + (e.message?.takeIf { it.isNotBlank() } ?: "请检查协议、地址与凭据"), e) }
    return result.dshEventRows().map { row -> provider.models.firstOrNull { it.id==row.getString("id") }?.let { refreshedReasoning(it,row) } ?: ModelInfo(row.getString("id"),row.getString("name"),row.optInt("contextLength",128000),row.optInt("maxOutput",0),row.optBoolean("vision",inferredModelVision(row.getString("id"))),row.optBoolean("reasoning",row.optJSONArray("reasoningLevels")?.let { it.length()>0 } ?: inferredModelReasoning(provider.protocol.storedType(),row.getString("id"))),if(provider.protocol==ProviderProtocol.Anthropic)ReasoningEffort.Medium else ReasoningEffort.Off,
        reasoningLevels = row.optJSONArray("reasoningLevels")?.let { levels -> (0 until levels.length()).map { levels.getString(it) } }.orEmpty(), reasoningAuto = !row.has("reasoning"), visionAuto = !row.has("vision")) }
}

/**
 * m2.10：真调一次模型（见 dev.hoshino.bridge.ProviderLiveTest）。候选是草稿里配置的模型，没有就先拉列表；
 * 5xx、零额度换下一个候选，全是 5xx 才判整家不可用。返回的说明已脱敏。
 */
internal suspend fun DshClientState.testProvider(provider: Provider): Result<String> = try {
    if(provider.id=="openai-codex") {
        if(chatGptAuth.state.value.signedIn)Result.success("ChatGPT 已登录：套餐模型由登录本身核对") else Result.failure(IllegalStateException("连接失败：ChatGPT 未登录，请先用 ChatGPT 登录"))
    } else {
        val (key,headers)=credentials(provider)
        val ids=provider.models.map { it.id }.filter { it.isNotBlank() }.ifEmpty { fetchModels(provider).map { it.id } }
        val result=dev.hoshino.bridge.ProviderLiveTest().test(provider.protocol.storedType(),provider.baseUrl,key,headers,ids)
        val message=redactWith(key,headers,result.message)
        if(result.ok)Result.success(message) else Result.failure(IllegalStateException(message))
    }
} catch(cancelled: CancellationException) { throw cancelled } catch(e: Exception) { Result.failure(IllegalStateException((e.message?.removePrefix("拉取模型失败：")?.let { "连接失败：$it" }) ?: "连接失败，请检查协议、地址和凭据")) }

/** Server error text can echo the request; never show the draft's key or header values. */
private fun DshClientState.redactWith(key:String,headers:Map<String,String>,text:String)=dev.hoshino.bridge.redactCredentials(vault.redact(text),(listOf(key)+headers.values).filter{it.length>=8})

internal fun DshClientState.beginOpenRouterLogin(openBrowser:(String)->Unit)=openRouterAccount.beginLogin(openBrowser){key->saveOpenRouterProvider(key)}

/**
 * 授权换来的 Key 存成单独的供应商 openrouter-oauth（不碰手填 Key 的 OpenRouter）。首次登录的模型 = openrouter/auto + 列表里按版本挑的几个；
 * 重新登录保留用户已选的模型。
 */
private suspend fun DshClientState.saveOpenRouterProvider(key:String){
    val id=dev.hoshino.bridge.OpenRouterAccount.PROVIDER_ID;val base=dev.hoshino.bridge.oauth.OpenRouterAuth.API_BASE
    val prior=vault.list().firstOrNull { it.id==id }
    val ids=if(prior!=null&&prior.models.isNotEmpty())prior.models else {
        val listed=runCatching{dev.hoshino.bridge.ProviderProbe().models(StoredProvider(id,"openai-compatible",base,emptyList()),key,emptyMap()).dshEventRows().map{it.getString("id")}}.getOrDefault(emptyList())
        (listOf(dev.hoshino.bridge.OpenRouterAccount.AUTO_MODEL)+dev.hoshino.bridge.LiveTestRules.candidates(listed,6)).distinct()
    }
    val rows=JSONArray(ids.map { m -> priorModel(prior,m) ?: JSONObject().put("id",m).put("displayName",m) })
    val metadata=JSONObject().put("name",dev.hoshino.bridge.OpenRouterAccount.DISPLAY_NAME).put("catalogId","openrouter").put("enabled",prior?.metadata?.optBoolean("enabled",true) ?: true).put("headerRefs",JSONArray()).put("models",rows)
    vault.save(StoredProvider(id,"openai-compatible",base,ids,metadata),key)
    providerRows.value=readProviders();if(connection.value==ConnectionState.Connected)runCatching{api().reloadProviders()}
}

/** 退出只清本机：删掉供应商与 Keystore 里的 Key，不调用 OpenRouter。 */
internal suspend fun DshClientState.signOutOpenRouter(){ deleteProvider(dev.hoshino.bridge.OpenRouterAccount.PROVIDER_ID) }
