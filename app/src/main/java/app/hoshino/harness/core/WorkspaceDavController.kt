package app.hoshino.harness.core

import android.app.KeyguardManager
import android.content.*
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import androidx.core.content.ContextCompat
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** Transient native capability. The model may query redacted status only. No disk/clipboard/logs. */
class WorkspaceDavController(
    private val app: Context, private val scope: CoroutineScope,
    private val control: suspend (String,JSONObject)->JSONObject,
) {
    data class View(val port:Int=0,val count:Int=0,val writable:Boolean=false,val deadline:Long=0)
    private class Lease(val directory:String,val writable:Boolean,val id:String,val password:String,val until:Long)
    private class Proof(val op:String,val value:String,val expires:Long)
    private val random=SecureRandom()
    private val view=MutableStateFlow(View())
    val state=view.asStateFlow()
    private var lease:Lease?=null
    private var proof:Proof?=null
    private var timer:Job?=null
    private var registered=false
    private val receiver=object: BroadcastReceiver(){override fun onReceive(context:Context,intent:Intent){if(intent.action==Intent.ACTION_SCREEN_OFF)stop()}}
    private fun now()=SystemClock.elapsedRealtime()
    private fun secret()=Base64.encodeToString(ByteArray(32).also(random::nextBytes),Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    private fun unlocked()=runCatching{app.getSystemService(PowerManager::class.java).isInteractive && !app.getSystemService(KeyguardManager::class.java).isDeviceLocked}.getOrDefault(false)
    @Synchronized private fun grant(op:String)=secret().also{proof=Proof(op,it,now()+15_000)}
    @Synchronized private fun valid(id:String)=id.isNotEmpty() && lease?.let{it.id==id&&now()<it.until&&unlocked()}==true
    @Synchronized fun callback(method:String,body:JSONObject):JSONObject {
        if(method=="workspace-dav-active") return JSONObject().put("ok",valid(body.optString("id")))
        check(method=="workspace-dav-claim")
        val p=proof;val l=lease
        check(p!=null&&l!=null&&valid(l.id)&&p.op==body.optString("op")&&p.value==body.optString("proof")&&now()<p.expires){"需要新的机主授权"}
        proof=null
        return JSONObject().put("id",l.id).apply{if(p.op=="start"){put("directory",l.directory);put("write",l.writable);put("password",l.password)}}
    }
    @Synchronized fun showPassword():String=lease?.takeIf{valid(it.id)}?.password.orEmpty()
    suspend fun start(path:String,writable:Boolean){
        val prefix="/root/workspace/"
        require(path.startsWith(prefix)&&path.removePrefix(prefix).split('/').all{it.isNotBlank()&&!it.startsWith('.')}){"请选择工作区内的可见子目录"}
        val l=Lease(path.removePrefix(prefix),writable,secret(),secret(),now()+600_000)
        val r=synchronized(this){
            check(lease==null&&unlocked()){"请先停止现有挂载，并保持手机解锁"}
            lease=l
            try {
                ContextCompat.registerReceiver(app,receiver,IntentFilter(Intent.ACTION_SCREEN_OFF),ContextCompat.RECEIVER_NOT_EXPORTED);registered=true
                timer=scope.launch{delay(600_000);revoke(l.id)}
                grant("start")
            }catch(e:Exception){revoke(l.id);throw e}
        }
        try{
            val result=control("workspace-dav-start",JSONObject().put("proof",r))
            synchronized(this){
                check(valid(l.id)){"挂载已取消"}
                val port=result.getInt("port");check(port in 1..65535)
                view.value=View(port,result.getInt("count"),writable,l.until)
            }
        }catch(e:Throwable){revoke(l.id);throw e}
    }
    @Synchronized private fun revoke(expected:String?=null){
        val l=lease?:return
        if(expected!=null && expected!=l.id)return
        lease=null;proof=null;timer?.cancel();timer=null;view.value=View()
        if(registered){runCatching{app.unregisterReceiver(receiver)};registered=false}
        scope.launch{runCatching{control("workspace-dav-stop",JSONObject().put("id",l.id))}}
    }
    fun stop()=revoke()
    /** Owner selects a SAF destination. Never silently apply remote writes to the original directory. */
    suspend fun exportChanges(destination:Uri) = withContext(Dispatchers.IO){
        require(destination.scheme=="content"){"需要系统文件选择器选定的目标"}
        val (id,claim)=synchronized(this@WorkspaceDavController){
            val l=lease;check(l!=null && l.writable && valid(l.id)){"挂载已失效"};l.id to grant("export")
        }
        val entries=control("workspace-dav-export",JSONObject().put("proof",claim)).getJSONArray("changes")
        check(entries.length() in 1..256){"没有需要导出的更改"}
        val seen=mutableSetOf<String>();var total=0
        val rows=(0 until entries.length()).map{i->
            val row=entries.getJSONObject(i);val path=row.getString("path")
            check(path.length<=1400 && path.split('/').let{it.size<=8 && it.all{s->s.isNotBlank()&&s.length<=160&&!s.startsWith('.')&&!s.contains('\\')&&!s.contains(':')&&s.none{c->c.code<32}}} && seen.add(path))
            val data=if(row.isNull("data"))null else {
                val raw=row.getString("data");check(raw.length<=2_796_204)
                Base64.decode(raw,Base64.DEFAULT).also{check(it.size<=2_097_152);total+=it.size;check(total<=8_388_608)}
            }
            path to data
        }
        check(valid(id)){"挂载已失效"}
        val staged=java.io.ByteArrayOutputStream()
        ZipOutputStream(staged).use{zip->
            for((path,data) in rows){check(valid(id)){"挂载已失效"};zip.putNextEntry(ZipEntry(if(data==null)"$path/" else path));if(data!=null)zip.write(data);zip.closeEntry()}
        }
        check(valid(id)){"挂载已失效"}
        checkNotNull(app.contentResolver.openOutputStream(destination,"wt")).use{out->staged.writeTo(out)}
        rows.size
    }
}
