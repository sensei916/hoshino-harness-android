package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * m2.9: an empty tool selection is written as "no tools field" (= every tool, including ones added later such as
 * phone_*). Writing `"tools": []` used to disable every tool for an edited or copied preset. Only chat keeps [].
 */
internal fun DshClientState.presetRow(preset:AgentPreset):JSONObject=PresetRows.row(preset)

internal suspend fun DshClientState.deletePreset(presetId:String){val current=m2Control("config",JSONObject().put("name","modes.json"));val rows=current.optJSONArray("modes")?:JSONArray();val next=JSONArray();for(i in 0 until rows.length()){val row=rows.getJSONObject(i);if(row.optString("id")!=presetId)next.put(row)};m2Control("config",JSONObject().put("name","modes.json").put("value",JSONObject().put("modes",next)));refreshControl()}

internal suspend fun DshClientState.refreshControl() {
    val state=control("inspect");val manifest=state.optJSONObject("manifest")
    val built=manifest?.optJSONArray("plugins")?.dshEventRows().orEmpty().map{row->Plugin(row.getString("id"),row.getString("id"),row.optString("name"),"0.4.0-rc.1",true,PluginSource.BuiltIn,PluginCategory.Tool,"Cordis · "+row.optString("source"))}
    val user=state.getJSONArray("plugins").dshEventRows().map{row->Plugin(row.getString("id"),row.getString("id"),"用户 Cordis 插件","0.1.0",row.getBoolean("enabled"),PluginSource.Local,PluginCategory.Tool,if(row.optBoolean("invalid"))"加载失败，请回滚" else "可热加载的用户工具")}
    pluginRows.value=built+user
    skillRows.value=state.getJSONArray("skills").dshEventRows().map{row->Skill(row.getString("name"),row.getString("name"),row.optString("description"),true,row.optString("source"),"")}
    inspectorRows.value=listOf(InspectorNode("dsh","Cordis","就绪",pluginRows.value.map{InspectorNode(it.id,it.pkg,if(it.enabled)"已挂载" else "已停用")}))
    val overrides=control("ui-read")
    val parsed=runCatching { check(overrides.optBoolean("valid",true));parseUiCustomization(overrides.getJSONObject("value")) }
    uiCustomization.value=parsed.getOrDefault(UiCustomization())
    uiCustomizationError.value=if(parsed.isFailure)"UI 覆盖配置无效，已恢复原始界面；可在内核设置中回滚" else overrides.optJSONObject("slotErrors")?.takeIf{it.length()>0}?.let{"部分 slot 已恢复默认组件："+it.toString().take(2000)}
    runCatching{val config=m2Control("state");presets.value=config.getJSONArray("modes").dshEventRows().map{r->AgentPreset(r.getString("id"),r.optString("name",r.getString("id")),r.optString("description"),r.getString("id") in setOf("chat","standard","plan","ask","research","review","goal","auto","orchestrator"),r.optString("systemPrompt"),r.optJSONArray("tools")?.let{a->(0 until a.length()).map{a.getString(it)}}.orEmpty(),null,if(r.optBoolean("readOnly"))PermissionTier.ReadOnly else PermissionTier.WorkspaceWrite)};val prefs=config.optJSONObject("configuration")?.optJSONObject("preferences.json");if(parsed.isSuccess&&!uiCustomization.value.raw.has("process")){uiCustomization.value=uiCustomization.value.copy(raw=JSONObject(uiCustomization.value.raw.toString()).put("process",JSONObject().put("display",prefs?.optString("process","collapsed")?:"collapsed").put("types",prefs?.optJSONObject("typeDefaults")?:JSONObject())))}}
    M2SafeMode.ready(context)
}

private fun DshClientState.parseUiCustomization(value:JSONObject):UiCustomization {
    fun scale(key:String)=if(value.has(key))value.getDouble(key).also{require(it.isFinite() && it in 0.8..1.5)}.toFloat() else null
    val accent=value.optString("accent").takeIf{it.isNotBlank()}?.also{require(it.matches(Regex("#[a-fA-F0-9]{6}")))}
    return UiCustomization(accent,scale("bodyScale"),scale("codeScale"),value.optString("tagline").takeIf{it.isNotBlank()},
        value.optJSONArray("capsules")?.dshEventRows()?.map{UiCapsule(it.getString("label"),it.getString("prompt"))},
        value.optJSONArray("commands")?.dshEventRows().orEmpty().map{UiCommand("/"+it.getString("name"),it.getString("description"),it.getString("prompt"))},
        value.optJSONArray("sidebar")?.dshEventRows().orEmpty().map{UiSidebarEntry(it.getString("route"),it.getBoolean("visible"))},value)
}

internal suspend fun DshClientState.configurationSnapshots():List<String> {
    val rows=control("snapshots").getJSONArray("items");return (0 until rows.length()).map{rows.getString(it)}
}

internal suspend fun DshClientState.rollbackConfiguration(snapshotId:String) {control("rollback",JSONObject().put("id",snapshotId));refreshControl()}

internal suspend fun DshClientState.setPluginEnabled(pluginId:String,enabled:Boolean) {require(plugins.value.none{it.id==pluginId && it.source==PluginSource.BuiltIn}){"内置依赖请通过源码组合替换"};control("enable-plugin",JSONObject().put("id",pluginId).put("enabled",enabled));refreshControl()}

internal suspend fun DshClientState.removePlugin(pluginId:String) {require(plugins.value.none{it.id==pluginId && it.source==PluginSource.BuiltIn});control("remove-plugin",JSONObject().put("id",pluginId));refreshControl()}

internal suspend fun DshClientState.installPluginFromGit(spec:String):Result<Plugin> = runCatching{val result=m2Control("install-plugin",JSONObject().put("spec",spec));check(result.optBoolean("ok")){result.optString("error","插件安装失败")+"\n"+result.optString("detail")};val id=result.getString("id");control("reload",JSONObject().put("plugin",id));refreshControl();plugins.value.first{it.id==id}}

internal suspend fun DshClientState.linkLocalPlugin(path:String):Result<Plugin> = installPluginFromGit(path)

internal suspend fun DshClientState.market(op:String,args:JSONObject):JSONObject{
    val request=JSONObject(args.toString()).put("op",op)
    // 刷新：App 先强制重新下载索引，内核再读文件（内核自己 30 分钟缓存）。
    if(request.optBoolean("refresh")&&request.optString("url").isNotBlank()){
        val got=marketService.fetchIndex(request.getString("url"),force=true)
        m2Control("market",JSONObject().put("op","load-file").put("url",request.getString("url")).put("file",got.rel));request.remove("refresh")
        return m2Control("market",request).put("stale",got.stale).put("indexHost",got.host)
    }
    return m2Control("market",request)
}

internal suspend fun DshClientState.marketIndexCallback(body:JSONObject):JSONObject{val got=marketService.fetchIndex(body.getString("url"));return JSONObject().put("file",got.rel).put("stale",got.stale).put("host",got.host)}

internal suspend fun DshClientState.installFromMarket(source:String,name:String,version:String?,force:Boolean):Result<Plugin> = runCatching{
    val task=app.hoshino.harness.market.MarketActivity
    try{
        task.set(app.hoshino.harness.market.MarketTask(name,app.hoshino.harness.market.MarketTask.Phase.Resolving))
        val spec=market("resolve",JSONObject().put("url",source).put("name",name).put("force",force).apply{if(version!=null)put("version",version)})
        val got=marketService.fetchPackage(spec)
        val args=JSONObject(spec.toString());got.keys().forEach{args.put(it,got.get(it))};args.put("source",source)
        val result=market("install-archive",args)
        check(result.optBoolean("ok")){"【${result.optString("step","安装")}】"+result.optString("error","插件安装失败")+result.optString("detail").takeIf{it.isNotBlank()}?.let{"\n"+it.takeLast(1200)}.orEmpty()}
        val id=result.getString("id");control("reload",JSONObject().put("plugin",id));refreshControl()
        task.set(app.hoshino.harness.market.MarketTask(name,app.hoshino.harness.market.MarketTask.Phase.Done))
        plugins.value.firstOrNull{it.id==id}?:error("已安装，但内核未能加载 $id；可在已安装中查看或移除")
    }catch(e:Exception){task.set(app.hoshino.harness.market.MarketTask(name,app.hoshino.harness.market.MarketTask.Phase.Failed,error=vault.redact(e.message.orEmpty())));throw e}
}

internal suspend fun DshClientState.uninstallFromMarket(name:String):Result<Unit> = runCatching{
    val id=name.removePrefix("@").replace(Regex("[^a-zA-Z0-9-]"),"-").lowercase()
    if(plugins.value.any{it.id==id})removePlugin(id)
    market("forget",JSONObject().put("name",name));app.hoshino.harness.market.MarketActivity.clear(name);refreshControl()
}

internal suspend fun DshClientState.marketReadme(name:String):String? = marketService.readme(name)

internal suspend fun DshClientState.installPluginFromZip(archive:java.io.File,name:String):Result<Plugin> = runCatching{
    val id=java.util.UUID.randomUUID().toString();val root=java.io.File(context.filesDir,"hoshino/plugin-sources/$id").also{it.mkdirs()}.canonicalFile
    try{
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){java.util.zip.ZipFile(archive).use{zip->var total=0L;var count=0
            for(entry in zip.entries()){count++;check(count<=20000){"ZIP 文件过多"};val n=entry.name;if(n.startsWith("__MACOSX/"))continue
                require(!n.contains('\\')&&!n.startsWith("/")&&n.split('/').none{it==".."}){"ZIP 含不安全路径：$n"}
                val dest=java.io.File(root,n).canonicalFile;require(dest.path.startsWith(root.path+java.io.File.separator)){"ZIP 含不安全路径：$n"}
                if(entry.isDirectory){dest.mkdirs();continue};dest.parentFile!!.mkdirs()
                zip.getInputStream(entry).use{input->dest.outputStream().use{out->val b=ByteArray(65536);while(true){val r=input.read(b);if(r<0)break;total+=r;check(total<=256L*1024*1024){"插件解压后超过 256 MiB"};out.write(b,0,r)}}}}}}
        val result=m2Control("install-plugin-zip",JSONObject().put("dir","plugin-sources/$id").put("name",name))
        check(result.optBoolean("ok")){result.optString("error","插件安装失败")+"\n"+result.optString("detail")}
        val pid=result.getString("id");control("reload",JSONObject().put("plugin",pid));refreshControl();plugins.value.first{it.id==pid}
    }catch(e:Exception){root.deleteRecursively();throw e}finally{archive.delete()}
}

internal suspend fun DshClientState.readPluginConfig(pluginId:String)=control("config-read",JSONObject().put("path","plugins/$pluginId/config.json")).getString("content")

internal suspend fun DshClientState.writePluginConfig(pluginId:String,content:String) {control("config-write",JSONObject().put("path","plugins/$pluginId/config.json").put("content",content));control("reload",JSONObject().put("plugin",pluginId));refreshControl()}

internal suspend fun DshClientState.createSkill(name:String,description:String,content:String) {control("create-skill",JSONObject().put("name",name).put("description",description).put("content",content));refreshControl()}

internal suspend fun DshClientState.resolveDiff(sessionId:String,diffId:String,accept:Boolean) {control("resolve-diff",JSONObject().put("sessionId",sessionId).put("id",diffId).put("accept",accept));publish(HarnessEvent.DiffResolved(sessionId,diffId,if(accept)DiffState.Accepted else DiffState.Reverted))}

internal suspend fun DshClientState.addWorkspace(name:String,path:String):Workspace {
    val file=files.resolve(path);if(!file.exists())files.createDirectory(path);check(file.isDirectory)
    val public=files.publicPath(file);val result=api().rpc("workspace/create",JSONObject().put("path",public))
    val registered=result.getJSONObject("workspace")
    val id=registered.getString("workspaceId")
    val renamed=api().rpc("workspace/rename",JSONObject().put("workspaceId",id).put("title",name)).getJSONObject("workspace")
    val row=Workspace(id,renamed.getString("title"),renamed.getString("path"));workspaceRows.update{it.filterNot{old->old.id==id}+row};return row
}

internal suspend fun DshClientState.searchWorkspaceFiles(workspaceId:String,query:String)=files.search(query)

internal suspend fun DshClientState.setArchived(sessionId:String,archived:Boolean) {api().rpc(if(archived)"workspace/archiveSession" else "workspace/unarchiveSession",JSONObject().put("sessionId",sessionId));metadata.edit().putBoolean("archived:$sessionId",archived).apply();sessionRows.update{list->list.map{if(it.id==sessionId)it.copy(archived=archived) else it}};if(archived)savePin(sessionId,false)}
