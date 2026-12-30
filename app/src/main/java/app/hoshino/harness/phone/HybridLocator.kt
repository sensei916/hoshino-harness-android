package app.hoshino.harness.phone

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import app.hoshino.harness.phone.ocr.OcrLine
import app.hoshino.harness.phone.ocr.PhoneOcr
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** Read-only. This tool never injects a gesture. Image export is opt-in and bound to a specific observation. */
internal class HybridLocator(ctx: Context) {
    private val anchors = ctx.getSharedPreferences("visual-anchors-v1", Context.MODE_PRIVATE)
    private var previous: Triple<String,VisualDelta,List<OcrLine>>? = null
    private var pending: Proof? = null
    private data class Proof(val id:String,val key:String,val view:String,val time:Long,val crop:PxRect,val delta:VisualDelta)
    private fun cached(key:String): EdgeField.Template? = runCatching {
        val value = anchors.getString(key,null) ?: return null
        val age = System.currentTimeMillis()-value.substringBefore(':').toLong()
        if (age !in 0..30L*86400000) return null
        EdgeField.decode(Base64.getDecoder().decode(value.substringAfter(':')))
    }.getOrNull()
    private fun save(key:String,template:EdgeField.Template) {
        val edit = anchors.edit()
        val all = anchors.all
        all.entries.sortedBy { (it.value as? String)?.substringBefore(':')?.toLongOrNull() ?: 0L }
            .take((all.size-63).coerceAtLeast(0)).forEach { edit.remove(it.key) }
        edit.putString(key,System.currentTimeMillis().toString()+":"+Base64.getEncoder().encodeToString(template.encode())).apply()
    }

    suspend fun find(view:String, screen:ScreenSnapshot, last:ScreenSnapshot?, body:JSONObject, engine:()->PhoneOcr?,
                     valid:()->Boolean, source:suspend ()->Bitmap?):JSONObject {
        val t=SystemClock.elapsedRealtimeNanos()
        val needle=norm(body.optString("target"))
        require(needle.length in 1..96 && !needle.any { it.isISOControl() })
        val w=screen.width
        val h=screen.height
        val proofId=body.optString("anchor_id")
        fun result(tier:String, why:String?=null):JSONObject = JSONObject().put("ok",true).put("tier",tier)
            .put("observation_id",screen.snapshotId).put("app",screen.packageName).put("matched",false)
            .put("reason",why).put("ms",(SystemClock.elapsedRealtimeNanos()-t)/1e6)
        fun match(tier:String,r:PxRect,score:Double):JSONObject {
            val bounds=TapGeometry.bounds(r,w,h)
            return result(tier).put("matched",true).put("bounds",JSONArray(bounds)).put("confidence",score)
                .put("x",(bounds[0]+bounds[2])/2).put("y",(bounds[1]+bounds[3])/2)
        }
        if (!valid() || screen.secure || w !in 2..8192 || h !in 2..8192 || w.toLong()*h>16_777_216)
            return result("blocked","screen_unavailable")
        if (restricted(screen)) return result("blocked","private_screen")
        val change=DeltaTreeEngine.diff(last,screen)
        val dirty=change.dirty.toHashSet()
        val nodes=candidates(screen,needle,dirty)
        if (nodes.size>1) return result("tree","ambiguous").put("count",nodes.size)
        nodes.singleOrNull()?.let { e ->
            return result("tree").put("matched",true).put("ref",e.ref).put("bounds",JSONArray(e.bounds))
                .put("x",e.cx).put("y",e.cy).put("dirty",e.ref in dirty)
        }
        val raw=source() ?: return result("unavailable","no_frame")
        try {
            if (!valid() || raw.width!=w || raw.height!=h || FrameMath.isBlack(w,h,raw::getPixel)) return result("blocked","frame_changed")
            val fieldWidth = max(2,(w*min(1.0,480.0/max(w,h))).roundToInt())
            val fieldHeight = max(2,(h*min(1.0,480.0/max(w,h))).roundToInt())
            val small = Bitmap.createScaledBitmap(raw,fieldWidth,fieldHeight,true)
            val pixels=IntArray(fieldWidth*fieldHeight)
            try { small.getPixels(pixels,0,fieldWidth,0,0,fieldWidth,fieldHeight) }
            finally { if (small !== raw) small.recycle() }
            val delta=VisualDelta.sample(fieldWidth,fieldHeight) { x,y->pixels[y*fieldWidth+x] }
            val prev=previous?.takeIf { it.first==view }
            val clip=delta.dirty(prev?.second,12)?.scale(fieldWidth,fieldHeight,w,h) ?: PxRect(0,0,w,h)
            val key=hash(listOf(view.substringBefore('|'),screen.packageName,w,h,needle).joinToString("\u001f"))
            val template=cached(key)
            if (proofId.isNotEmpty()) {
                val proof=pending
                if(proof==null || proof.id!=proofId || proof.key!=key || proof.view!=view ||
                    SystemClock.elapsedRealtime()-proof.time !in 0..45000 || !delta.sameAs(proof.delta))
                    return result("vision","stale_anchor")
                pending=null
                val box=body.optJSONArray("box") ?: return result("vision","missing_box")
                val full=project(proof.crop,box) ?: return result("vision","invalid_box")
                val field=EdgeField(fieldWidth,fieldHeight,pixels)
                val learned=field.learn(full.scale(w,h,fieldWidth,fieldHeight)) ?: return result("vision","weak_edges")
                val local=field.search(learned) ?: return result("vision","ambiguous_or_changed")
                if (!valid() || abs(local.rect.x-learned.x)>2 || abs(local.rect.y-learned.y)>2) return result("vision","changed")
                save(key,learned)
                return match("vision",full,local.confidence).put("anchor_saved",true).put("source","model_proposal")
            }
            if (template!=null) {
                val found=EdgeField(fieldWidth,fieldHeight,pixels).search(template)
                if (found!=null && valid()) return match("edges",found.rect.scale(fieldWidth,fieldHeight,w,h),found.confidence)
            }
            val same=prev!=null && delta.sameAs(prev.second)
            val available=engine()?.takeIf { it.ready }
            val lines=when {
                same -> prev!!.third
                available==null -> emptyList()
                else -> {
                    val roi=Bitmap.createBitmap(raw,clip.x,clip.y,clip.w,clip.h)
                    val fresh=try { available.recognize(roi).map { line ->
                        line.copy(left=clip.x+line.left,right=clip.x+line.right,top=clip.y+line.top,bottom=clip.y+line.bottom)
                    } } finally { if (roi!==raw) roi.recycle() }
                    prev?.third.orEmpty().filterNot { clip.intersects(it) } + fresh
                }
            }.take(192)
            if (!valid()) return result("blocked","changed")
            if (available!=null) previous=Triple(view,delta,lines)
            val visible=lines.filter { it.confidence>=.68f && norm(it.text)==needle && it.left>=0 && it.top>=0 &&
                it.right<=w && it.bottom<=h && it.right>it.left && it.bottom>it.top }
            if (visible.size>1) return result("ocr","ambiguous").put("count",visible.size)
            visible.singleOrNull()?.let {
                val rect=PxRect(it.left,it.top,it.right-it.left,it.bottom-it.top)
                return match("ocr",rect,it.confidence.toDouble()).put("cache",same).put("roi",JSONArray(TapGeometry.bounds(clip,w,h)))
            }
            if (!body.optBoolean("vision") || lines.any { privateText.containsMatchIn(it.text) })
                return result("local","not_found").put("ocr_ready",available!=null)
            val data=jpeg(raw,clip) ?: return result("vision","image_budget")
            if (!valid()) return result("blocked","changed")
            val id=UUID.randomUUID().toString()
            pending=Proof(id,key,view,SystemClock.elapsedRealtime(),clip,delta)
            return result("vision","locate_in_crop").put("anchor_id",id).put("roi",JSONArray(TapGeometry.bounds(clip,w,h)))
                .put("bytes",data.size).put("data",Base64.getEncoder().encodeToString(data))
        } finally { raw.recycle() }
    }

    companion object {
        fun hash(s:String):String=Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
        private val privateText=Regex("密码|验证码|口令|付款码|支付密码|one[- ]time|password|passcode",RegexOption.IGNORE_CASE)
        private fun norm(s:String)=s.trim().lowercase().replace(Regex("\\s+"),"")
        fun candidates(screen:ScreenSnapshot,needle:String,dirty:Set<String>):List<UiElement> {
            if(screen.secure || needle.isBlank()) return emptyList()
            fun eligible(e:UiElement)=e.enabled && !e.ocr && !e.password && !e.hint && e.bounds.size==4 &&
                (norm(e.name)==needle || listOfNotNull(e.exactResourceId,e.resourceId).any { norm(it)==needle })
            return (screen.elements.asSequence().filter { it.ref in dirty && eligible(it) } +
                screen.elements.asSequence().filter { it.ref !in dirty && eligible(it) }).take(2).toList()
        }
        fun restricted(s:ScreenSnapshot) = s.secure || s.packageName.isNullOrBlank() || s.overlayPackages.isNotEmpty() ||
            s.elements.any { it.password || (it.focused && it.editable) || privateText.containsMatchIn(it.name) } ||
            SystemScreens.needsUser(s)!=null || SystemScreens.chooser(s)!=null
        private fun PxRect.intersects(line:OcrLine)=x < line.right && x+w > line.left && y < line.bottom && y+h > line.top
        private fun PxRect.scale(w0:Int,h0:Int,w1:Int,h1:Int):PxRect {
            val l=(x.toLong()*w1/w0).toInt().coerceIn(0,w1-1)
            val t=(y.toLong()*h1/h0).toInt().coerceIn(0,h1-1)
            val r=ceil((x+w)*w1.toDouble()/w0).toInt().coerceIn(l+1,w1)
            val b=ceil((y+h)*h1.toDouble()/h0).toInt().coerceIn(t+1,h1)
            return PxRect(l,t,r-l,b-t)
        }
        fun project(r:PxRect,a:JSONArray):PxRect? {
            if (a.length()!=4) return null
            val b=List(4) { i->(a.opt(i) as? Number)?.toDouble()?.takeIf { it in 0.0..999.0 && it%1.0==0.0 }?.toInt() ?: return null }
            if (b[0]>=b[2] || b[1]>=b[3]) return null
            val l=TapGeometry.pixel(b[0],r.w)
            val t=TapGeometry.pixel(b[1],r.h)
            return PxRect(r.x+l,r.y+t,TapGeometry.pixel(b[2],r.w)-l+1,TapGeometry.pixel(b[3],r.h)-t+1)
        }
        fun jpeg(raw:Bitmap,crop:PxRect):ByteArray? {
            val roi=Bitmap.createBitmap(raw,crop.x,crop.y,crop.w,crop.h)
            try {
                for ((size,q) in listOf(576 to 78,448 to 62,320 to 56,224 to 48)) {
                    val factor=min(1.0,size.toDouble()/max(crop.w,crop.h))
                    val resized=Bitmap.createScaledBitmap(roi,max(1,(factor*crop.w).roundToInt()),max(1,(factor*crop.h).roundToInt()),true)
                    try {
                        val stream=ByteArrayOutputStream()
                        if (resized.compress(Bitmap.CompressFormat.JPEG,q,stream) && stream.size() in 1..65536)
                            return stream.toByteArray()
                    } finally { if (resized!==roi) resized.recycle() }
                }
            } finally { if (roi!==raw) roi.recycle() }
            return null
        }
    }
}

internal suspend fun PhoneLane.hybrid(sid:String,body:JSONObject,active:()->Boolean):JSONObject=lock.withLock {
    val port=screenFor(requireReady())
    val d=display.value ?: throw PhoneUnavailable("no_display","尚未建立虚拟屏")
    val token=stopTicks.value
    val gen=d.generation
    val taken=manual.generation
    claim(sid)
    touchIdle()
    val start=SystemClock.elapsedRealtimeNanos()
    val state=port.treeOnly()
    val previous=shown.put(sid,state)
    val view=listOf(HybridLocator.hash(sid),d.displayId,gen,state.packageName,state.width,state.height).joinToString("|")
    fun valid()=active() && d.displayId>0 && display.value===d && gen==d.generation && stopTicks.value==token &&
        manual.aiMayAct && taken==manual.generation && !locked()
    val answer=withContext(Dispatchers.Default) {
        locator.find(view,state,previous,body,{ ocr },::valid) { port.frame() }
    }
    if(!valid()) return@withLock JSONObject().put("ok",false).put("error","虚拟屏状态已变化")
    answer.put("elapsed_ms",(SystemClock.elapsedRealtimeNanos()-start)/1e6)
}
