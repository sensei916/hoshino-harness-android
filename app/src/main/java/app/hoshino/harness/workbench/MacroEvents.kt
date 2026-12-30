package app.hoshino.harness.workbench

import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import org.json.JSONObject

/** Five numeric fields in the device zone. Lists, ranges, wildcards and step values, Sunday = 0 or 7. */
internal class MacroCron(expression:String) {
    private val fields=expression.trim().split(Regex("\\s+")).also { require(it.size==5 && expression.length<=112) }
    private fun parts(index:Int,range:IntRange):Set<Int> {
        val result=sortedSetOf<Int>()
        for(term in fields[index].split(',')) {
            val tokens=term.split('/')
            require(tokens.size in 1..2)
            val step=if(tokens.size==1)1 else tokens[1].toInt().also { require(it in 1..range.count()) }
            val span=tokens.first()
            val b=span.split('-')
            require(b.size in 1..2)
            val lo=if(span=="*")range.first else b.first().toInt()
            val hi=if(span=="*" || (tokens.size==2 && b.size==1))range.last else b.last().toInt()
            require(lo in range && hi in range && hi>=lo)
            for(i in lo..hi step step)result+=i
        }
        return result
    }
    private val minutes=parts(0,0..59)
    private val hours=parts(1,0..23)
    private val days=parts(2,1..31)
    private val months=parts(3,1..12)
    private val weekday=parts(4,0..7).map { it%7 }.toSet()
    private fun day(t:ZonedDateTime):Boolean {
        val a=t.dayOfMonth in days
        val b=t.dayOfWeek.value%7 in weekday
        return t.monthValue in months && if(fields[2]=="*" || fields[4]=="*")a&&b else a||b
    }
    fun matches(t:ZonedDateTime)=day(t)&&t.hour in hours&&t.minute in minutes
    fun next(after:ZonedDateTime):ZonedDateTime? {
        val start=after.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)
        var current=start
        val end=start.plusYears(5)
        while(current<end) {
            current=when {
                !day(current) -> current.toLocalDate().plusDays(1).atStartOfDay(current.zone)
                current.hour !in hours -> current.truncatedTo(ChronoUnit.HOURS).plusHours(1)
                current.minute !in minutes -> current.plusMinutes(1)
                else -> return current
            }
        }
        return null
    }
}

/** Bounded pattern matching over short, ephemeral strings. No nesting, look-arounds or backreferences. */
internal class EventPattern(pattern:String) {
    private val matcher:Regex
    init {
        require(pattern.isNotBlank() && pattern.length<=96 && pattern.none { it.isISOControl() })
        require(pattern.none { it in "(){}" } && !Regex("\\\\[0-9pPkKXQEG]").containsMatchIn(pattern))
        require(pattern.count { it in "*+?" }<=2 && pattern.count { it=='|' }<=5)
        require(!Regex("[+*?][+*?]").containsMatchIn(pattern))
        matcher=Regex(pattern,RegexOption.IGNORE_CASE)
        require(!matcher.containsMatchIn(""))
    }
    fun matches(text:CharSequence):Boolean {
        val chunk=text.take(320).toString().replace('\r',' ').replace('\n',' ').trim()
        if(chunk.isBlank() || Regex("(?i)验证码|一次性密码|登录码|verify|password|\\botp\\b|\\b[0-9]{4,8}\\b").containsMatchIn(chunk))return false
        return matcher.containsMatchIn(chunk)
    }
}

internal enum class MacroEvent(val title:String) {
    Manual("手动运行"), Cron("定时"), Charging("开始充电"), Wifi("连上指定 Wi-Fi"), Notice("指定应用通知"), Clipboard("前台剪贴板")
}
internal data class MacroRule(val kind:MacroEvent=MacroEvent.Manual,val filter:String="",val app:String="",val enabled:Boolean=false) {
    fun json()=JSONObject().put("kind",kind.name).put("filter",filter).put("app",app).put("enabled",enabled)
    fun accepts(k:MacroEvent,pkg:String,body:CharSequence):Boolean {
        if(!enabled || k!=kind || (kind==MacroEvent.Notice && app!=pkg))return false
        return when(kind) {
            MacroEvent.Notice,MacroEvent.Clipboard -> EventPattern(filter).matches(body)
            MacroEvent.Wifi -> filter==body.toString()
            else -> false
        }
    }
    fun validate():MacroRule {
        require(filter.length<=112 && app.length<=225 && (kind==MacroEvent.Notice || app.isEmpty()))
        when(kind) {
            MacroEvent.Manual -> require(!enabled && filter.isEmpty())
            MacroEvent.Charging -> require(filter.isEmpty())
            MacroEvent.Wifi -> require(filter.isNotBlank() && filter.length<=32 && filter!="<unknown ssid>")
            MacroEvent.Notice -> { require(app.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")));EventPattern(filter) }
            MacroEvent.Clipboard -> EventPattern(filter)
            MacroEvent.Cron -> require(MacroCron(filter).next(ZonedDateTime.now())!=null)
        }
        return this
    }
    companion object {
        fun parse(o:JSONObject)=MacroRule(MacroEvent.valueOf(o.getString("kind")),o.optString("filter"),
            o.optString("app"),o.optBoolean("enabled")).validate()
    }
}
