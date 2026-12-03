package app.hoshino.harness.phone

/** m2.30 个人数据工具的纯逻辑（单测 DataSpecTest）：参数夹取、号码规整、通话类型、日历区间、短信箱、权限分组。无 Android 类型。 */
object DataSpec {
    const val DAY = 86_400_000L

    /** 权限分组：op → 需要的运行时权限。 */
    val NEED = mapOf(
        "contacts" to listOf("android.permission.READ_CONTACTS"),
        "contact_add" to listOf("android.permission.WRITE_CONTACTS"),
        "calls" to listOf("android.permission.READ_CALL_LOG"),
        "sms" to listOf("android.permission.READ_SMS"),
        "calendar" to listOf("android.permission.READ_CALENDAR"),
        "calendar_add" to listOf("android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR"),
    )
    val ALL_PERMS: List<String> = NEED.values.flatten().distinct()

    fun limit(v: Int?, def: Int = 20, max: Int = 200) = (v ?: def).coerceIn(1, max)

    /** 只留数字与前导 +，用于号码比较/查询。 */
    fun digits(s: String): String = s.trim().let { t -> (if (t.startsWith("+")) "+" else "") + t.filter { it.isDigit() } }

    /**
     * 号码是否同一个：比较末 11 位（中国手机号长度，兼容 +86 / 空格 / 横线）；任一方不足 7 位（短号、客服号）要求完全相同。
     * m2.31 补跑单测时修正：原来只比末 7 位，13800001111 与 13900001111 会被当成同一个号码。
     */
    fun sameNumber(a: String, b: String): Boolean {
        val x = digits(a).trimStart('+'); val y = digits(b).trimStart('+')
        if (x.isEmpty() || y.isEmpty()) return false
        if (minOf(x.length, y.length) < 7) return x == y
        val n = minOf(11, x.length, y.length)
        return x.takeLast(n) == y.takeLast(n)
    }

    fun callType(code: Int): String = when (code) {
        1 -> "incoming"; 2 -> "outgoing"; 3 -> "missed"; 4 -> "voicemail"; 5 -> "rejected"; 6 -> "blocked"; else -> "other"
    }

    /** AI 传的 type（missed/incoming/outgoing/rejected，中英文）→ CallLog 类型码；空 = 不过滤。 */
    fun callTypeCode(s: String?): Int? = when (s?.trim()?.lowercase()) {
        null, "", "all", "全部" -> null
        "incoming", "in", "接听", "已接", "来电" -> 1
        "outgoing", "out", "拨出", "呼出", "去电" -> 2
        "missed", "未接" -> 3
        "voicemail", "语音信箱" -> 4
        "rejected", "拒接" -> 5
        else -> null
    }

    /** 短信箱：inbox/sent/all → content uri。 */
    fun smsUri(box: String?): String = when (box?.trim()?.lowercase()) {
        "inbox", "收件箱", "in" -> "content://sms/inbox"
        "sent", "已发送", "out" -> "content://sms/sent"
        else -> "content://sms"
    }

    /** 日历区间：缺省 现在 → +7 天；最长 90 天；反了就交换。 */
    fun calendarRange(from: Long?, to: Long?, now: Long): Pair<Long, Long> {
        var a = from ?: now; var b = to ?: (a + 7 * DAY)
        if (b < a) { val t = a; a = b; b = t }
        if (b - a > 90 * DAY) b = a + 90 * DAY
        return a to b
    }

    /** 新日历事件：结束缺省 = 开始 + 1 小时；最长 30 天。 */
    fun eventTimes(start: Long?, end: Long?): Result<Pair<Long, Long>> {
        if (start == null || start <= 0) return Result.failure(IllegalArgumentException("缺 start_ms（毫秒时间戳）"))
        val e = end ?: (start + 3_600_000L)
        if (e < start) return Result.failure(IllegalArgumentException("end_ms 早于 start_ms"))
        if (e - start > 30 * DAY) return Result.failure(IllegalArgumentException("事件不能超过 30 天"))
        return Result.success(start to e)
    }

    /** SQL LIKE 转义（配合 ESCAPE '\'）。 */
    fun like(s: String): String = "%" + s.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    fun missing(op: String, granted: Set<String>): List<String> = (NEED[op] ?: emptyList()).filter { it !in granted }

    fun fmtDuration(sec: Long): String = when {
        sec <= 0 -> "0s"; sec < 60 -> "${sec}s"; sec < 3600 -> "${sec / 60}m${sec % 60}s"; else -> "${sec / 3600}h${sec % 3600 / 60}m"
    }
}
