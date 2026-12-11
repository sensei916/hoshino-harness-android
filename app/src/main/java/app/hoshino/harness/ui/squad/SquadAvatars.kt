package app.hoshino.harness.ui.squad

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.util.Base64
import app.hoshino.harness.R
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Only the normalized thumbnail is retained in a member's local room. No paths, URI grants,
 * camera permissions, remote URLs, original photo, metadata, or attachments to model requests. */
internal object SquadAvatars {
    data class Portrait(val id: String, val title: String, val resource: Int)
    // Keep saved preset keys and role selection stable; the artwork and display names can evolve.
    val portraits = listOf(
        Portrait("fox","晴蓝",R.drawable.squad_portrait_clouddot), Portrait("owl","薄荷",R.drawable.squad_portrait_mintdot),
        Portrait("kingfisher","星糖",R.drawable.squad_portrait_stardot), Portrait("whale","桃露",R.drawable.squad_portrait_rosedot),
        Portrait("deer","暖橘",R.drawable.squad_portrait_pillowdot), Portrait("cat","暮紫",R.drawable.squad_portrait_duskdot),
    )
    private const val PREFIX = "thumb1:"
    private const val EDGE = 128
    private const val MAX_THUMB = 10 * 1024
    private const val MAX_SOURCE = 16 * 1024 * 1024
    private val localTypes = setOf("image/jpeg","image/png","image/webp","image/heif","image/heic","image/avif")
    private val byId = portraits.associateBy { it.id }
    fun portrait(value: String, seed: String): Portrait = byId[value] ?: when(seed) {
        "coordinator","lead","planner","editor" -> portraits[0]
        "qa","critic","reviewer","audit" -> portraits[1]
        "frontend","research","researcher","technician" -> portraits[2]
        "backend","builder" -> portraits[3]
        "designer","writer" -> portraits[4]
        "analysis","analyst" -> portraits[5]
        else -> portraits[Math.floorMod(seed.hashCode(), portraits.size)]
    }
    fun valid(value: String) = value.isEmpty() || value in byId || thumbnailBytes(value) != null
    fun isPhoto(value: String) = value.startsWith(PREFIX)
    private fun thumbnailBytes(value: String): ByteArray? {
        if (!isPhoto(value) || value.length !in (PREFIX.length + 4)..(PREFIX.length + 4*((MAX_THUMB+2)/3))) return null
        val encoded=value.substring(PREFIX.length)
        val bytes=runCatching { Base64.decode(encoded,Base64.NO_WRAP) }.getOrNull() ?: return null
        if(bytes.size !in 4..MAX_THUMB || bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte() || bytes[bytes.lastIndex-1] != 0xff.toByte() || bytes.last() != 0xd9.toByte() || Base64.encodeToString(bytes,Base64.NO_WRAP) != encoded) return null
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        return bytes.takeIf {bounds.outMimeType == "image/jpeg" && bounds.outWidth == EDGE && bounds.outHeight == EDGE}
    }
    fun bitmap(value: String): Bitmap? = thumbnailBytes(value)?.let { BitmapFactory.decodeByteArray(it,0,it.size) }

    /** Caller must run this on the IO dispatcher. Reader is capped even if the picker lies about size. */
    fun importPhoto(resolver: ContentResolver, uri: Uri): String {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请选择相册里的图片" }
        val bytes=resolver.openInputStream(uri)?.use { input ->
            val out=ByteArrayOutputStream()
            val buf=ByteArray(32*1024)
            while (true) { val n=input.read(buf); if(n<0)break
                require(n>0 && n<=MAX_SOURCE-out.size()){"原图太大，请选 16 MB 以内的图片"}
                out.write(buf,0,n)
            }; out.toByteArray()
        } ?: error("无法读取图片，请重新选择")
        return fromImage(bytes)
    }
    internal fun fromImage(bytes:ByteArray):String {
        require(bytes.size in 1..MAX_SOURCE){"请选择 16 MB 以内的图片"}
        val image=ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder,info,_ ->
            val w=info.size.width;val h=info.size.height
            require(info.mimeType in localTypes && !info.isAnimated) {"请选择一张静态照片"}
            require(w in 1..12000 && h in 1..12000 && w.toLong()*h<=55_000_000L && maxOf(w,h)<=32L*minOf(w,h)){"图片尺寸过大或过长，请先裁剪"}
            val scale=EDGE.toDouble()/minOf(w,h)
            decoder.setTargetSize((w*scale).roundToInt().coerceAtLeast(EDGE),(h*scale).roundToInt().coerceAtLeast(EDGE))
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val thumb=Bitmap.createBitmap(EDGE,EDGE,Bitmap.Config.ARGB_8888)
        try {
            val edge=minOf(image.width,image.height);val x=(image.width-edge)/2;val y=(image.height-edge)/2
            Canvas(thumb).apply {
                drawColor(Color.rgb(235,231,224))
                drawBitmap(image,Rect(x,y,x+edge,y+edge),Rect(0,0,EDGE,EDGE),Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            }
            for(quality in listOf(88,75,58,40)) {
                val output=ByteArrayOutputStream()
                check(thumb.compress(Bitmap.CompressFormat.JPEG,quality,output)){"头像编码失败"}
                if(output.size()<=MAX_THUMB) return PREFIX+Base64.encodeToString(output.toByteArray(),Base64.NO_WRAP)
            }
            error("未能生成头像，请换一张照片")
        } finally {thumb.recycle();image.recycle()}
    }
}
