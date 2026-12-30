package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

internal fun DshClientState.releaseSession(sessionId:String){
    liveCardCalls.forget(sessionId)
    released.add(sessionId)
    callTurn.keys.removeIf{it.startsWith("$sessionId:")}
    if(sessionId!=preferredSessionId)cachedRecords.remove(sessionId)
    housekeeping.add{if(sessionId in released)forgetSession(sessionId)}
    if(runtime.state.value.phase=="已连接")scope.launch{runCatching{withTimeout(5000){api()}.cancelStream("session:$sessionId")}}
}

internal fun DshClientState.retainSession(sessionId:String){
    if(!released.remove(sessionId))return
    housekeeping.add{forgetSession(sessionId)}
    // 先取消再订阅，确保内核重新发送完整快照。
    if(runtime.state.value.phase=="已连接")scope.launch{runCatching{val client=withTimeout(5000){api()};client.cancelStream("session:$sessionId");client.follow(sessionId)}}
}

internal fun DshClientState.activateSession(sessionId:String){retainSession(sessionId);activateSessionInternal(sessionId)}

internal suspend fun DshClientState.publishDeliveries(sid:String){for(file in m2.deliveries.value)if(file.sessionId==sid)publish(HarnessEvent.FileDelivered(sid,file))}

/** 在 dsh 会话日志里找到这次调用的 tool/result，把完整文本写入可分享的缓存文件。 */
internal suspend fun DshClientState.fullToolOutput(sessionId:String,callId:String):java.io.File?=withContext(Dispatchers.IO){
    val root=java.io.File(context.filesDir,"dsh-home/sessions");if(!root.isDirectory)return@withContext null
    val log=root.walkTopDown().filter{it.isFile&&it.name.matches(Regex("session(?:\\.v[0-9]+)?\\.jsonl"))}.filter{f->runCatching{f.bufferedReader().use{JSONObject(it.readLine()?:"{}").optString("id")==sessionId}}.getOrDefault(false)}
        .maxByOrNull{Regex("\\.v([0-9]+)\\.").find(it.name)?.groupValues?.get(1)?.toIntOrNull()?:0}?:return@withContext null
    var text:String?=null
    log.bufferedReader().useLines{lines->for(line in lines){if(!line.contains(callId)||!line.contains("tool/result"))continue;val raw=runCatching{JSONObject(line)}.getOrNull()?:continue;val e=raw.optJSONObject("event")?:raw;if(e.optString("type")!="tool/result")continue;val message=e.optJSONObject("data")?.optJSONObject("message")?:continue;if(message.optString("toolCallId")!=callId)continue;text=content(message.optJSONArray("content"),"text")}}
    val value=text?:return@withContext null
    val dir=java.io.File(context.cacheDir,"share").apply{mkdirs()}
    dir.listFiles{f->f.name.startsWith("full-output-")}?.sortedByDescending{it.lastModified()}?.drop(4)?.forEach{it.delete()}
    java.io.File(dir,"full-output-${callId.filter{it.isLetterOrDigit()}.take(40)}.txt").also{it.writeText(value)}
}
