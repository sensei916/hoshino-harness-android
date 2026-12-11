package app.hoshino.harness.core

import org.json.JSONObject

data class StudioChoice(val id:String,val name:String,val primary:ModelRef?,val reasoning:String)
internal fun studioRows(raw:JSONObject):List<StudioChoice>{
    val rows=raw.optJSONArray("profiles")?:return emptyList()
    return (0 until minOf(rows.length(),256)).mapNotNull { n->
        val v=rows.optJSONObject(n)?:return@mapNotNull null
        val key=v.optString("id").takeIf{it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,95}"))}?:return@mapNotNull null
        val name=v.optString("name").take(80).takeIf{it.isNotBlank()}?:return@mapNotNull null
        val primary=v.optJSONObject("primary")?.let{ModelRef(it.getString("providerId"),it.getString("modelId"))}
        StudioChoice(key,name,primary,v.optString("reasoning"))
    }
}
internal suspend fun readStudioChoices(client:HarnessClient):List<StudioChoice>{
    if(client !is DshHarnessClient || client.connection.value!=ConnectionState.Connected)return emptyList()
    return studioRows(client.control("custom-ai",JSONObject().put("op","list")))
}

/** Typed/owner-picked @name only at a token boundary: not email, filenames or half of a longer alias. */
internal fun studioMention(text:String,choices:List<StudioChoice>,selected:StudioChoice?=null):StudioChoice? {
    fun matched(c:StudioChoice):Boolean = Regex("(?<!\\S)@"+Regex.escape(c.name)+"(?=$|[\\s，。！？、,:：;；])").containsMatchIn(text)
    if(selected!=null && matched(selected))return selected
    return choices.filter(::matched).distinctBy{it.id}.singleOrNull()
}
internal fun studioProposalReference(raw:String):String?=runCatching{
    if(raw.length !in 1..65536)return null
    val q=JSONObject(raw)
    if(q.optString("kind")!="custom_ai_patch" || q.optInt("base")<1 || (q.optJSONArray("changes")?.length()?:0)<1)return null
    val id=q.getString("id");val key=q.getString("key")
    require(id.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,95}")) && key.matches(Regex("[a-fA-F0-9-]{36}")))
    id+":"+key
}.getOrNull()
