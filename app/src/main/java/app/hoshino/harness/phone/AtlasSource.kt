package app.hoshino.harness.phone

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.res.XmlResourceParser
import android.os.Process
import org.xmlpull.v1.XmlPullParser

/** Android package visibility applies. No APK extraction, code loading or new package permissions. */
internal class AtlasSource(private val context:Context) {
    val pm=context.packageManager
    private val android="http://schemas.android.com/apk/res/android"
    private val launcher get()=context.getSystemService(LauncherApps::class.java)
    @Suppress("DEPRECATION")
    fun apps():Map<String,Long> = pm.getInstalledPackages(0).asSequence()
        .filter { it.packageName!=context.packageName && it.applicationInfo?.enabled==true }
        .associate { it.packageName to it.lastUpdateTime }
    @Suppress("DEPRECATION")
    fun updated(pkg:String):Long? = runCatching { pm.getPackageInfo(pkg,0).lastUpdateTime }.getOrNull()
    @Suppress("DEPRECATION")
    fun routes(pkg:String,stamp:Long):List<AtlasEntry> {
        val info = pm.getPackageInfo(pkg,PackageManager.GET_ACTIVITIES or PackageManager.GET_META_DATA)
        if (info.lastUpdateTime != stamp || pkg==context.packageName) return emptyList()
        val acts=info.activities.orEmpty().filter { visible(it) && it.packageName==pkg }.associateBy { it.name }
        if (acts.isEmpty()) return emptyList()
        val title=info.applicationInfo?.loadLabel(pm)?.toString()?.clean().orEmpty().ifBlank { pkg }
        val home=pm.getLaunchIntentForPackage(pkg)?.component?.className
        val routes=mutableListOf<AtlasEntry>()
        fun item(name:String,kind:String,label:String=title,action:String="",scheme:String="",host:String="",
                 path:String="",shortcut:String="",launchable:Boolean=false) {
            if (name !in acts || routes.size>=640) return
            routes+=AtlasEntry(pkg,stamp,label,name,kind,action.take(145),scheme.take(45),host.take(120),path.take(180),
                shortcut.take(128),launchable)
        }
        if (home!=null) item(home,"launcher",action=Intent.ACTION_MAIN,launchable=true)
        for (activity in acts.values.take(350)) {
            item(activity.name,"activity",activity.loadLabel(pm).toString().clean(),launchable=false)
        }
        runCatching {
            val other=context.createPackageContext(pkg,Context.CONTEXT_RESTRICTED)
            other.assets.openXmlResourceParser("AndroidManifest.xml").use { doc ->
                visit(doc,pkg) { name,f ->
                    if(name !in acts)return@visit
                    val allowed=Intent.CATEGORY_BROWSABLE in f.categories && Intent.CATEGORY_DEFAULT in f.categories
                    for (action in f.actions.take(15)) {
                        if (f.schemes.isEmpty()) {
                            val main = action==Intent.ACTION_MAIN && Intent.CATEGORY_LAUNCHER in f.categories
                            item(name,"filter",action=action,launchable=main)
                        } else for (scheme in f.schemes.take(12)) {
                            for (host in f.hosts.ifEmpty { setOf("") }.take(16)) {
                                item(name,"deeplink",action=action,scheme=scheme,host=host,path=f.path,
                                    launchable=allowed && action==Intent.ACTION_VIEW && AtlasEntry.schemeAllowed(scheme))
                            }
                        }
                    }
                }
            }
        }
        // Static shortcut metadata remains visible without the launcher role. Never parse private extras.
        for (a in acts.values) {
            if (a.metaData?.containsKey("android.app.shortcuts")!=true) continue
            runCatching { a.loadXmlMetaData(pm,"android.app.shortcuts")?.use { reader ->
                var events=0
                while (reader.next()!=XmlPullParser.END_DOCUMENT && events++<16000) {
                    if(reader.eventType!=XmlPullParser.START_TAG || reader.name!="shortcut" ||
                        !reader.getAttributeBooleanValue(android,"enabled",true)) continue
                    val id=reader.getAttributeValue(android,"shortcutId") ?: continue
                    val label=reader.getAttributeResourceValue(android,"shortcutShortLabel",0)
                    val shown=pm.getText(pkg,label,a.applicationInfo)?.toString()?.clean().orEmpty()
                    if (id.length in 1..128) item(a.name,"shortcut",shown.ifBlank {title},shortcut=id)
                }
            } }
        }
        for (s in shortcuts(pkg)) {
            val name=s.activity?.className ?: home ?: continue
            if (s.id.length in 1..128 && s.isEnabled && s.isDeclaredInManifest) {
                routes.removeAll { it.shortcut==s.id }
                item(name,"shortcut",s.shortLabel?.toString()?.clean() ?: title,shortcut=s.id,launchable=true)
            }
        }
        return routes.distinctBy { it.id }
    }
    fun shortcuts(pkg:String):List<ShortcutInfo> = runCatching {
        if(!launcher.hasShortcutHostPermission()) return emptyList()
        val query=LauncherApps.ShortcutQuery().setPackage(pkg)
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST)
        launcher.getShortcuts(query,Process.myUserHandle()).orEmpty()
    }.getOrDefault(emptyList())

    private class Filter {
        val categories=mutableSetOf<String>()
        val actions=mutableSetOf<String>()
        val schemes=mutableSetOf<String>()
        val hosts=mutableSetOf<String>()
        var path=""
    }

    private fun visit(reader:XmlResourceParser,pkg:String,accept:(String,Filter)->Unit) {
        var name:String?=null
        var f:Filter?=null
        var events=0
        fun attr(key:String)=reader.getAttributeValue(android,key)?.takeIf { !it.startsWith("@") && it.length<=255 }
        while(reader.next()!=XmlPullParser.END_DOCUMENT && events++<80000) {
            if(reader.eventType==XmlPullParser.START_TAG) when(reader.name) {
                "manifest" -> if(reader.getAttributeValue(null,"package")!=pkg) return
                "activity","activity-alias" -> name=attr("name")?.let {
                    if (it.startsWith(".")) pkg+it else if ('.' in it) it else pkg+"."+it
                }
                "intent-filter" -> if(name!=null) f=Filter()
                "action" -> attr("name")?.let { f?.actions?.add(it) }
                "category" -> attr("name")?.let { f?.categories?.add(it) }
                "data" -> {
                    attr("scheme")?.let { f?.schemes?.add(it) }
                    attr("host")?.let { f?.hosts?.add(it) }
                    (attr("path") ?: attr("pathPrefix"))?.let { if(it.matches(Regex("/[A-Za-z0-9_./-]{0,150}"))) f?.path=it }
                }
            }
            if(reader.eventType==XmlPullParser.END_TAG) when(reader.name) {
                "activity","activity-alias" -> { name=null; f=null }
                "intent-filter" -> { if(name!=null && f!=null) accept(name,f); f=null }
            }
        }
    }
    companion object {
        private fun String.clean()=filterNot { it.isISOControl() }.trim().take(96)
        fun visible(a:ActivityInfo)=a.exported && a.enabled && a.permission.isNullOrBlank() && a.applicationInfo?.enabled==true
    }
}
