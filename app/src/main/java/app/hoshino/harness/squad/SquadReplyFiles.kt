package app.hoshino.harness.squad

import java.util.Base64
import org.json.JSONObject

private const val OPEN = "[[HOSHINO_FILE]]"
private const val CLOSE = "[[/HOSHINO_FILE]]"
private const val MAX_REPLY_FILE_BYTES = 8 * 1024

internal const val SQUAD_REPLY_GUIDANCE =
    "如果用户要求交付文件，可在简短说明后另起一行写 [[HOSHINO_FILE]]，然后一行 JSON，下一行写 [[/HOSHINO_FILE]]。" +
    "JSON 必须包含 name、encoding、data；encoding 用 utf8（自然文本、网页、代码等）或 base64（真实二进制），每份最多 8192 字节，最多两份。" +
    "普通对话不要使用此协议。绝不能把没有生成的文件、延伸名或空壳当成已交付。"

internal data class ReplyFile(val name: String, val bytes: ByteArray)
internal data class ReplyPost(val text: String,val files: List<ReplyFile>,val invalid: Boolean)

internal fun splitReplyFiles(value: String, finished: Boolean): ReplyPost {
    val public=StringBuilder()
    val files=mutableListOf<ReplyFile>()
    var invalid=false
    var cursor=0
    while(cursor < value.length) {
        val at=value.indexOf(OPEN,cursor)
        if(at<0) {
            val rest=value.substring(cursor)
            val partial=(OPEN.length-1 downTo 1).firstOrNull { rest.endsWith(OPEN.take(it)) } ?: 0
            public.append(if(partial==0 || (finished && partial<=3))rest else rest.dropLast(partial))
            if(finished && partial>3)invalid=true
            break
        }
        public.append(value,cursor,at)
        val end=value.indexOf(CLOSE,at+OPEN.length)
        if(end<0){if(finished)invalid=true;break}
        if(finished) {
            val file=runCatching {
                check(files.size<2)
                val block=JSONObject(value.substring(at+OPEN.length,end).trim())
                val name=block.getString("name").trim()
                require(name.length in 1..100 && name !in setOf(".","..") && name.none { it in "/\\" || it.isISOControl() })
                val payload=block.getString("data")
                require(payload.length<=12*1024)
                val bytes=when(block.getString("encoding")){
                    "utf8"->payload.toByteArray(Charsets.UTF_8)
                    "base64"->Base64.getDecoder().decode(payload)
                    else->error("unknown format")
                }
                require(bytes.size in 1..MAX_REPLY_FILE_BYTES && plausiblePayload(name,bytes))
                ReplyFile(name,bytes)
            }.getOrNull()
            if(file==null) invalid=true else files+=file
        }
        cursor=end+CLOSE.length
    }
    return ReplyPost(public.toString().trim().take(3000),files,invalid)
}


private fun plausiblePayload(name:String, bytes:ByteArray):Boolean {
    fun starts(vararg prefix:Int)=bytes.size>=prefix.size && prefix.indices.all{(bytes[it].toInt() and 255)==prefix[it]}
    fun ascii(value:String)=value.toByteArray(Charsets.US_ASCII).let{p->bytes.size>=p.size && p.indices.all{bytes[it]==p[it]}}
    return when(name.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT)){
        "pdf" -> ascii("%PDF-")
        "zip","docx","xlsx","pptx","odt","ods","odp","jar","apk" -> starts(0x50,0x4b,0x03,0x04) || starts(0x50,0x4b,0x05,0x06)
        "png" -> starts(0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a)
        "jpg","jpeg" -> starts(0xff,0xd8,0xff)
        "gif" -> ascii("GIF87a") || ascii("GIF89a")
        "wav","webp" -> ascii("RIFF") && bytes.size>=12 &&
            String(bytes,8,4,Charsets.US_ASCII)==if(name.endsWith(".wav",true))"WAVE" else "WEBP"
        else -> true
    }
}
