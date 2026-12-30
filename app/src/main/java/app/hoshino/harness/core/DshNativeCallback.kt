package app.hoshino.harness.core

import app.hoshino.harness.workbench.LocalWorkbench
import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal suspend fun DshClientState.callback(method: String,body: JSONObject): Any {
    when(method) {
        "mesh-identity" -> {
            val identity = meshIdentity.getOrCreate(body.optString("initial"))
            return JSONObject().apply { if (identity != null) put("identity", identity) }
        }
        "browser-cdp" -> return m2.preview.value.run(body)
        "executor-auth" -> {
            val endpoint = body.getString("endpoint")
            require(endpoint.startsWith("wss://") || isLoopbackWs(endpoint))
            val version = body.optString("credentialVersion")
            val token = when (version) {
                "clear" -> ""
                else -> vault.resolve(executorSlot(executorRef(endpoint), version)).orEmpty()
            }
            check(version.isEmpty() || version == "clear" || token.isNotBlank()) { "执行器凭据版本缺失，请重新保存" }
            if (body.optBoolean("checkOnly", false)) return JSONObject().put("hasToken", token.isNotBlank())
            return JSONObject().put("token", token)
        }
        "intelligent-ui" -> {
            val sid=body.getString("sessionId");val call=body.getString("callId")
            require(sid.length in 1..96 && call.length in 1..256)
            val expected=when(body.getString("op")) { "render"->"render_interactive_ui"; "offerPin"->"pin_interactive_ui"; else->error("未知卡片请求") }
            // Socket and callback are independent transports. Wait for THE matching durable call, never any id offered by a model.
            val turn=(body.opt("turn") as? Number)?.toLong() ?: error("卡片缺少轮次")
            val seq=(body.opt("seq") as? Number)?.toLong() ?: error("卡片缺少事件序号")
            val key=dev.hoshino.bridge.LiveCallGate.Key(sid,turn,seq,call,expected)
            check(liveCardCalls.await(key)){"未找到本轮对应的交互卡片调用"}
            return withContext(Dispatchers.IO) { liveCardCalls.claim(key){ LiveSurfaceStore.handle(context,body) } ?: error("卡片调用已失效") }
        }
        "studio-approve-once" -> {
            val sid=body.getString("sessionId")
            check(sid==activeSession && currentTurn.containsKey(sid) && unlockedForApproval(context)){"必须在当前解锁的会话进行审批"}
            return requestApproval(body,forceOneShot=true,explicitTitle="智能体权限确认")
        }
        "workspace-dav-claim", "workspace-dav-active" -> return workspaceDav.callback(method,body)
        "system-access" -> {val route=refreshSystemAccess();return JSONObject().put("authorized",SystemAccess.authorized(route)).put("route",route.name.lowercase())}
        "system-shell" -> return systemShellCallback(body)
        "system-shell-cancel" -> {
            val id=body.getString("id");val sid=body.getString("sessionId")
            systemShell.cancel(id,sid);return JSONObject()
        }
        "terminal-output" -> {appendAgentTerminal(body.getString("sessionId"),body.getString("text"),if(body.optString("stream")=="stderr")TerminalStream.Error else TerminalStream.Output);return JSONObject()}
        "ui-action" -> return withContext(Dispatchers.Main) {
            AppSurface.activity()
            when(body.getString("action")) {
                "app_screenshot" -> {
                    val bitmap=AppSurface.capture()
                    try{
                        val (w,h)=app.hoshino.harness.phone.ShotScale.target(bitmap.width,bitmap.height)
                        val scaled=if(w==bitmap.width&&h==bitmap.height) bitmap else android.graphics.Bitmap.createScaledBitmap(bitmap,w,h,true)
                        try{
                            val out=java.io.ByteArrayOutputStream()
                            check(scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG,app.hoshino.harness.phone.ShotScale.QUALITY,out))
                            AppMedia(context).jpegBlock(out.toByteArray(),"Hoshino-app-screenshot.jpg")
                        }finally{if(scaled!==bitmap) scaled.recycle()}
                    }finally{bitmap.recycle()}
                }
                "clipboard_read" -> {val cm=context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager;JSONObject().put("text",vault.redact(cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()))}
                "clipboard_write" -> {copyRedactedPlatformText(context,body.getString("text"));JSONObject().put("written",true)}
                "share_text" -> {shareRedactedPlatformText(context,body.getString("text"));JSONObject().put("opened",true)}
                "share_file" -> {AppMedia(context).shareFile(files.resolve(body.getString("path")));JSONObject().put("opened",true)}
                else -> error("Unknown UI action")
            }
        }
        "ga-health" -> return withContext(Dispatchers.IO) {
            val phone = app.hoshino.harness.phone.PhoneController.of(context)
            val status = phone.handle(JSONObject().put("action", "status"))
            val power = context.getSystemService(android.os.PowerManager::class.java)
            JSONObject().put("phone", status)
                .put("rom", app.hoshino.harness.phone.RomFamily.current().label)
                .put("battery_exempt", power.isIgnoringBatteryOptimizations(context.packageName))
                .put("system_route", currentSystemAccess().name)
                .put("recent_crash_count", CrashRecorder.forAgent(context).length())
        }
        "self-status" -> return JSONObject().put("currentModel",routing.value.main?.modelId ?: "").put("provider",routing.value.main?.providerId ?: "").put("logs",JSONArray(runtime.state.value.logs))
            // m2.22：self_inspect 结果里带内核启动耗时与加速档（AI 可直接回答「内核为什么慢」）。
            .put("kernelStartup",KernelStartupInfo.forAgent(context,runtime))
            // m2.27：最近崩溃（filesDir/crash），AI 可直接读栈定位闪退。
            .put("recentCrashes",CrashRecorder.forAgent(context))
            // m2.27：悬浮层当前状态 + 最近 30 条事件（含形变帧耗时 morph out/in: frames/max/jank）。
            .put("overlay",JSONObject().put("phase",app.hoshino.harness.phone.PhoneCapsule.state?.phase?.name ?: "NotAttached").put("recent",JSONArray(app.hoshino.harness.phone.OverlayLog.snapshot().takeLast(30))))
        "self-changed" -> {scope.launch {runCatching {refreshControl()}};return JSONObject()}
        // m2.32：内核 reasoning_level 工具改推理等级 → 输入栏滑块跟着变（下一条消息起生效）。
        "reasoning-level" -> {val level=ReasoningEffort.parse(body.optString("level"))?:error("unknown reasoning level");ReasoningBus.emit(ReasoningBus.Change(body.getString("sessionId"),level));return JSONObject().put("ok",true)}
        // m2.32：Ultra 子代理进度 → 步骤流里的「子代理 · 名称」组（工具调用 id 换成本地步骤 id）。
        "subagent-progress" -> {val sid=body.getString("sessionId");val tool=calls["$sid:${body.optString("callId")}"]?:body.optString("callId");publish(UltraProgress.event(sid,tool,body));return JSONObject()}
        "bridge-v1" -> return try{m2.handle(body)}catch(failure:Exception){JSONObject().put("ok",false).put("error",vault.redact(failure.message.orEmpty()).take(1200).ifBlank{"原生能力执行失败"})}
        "question" -> {
            val sid=body.getString("sessionId");val id=UUID.randomUUID().toString();val answer=CompletableDeferred<String>();questions[id]=answer
            val options=body.optJSONArray("options")?:JSONArray()
            publish(HarnessEvent.QuestionAsked(sid,id,"需要你的输入",body.getString("question"),(0 until options.length()).map{QuestionOption(it.toString(),options.getString(it))},true));M2Notifications.question(context,sid,id,body.getString("question"))
            return try{val value=withTimeout(290000){answer.await()};publish(HarnessEvent.QuestionAnswered(sid,id,value));JSONObject().put("answer",value)}finally{questions.remove(id);M2Notifications.dismiss(context,id)}
        }
        "phone" -> return phoneControl.handle(body.put("sessionId",body.optString("sessionId").ifEmpty{activeSession}))
        "app-knowledge" -> return app.hoshino.harness.phone.AppKnowledge.handle(context,body)
        "notifications" -> return app.hoshino.harness.phone.AgentNotifications.handle(context,body)
        "data" -> return app.hoshino.harness.phone.AgentData.handle(context,body)
        "tuning-master" -> {
            val tuning = app.hoshino.harness.audio.TuningMaster.of(context)
            val action = body.getString("action")
            if (action == "status") return withContext(Dispatchers.Main) { tuning.result() }
            val session = body.getString("sessionId").also { check(it.isNotBlank()) }
            withContext(Dispatchers.Main) { tuning.applyIfDelegated(body) }?.let { return it }
            val change = withContext(Dispatchers.Main) { tuning.prepare(body) }
            val approved = requestApproval(JSONObject().put("sessionId", session)
                .put("tool", "audio_master_$action").put("command", "保存调音方案；音效已连接时同步应用")
                .put("arguments", JSONObject().put("anchors", change.curve.json())), forceOneShot = true)
            if (!approved.optBoolean("approved")) return JSONObject().put("saved", false).put("status", "未批准，调音方案未改变")
            return withContext(Dispatchers.Main) { tuning.apply(change) }
        }
        "workbench" -> return withContext(Dispatchers.IO) {
            LocalWorkbench.of(context).call(body.getString("action"), body)
        }
        "workflow-trigger" -> return withContext(Dispatchers.IO) {
            app.hoshino.harness.workbench.LocalTriggers.of(context).addWorkflow(body)
        }
        "mcp-config","mcp-secret","mcp-open-url" -> return mcpCallback(method,body)
        "connector-store" -> return withContext(Dispatchers.IO) {
            val store = app.hoshino.harness.connectors.ConnectorStore.of(context)
            when (body.optString("op")) {
                "list" -> JSONObject().put("items", store.list())
                "auth" -> store.requestAuth(body.getString("id"))
                else -> error("连接器操作无效")
            }
        }
        "mcp-wake-profile" -> return withContext(Dispatchers.IO) {
            JSONObject().put("value", mcpStore.secret(body.getString("server"), McpPreview.WAKE_PROFILE) ?: JSONObject.NULL)
        }
        "mcp-wake-progress" -> {
            McpPreview.wakeProgress(body.getString("server"), body.getString("phase"))
            return JSONObject().put("ok", true)
        }
        "mcp-live-source" -> {
            McpPreview.receiveSource(body)
            return JSONObject().put("ok", true)
        }
        "intents" -> return app.hoshino.harness.phone.AgentIntents.handle(context,body)
        "media" -> return app.hoshino.harness.phone.AgentMedia.handle(context,body)
        "location" -> return app.hoshino.harness.phone.AgentLocation.handle(context,body)
        "tweaks" -> return app.hoshino.harness.phone.AgentTweaks.handle(context,body)
        // m2.29：内核（AI 工具 / 未缓存的索引）请 App 下载；报错原样带回（含步骤与逐源记录）。
        "market-index" -> return marketIndexCallback(body)
        "market-fetch" -> return marketService.fetchPackage(body)
        "restart-after-turn" -> {restartAfter.add(body.getString("sessionId"));return JSONObject()}
        "context-notice" -> {contextNotice(body)?.let{publish(it)};return JSONObject()}
        "file-diff" -> {
            val before=body.optString("before","");val after=body.getString("after")
            val lines=before.lines().mapIndexed { i,line->DiffLine(DiffLineType.Remove,line,i+1,null) }+after.lines().mapIndexed{i,line->DiffLine(DiffLineType.Add,line,null,i+1)}
            publish(HarnessEvent.FileDiff(body.getString("sessionId"),body.getString("id"),body.getString("path"),lines));return JSONObject()
        }
    }
    if(method!="approve")error("手机能力即将支持")
    return requestApproval(body)
}
