package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.util.UUID

internal suspend fun DshClientState.openTerminal():String {
    val sid=activeSession.takeIf{sessionRows.value.any{row->row.id==it}} ?: createSession("ws-default","standard",PermissionTier.WorkspaceWrite).id
    check(sessionRows.value.first{it.id==sid}.tier!=PermissionTier.ReadOnly){"只读会话不允许启动 shell"}
    val id=UUID.randomUUID().toString();val client=api()
    client.rpcArgs("terminal/create",JSONObject().put("agentId",sid).put("request",JSONObject().put("id",id).put("cols",80).put("rows",24)))
    terminalOwners[id]=sid;terminalSequences[id]=0;terminalRows.update{it+TerminalSession(id,"bash",emptyList())}
    client.openNamedStream("terminal:$id","terminal/attach",JSONObject().put("agentId",sid).put("id",id));return id
}

internal suspend fun DshClientState.closeTerminal(terminalId:String) {
    val sid=terminalOwners.remove(terminalId)
    if(sid!=null){api().cancelStream("terminal:$terminalId");api().rpcArgs("terminal/close",JSONObject().put("agentId",sid).put("id",terminalId))}
    terminalSequences.remove(terminalId);terminalWritable.remove(terminalId);terminalRows.update{it.filterNot{row->row.id==terminalId}}
}

internal suspend fun DshClientState.terminalInput(terminalId:String,input:String) {
    val sid=terminalOwners[terminalId] ?: error("Agent 日志只读")
    check(sessionRows.value.firstOrNull{it.id==sid}?.tier!=PermissionTier.ReadOnly){"只读会话"}
    withTimeout(15000){while(terminalWritable[terminalId]!=true)delay(20)}
    val data=when(input){"^C"->"\u0003";"\t","\u001b","\u001b[A","\u001b[B"->input;else->input+"\r"}
    require(data.toByteArray().size<=16000){"单次输入过长"}
    val sequence=terminalSequences.compute(terminalId){_,old->(old ?: 0)+1}!!
    api().streamInput("terminal:$terminalId",JSONObject().put("type","write").put("sequence",sequence).put("data",data))
}

internal fun DshClientState.acceptTerminal(id:String,frame:JSONObject) {
    when(frame.optString("type")) {
        "snapshot"->{terminalWritable[id]=frame.optBoolean("writable");terminalRows.update{list->list.map{if(it.id==id)it.copy(lines=listOf(TerminalLine(frame.getString("screen"),TerminalStream.Output))) else it}}}
        "output"->terminalRows.update{list->list.map{if(it.id==id)it.copy(lines=(it.lines+TerminalLine(frame.getString("data"),TerminalStream.Output)).takeLast(2000)) else it}}
        "state"->{terminalWritable[id]=frame.optBoolean("writable");val info=frame.getJSONObject("info");if(info.optString("state")!="running")terminalRows.update{list->list.map{if(it.id==id)it.copy(title="bash · ${info.optString("state")}") else it}}}
        "ack"->if(frame.has("refusal"))terminalWritable[id]=false
    }
}

internal fun DshClientState.appendAgentTerminal(sid:String,text:String,stream:TerminalStream) {val id="agent:$sid";terminalRows.update{list->val row=list.firstOrNull{it.id==id} ?: TerminalSession(id,"Agent · 只读",emptyList());list.filterNot{it.id==id}+row.copy(lines=(row.lines+TerminalLine(vault.redact(text),stream)).takeLast(2000))}}

internal fun DshClientState.drainHousekeeping(){while(true){val task=housekeeping.poll()?:break;runCatching{task()}}}

internal fun DshClientState.forgetSession(sid:String){squadBoundaries.remove(sid);seen.remove(sid);live.remove(sid);tokenTurns.remove(sid);calls.keys.removeAll{it.startsWith("$sid:")}}
