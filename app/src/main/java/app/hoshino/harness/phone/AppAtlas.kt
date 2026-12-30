package app.hoshino.harness.phone

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.Cursor
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class AtlasEntry(val pkg:String,val updated:Long,val label:String,val name:String,val kind:String,val action:String="",
        val scheme:String="",val host:String="",val path:String="",val shortcut:String="",val launchable:Boolean=false) {
    val id=HybridLocator.hash(listOf(pkg,updated,name,kind,action,scheme,host,path,shortcut).joinToString("\u0000")).take(26)
    fun json()=JSONObject().put("id",id).put("app",pkg).put("label",label).put("component",name)
        .put("kind",kind).put("action",action).put("scheme",scheme).put("host",host).put("path_hint",path)
        .put("routable",launchable)
    companion object {
        private val reserved=setOf("file","content","data","javascript","intent","android-app","android.resource",
            "package","market","tel","sms","mms","mailto","geo","blob","about")
        fun schemeAllowed(s:String)=s.matches(Regex("[a-z][a-z0-9+.\\-]{0,44}")) && s !in reserved
    }
}

/** Locally indexed declarations visible to this app. User-provided URLs and shortcut arguments are never stored. */
internal class AppAtlas private constructor(ctx:Context):SQLiteOpenHelper(ctx,"intent-atlas-v1.db",null,1) {
    private val source=AtlasSource(ctx)
    private var checkedAt:Long?=null

    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE apps(pkg TEXT PRIMARY KEY,updated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE routes(id TEXT PRIMARY KEY,pkg TEXT,updated INTEGER,label TEXT,component TEXT,kind TEXT,"+
            "action TEXT,scheme TEXT,host TEXT,path TEXT,shortcut TEXT,routable INTEGER,search TEXT)")
        db.execSQL("CREATE INDEX by_app ON routes(pkg,kind)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unrecognized app index")
    private fun row(c:Cursor)=AtlasEntry(c.getString(1),c.getLong(2),c.getString(3),c.getString(4),c.getString(5),
        c.getString(6),c.getString(7),c.getString(8),c.getString(9),c.getString(10),c.getInt(11)==1)
    @Synchronized internal fun replace(pkg:String,stamp:Long?,entries:List<AtlasEntry>) {
        val db=writableDatabase
        db.beginTransaction()
        try {
            db.delete("routes","pkg=?",arrayOf(pkg))
            db.delete("apps","pkg=?",arrayOf(pkg))
            if(stamp!=null) db.execSQL("INSERT INTO apps VALUES(?,?)",arrayOf(pkg,stamp))
            for(v in entries) {
                require(v.pkg==pkg && stamp==v.updated)
                val hay=listOf(pkg,v.label,v.name,v.action,v.scheme,v.host,v.path).joinToString(" ").lowercase()
                db.execSQL("INSERT OR REPLACE INTO routes VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf(v.id,pkg,v.updated,v.label,v.name,v.kind,v.action,v.scheme,v.host,v.path,v.shortcut,
                        if (v.launchable) 1 else 0,hay))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    @Synchronized private fun refresh(force:Boolean) {
        val now=SystemClock.elapsedRealtime()
        if(!force && checkedAt?.let { now-it in 0..120000 }==true) return
        val old=mutableMapOf<String,Long>()
        readableDatabase.rawQuery("SELECT pkg,updated FROM apps",null).use { while (it.moveToNext()) old[it.getString(0)]=it.getLong(1) }
        val apps=source.apps()
        for(pkg in old.keys-apps.keys) replace(pkg,null,emptyList())
        for((pkg,stamp) in apps) {
            if(!force && old[pkg]==stamp) continue
            val rows=try { source.routes(pkg,stamp) } catch(_:Exception){ replace(pkg,null,emptyList());continue }
            replace(pkg,stamp,rows)
        }
        checkedAt=SystemClock.elapsedRealtime()
    }
    fun search(needle:String,kind:String="",n:Int=20,pkg:String=""):List<AtlasEntry> {
        require(needle.length<=110 && kind in setOf("","launcher","activity","deeplink","shortcut","filter") && pkg.length<=228)
        return readableDatabase.rawQuery("SELECT * FROM routes WHERE (?='' OR pkg=?) AND (?='' OR kind=?) AND instr(search,?)>0 "+
            "ORDER BY routable DESC, CASE kind WHEN 'launcher' THEN 0 WHEN 'shortcut' THEN 1 WHEN 'deeplink' THEN 2 ELSE 3 END,label,id LIMIT ?",
            arrayOf(pkg,pkg,kind,kind,needle.lowercase(),n.coerceIn(1,40).toString())).use {
                buildList { while (it.moveToNext()) add(row(it)) }
            }
    }
    fun lookup(id:String):AtlasEntry? {
        require(id.matches(Regex("[A-Za-z0-9_-]{26}")))
        return readableDatabase.rawQuery("SELECT * FROM routes WHERE id=?",arrayOf(id)).use {
            if (it.moveToNext()) row(it) else null
        }
    }
    fun query(req:JSONObject):JSONObject {
        val start=SystemClock.elapsedRealtimeNanos()
        refresh(req.optBoolean("refresh",false))
        val ready=SystemClock.elapsedRealtimeNanos()
        val rows=search(req.optString("query").trim(),req.optString("kind"),req.optInt("limit",20),req.optString("package"))
        return JSONObject().put("ok",true).put("visibility","android_package_visibility")
            .put("routes",JSONArray(rows.map { it.json() })).put("refresh_ms",(ready-start)/1e6)
            .put("query_ms",(SystemClock.elapsedRealtimeNanos()-ready)/1e6)
    }
    fun resolve(id:String,url:String):AtlasLaunch {
        val entry=lookup(id) ?: throw PhoneUnavailable("atlas_missing","该入口不存在，请刷新应用索引")
        if(!entry.launchable || source.updated(entry.pkg)!=entry.updated) throw PhoneUnavailable("atlas_stale","入口已变更或不可用，请重新查询")
        return AtlasLaunch(entry,url).also { it.validate() }
    }
    companion object {
        @Volatile private var current:AppAtlas?=null
        fun of(ctx:Context)=current ?: synchronized(this) { current ?: AppAtlas(ctx.applicationContext).also { current=it } }
        internal fun isolated(ctx:Context)=AppAtlas(ctx)
    }
}

internal suspend fun PhoneLane.atlas(body:JSONObject)=withContext(Dispatchers.IO) {
    AppAtlas.of(context).query(body)
}
