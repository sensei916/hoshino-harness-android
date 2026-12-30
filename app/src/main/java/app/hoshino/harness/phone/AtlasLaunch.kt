package app.hoshino.harness.phone

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI

/** Readonly launch description resolved from SQLite. Caller arguments cannot supply an Intent or extras. */
class AtlasLaunch internal constructor(internal val entry:AtlasEntry,private val link:String) {
    override fun toString()="AtlasLaunch("+entry.kind+")"

    internal fun validate() {
        if(!entry.launchable || entry.kind !in setOf("launcher","filter","deeplink","shortcut"))
            throw PhoneUnavailable("atlas_inactive","入口未公开或系统未允许")
        if (entry.kind!="deeplink") {
            if(link.isNotBlank()) throw PhoneUnavailable("atlas_url","普通应用入口不能附带网址")
            return
        }
        if(!accepts(entry,link)) throw PhoneUnavailable("atlas_url","请使用匹配入口的公开链接，不能包含用户信息、查询参数或片段")
    }

    @Suppress("DEPRECATION")
    internal fun launch(context:Context,id:Int):Int {
        if(id<=0 || entry.pkg==context.packageName) return 4
        return try {
            validate()
            val source=AtlasSource(context)
            if (source.updated(entry.pkg)!=entry.updated) return 2
            val component=ComponentName(entry.pkg,entry.name)
            val info=source.pm.getActivityInfo(component,0)
            if(!AtlasSource.visible(info)) return 4
            val options=ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle()
            if(entry.kind=="shortcut") {
                val shortcut=source.shortcuts(entry.pkg).singleOrNull { it.isEnabled && it.isDeclaredInManifest &&
                    it.activity==component && it.id==entry.shortcut } ?: return 4
                context.getSystemService(LauncherApps::class.java).startShortcut(shortcut,null,options)
            } else {
                val deep=entry.kind=="deeplink"
                val intent=if(deep) Intent(Intent.ACTION_VIEW,Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)
                    else Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                intent.setPackage(entry.pkg)
                val flags=if(deep) PackageManager.MATCH_DEFAULT_ONLY else 0
                if (source.pm.queryIntentActivities(intent,flags).none { it.activityInfo?.name==entry.name &&
                        it.activityInfo?.packageName==entry.pkg && AtlasSource.visible(it.activityInfo) }) return 4
                intent.component=component
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent,options)
            }
            0
        } catch(_:Exception) { 4 }
    }

    companion object {
        internal fun accepts(entry:AtlasEntry,url:String):Boolean {
            if(entry.action!=Intent.ACTION_VIEW || !AtlasEntry.schemeAllowed(entry.scheme) || url.length !in 5..640 ||
                url.any { it.isWhitespace() || it.isISOControl() || it=='\\' } ||
                Regex("(?i)%(0[0-9a-f]|1[0-9a-f]|7f|25|2e|2f|5c|3f|23|40)").containsMatchIn(url)) return false
            val parsed=runCatching { URI(url) }.getOrNull() ?: return false
            val host=parsed.host?.lowercase() ?: return false
            if (parsed.isOpaque || parsed.scheme!=entry.scheme || parsed.userInfo!=null || parsed.fragment!=null ||
                parsed.query!=null || parsed.port!=-1 || parsed.normalize()!=parsed || parsed.path.orEmpty().startsWith("//")) return false
            val pattern=entry.host.lowercase()
            if(pattern.isEmpty()) return entry.scheme!="http" && entry.scheme!="https"
            return if (pattern.startsWith("*.")) host.endsWith(pattern.substring(1)) else pattern==host
        }
    }
}

internal suspend fun PhoneLane.routeSteps(body:JSONObject,steps:List<PhoneStep>):List<PhoneStep> {
    if(!body.has("atlas_id")) return steps
    val one=steps.singleOrNull()
    if(one==null || one.kind!=StepKind.open_app || one.cold || body.has("program"))
        throw PhoneUnavailable("atlas_shape","直达入口必须单独启动")
    val route=withContext(Dispatchers.IO) {
        AppAtlas.of(context).resolve(body.getString("atlas_id"),body.optString("atlas_uri"))
    }
    if(one.app!=route.entry.pkg) throw PhoneUnavailable("atlas_package","目标应用已变化")
    return listOf(one.copy(atlas=route))
}
