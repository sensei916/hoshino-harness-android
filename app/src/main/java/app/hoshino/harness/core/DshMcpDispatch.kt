package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

private fun DshClientState.mcpRowsFrom(status:JSONObject?):List<McpServer>{
    val live=status?.optJSONArray("servers")?.let{a->(0 until a.length()).associate{a.getJSONObject(it).let{o->o.optString("name") to o}}}.orEmpty()
    return mcpStore.list().map{c->
        val o=live[c.name]
        val st=when{!c.enabled->McpStatus.Disabled;o==null->if(status==null)McpStatus.Offline else McpStatus.Connecting;else->when(o.optString("status")){"connected"->McpStatus.Connected;"connecting"->McpStatus.Connecting;"needs-auth"->McpStatus.NeedsAuth;"error"->McpStatus.Error;"disabled"->McpStatus.Disabled;else->McpStatus.Idle}}
        val tools=o?.optJSONArray("tools")?.let{a->(0 until a.length()).map{a.getJSONObject(it).let{t->McpTool(t.optString("name"),t.optString("description"),t.optBoolean("enabled",true))}}}.orEmpty()
        val logs=o?.optJSONArray("logs")?.let{a->(0 until a.length()).map{a.optString(it)}}.orEmpty()
        McpServer(c.name,c.name,if(c.stdio)McpTransport.Stdio else McpTransport.Http,c.target,"",!c.stdio&&mcpStore.hasOauthTokens(c.name),st,tools,
            kind=o?.optString("kind").orEmpty(),error=o?.optString("error").orEmpty(),enabled=c.enabled,trusted=c.trusted,logs=logs,serverInfo=o?.optString("server").orEmpty(),resources=o?.optInt("resources")?:0,prompts=o?.optInt("prompts")?:0)
    }
}

internal suspend fun DshClientState.refreshMcp(){
    val status=if(connection.value==ConnectionState.Connected)runCatching{m2Control("mcp",JSONObject().put("op","status"))}.getOrNull() else null
    mcpRows.value=mcpRowsFrom(status)
}

private suspend fun DshClientState.mcpReload(){if(connection.value==ConnectionState.Connected)runCatching{m2Control("mcp",JSONObject().put("op","reload"))};refreshMcp()}

internal suspend fun DshClientState.saveMcpServers(configs:List<app.hoshino.harness.mcp.McpServerConfig>){withContext(Dispatchers.IO){mcpStore.put(configs,keepUserFlags=false)};mcpReload()}

internal suspend fun DshClientState.upsertMcpServer(server:McpServer){val c=mcpStore.get(server.id)?:error("MCP 服务器不存在");saveMcpServers(listOf(c))}

internal suspend fun DshClientState.removeMcpServer(serverId:String){withContext(Dispatchers.IO){mcpStore.remove(serverId)};mcpReload()}

internal suspend fun DshClientState.setMcpToolEnabled(serverId:String,toolName:String,enabled:Boolean){withContext(Dispatchers.IO){mcpStore.update(serverId){c->c.copy(disabledTools=if(enabled)c.disabledTools-toolName else c.disabledTools+toolName)}};mcpReload()}

internal suspend fun DshClientState.setMcpTrusted(name:String,trusted:Boolean){withContext(Dispatchers.IO){mcpStore.update(name){it.copy(trusted=trusted)}};mcpReload()}

internal suspend fun DshClientState.setMcpEnabled(name:String,enabled:Boolean){withContext(Dispatchers.IO){mcpStore.update(name){it.copy(enabled=enabled)}};mcpReload()}

internal suspend fun DshClientState.mcpAction(name:String,op:String){check(connection.value==ConnectionState.Connected){"内核未连接"};m2Control("mcp",JSONObject().put("op",op).put("name",name));refreshMcp()}

/** 内核 → App：mcp-config（list/put/remove）、mcp-secret（OAuth 令牌等，加密存）、mcp-open-url（浏览器授权）。 */
internal suspend fun DshClientState.mcpCallback(method:String,body:JSONObject):JSONObject=withContext(Dispatchers.IO){
    when(method){
        "mcp-config" -> when(body.optString("op")){
            "list" -> app.hoshino.harness.mcp.McpConfig.toKernel(mcpStore.list().map{it})
            "directory" -> context.assets.open("mcp-directory.json").bufferedReader().use { JSONObject().put("entries", JSONArray(it.readText())) }
            "put" -> {val rows=body.optJSONArray("servers")?:JSONArray();val items=(0 until rows.length()).map{i->val o=rows.getJSONObject(i);app.hoshino.harness.mcp.McpConfig.fromEntry(o.optString("name"),kernelEntry(o))}
                // AI（内核 mcp_add）加的配置不能改信任：新服务器一律不信任，已有的保留用户的信任与停用工具。
                mcpStore.put(items.map{it.copy(trusted=false)},keepUserFlags=true);scope.launch{refreshMcp()};JSONObject().put("ok",true)}
            "remove" -> {mcpStore.remove(body.getString("name"));scope.launch{refreshMcp()};JSONObject().put("ok",true)}
            else -> error("unknown mcp-config op")
        }
        "mcp-secret" -> {val server=body.getString("server");val key=body.getString("key")
            when(body.optString("op")){"get"->JSONObject().put("value",mcpStore.secret(server,key)?:JSONObject.NULL);"put"->{mcpStore.putSecret(server,key,body.getString("value"));JSONObject()};else->{mcpStore.putSecret(server,key,null);JSONObject()}}}
        else -> {val url=body.getString("url");require(url.startsWith("https://")||url.startsWith("http://127.0.0.1")||url.startsWith("http://localhost")){"只打开 https 授权链接"}
            withContext(Dispatchers.Main){context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))};JSONObject().put("opened",true)}
    }
}

/** 内核 ServerConfig（transport/mode 字段）→ 通用 mcpServers 条目。 */
private fun DshClientState.kernelEntry(o:JSONObject):JSONObject{val e=JSONObject(o.toString());if(o.optString("transport")=="http"){e.remove("transport");o.optString("mode").takeIf{it=="sse"||it=="streamable"}?.let{e.put("type",if(it=="sse")"sse" else "http")}};if(o.optString("transport")=="stdio")e.remove("transport");if(o.has("enabled")&&!o.optBoolean("enabled"))e.put("disabled",true);return e}
