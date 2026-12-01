package app.hoshino.harness.phone

/** m2.24 通知管理的纯逻辑（单测 NotificationDigestTest）：筛选、脱敏、摘要。无 Android 类型。 */
object NotificationDigest {
    data class Row(
        val key: String, val pkg: String, val app: String, val title: String, val text: String,
        val whenMs: Long, val ongoing: Boolean, val clearable: Boolean,
        val actions: List<String> = emptyList(), val canReply: Boolean = false, val group: Boolean = false,
    )

    private val CARD = Regex("\\b(\\d{4})[ -]?(\\d{4})[ -]?(\\d{4})[ -]?(\\d{1,7})\\b")
    private val CODE = Regex("(?<!\\d)\\d{4,8}(?!\\d)")

    /** 银行卡号打码（只留末四位）。验证码保留——AI 常需要读验证码。 */
    fun redact(s: String): String = CARD.replace(s) { "**** **** **** " + it.value.takeLast(4) }

    /** 从文字里找验证码（4–8 位数字，且附近有「验证码/code/动态码/校验码」字样）。 */
    fun findCode(s: String): String? {
        if (!Regex("验证码|校验码|动态码|code|OTP|密码", RegexOption.IGNORE_CASE).containsMatchIn(s)) return null
        return CODE.find(s)?.value
    }

    fun filter(rows: List<Row>, app: String?, query: String?, includeOngoing: Boolean, limit: Int): List<Row> {
        val a = app?.trim().orEmpty(); val q = query?.trim().orEmpty()
        return rows.asSequence()
            .filter { includeOngoing || !it.ongoing }
            .filter { a.isEmpty() || it.app.contains(a, true) || it.pkg.contains(a, true) || AppNameMatch.key(it.app).contains(AppNameMatch.key(a)) }
            .filter { q.isEmpty() || it.title.contains(q, true) || it.text.contains(q, true) }
            .sortedByDescending { it.whenMs }
            .take(limit.coerceIn(1, 100)).toList()
    }

    /** 各 App 的未读条数，多的在前。 */
    fun byApp(rows: List<Row>): List<Pair<String, Int>> =
        rows.groupBy { it.app }.map { it.key to it.value.size }.sortedByDescending { it.second }

    /** 选出要清除的：指定 key、指定 App，或全部可清除的（常驻通知永不清）。 */
    fun toDismiss(rows: List<Row>, key: String?, app: String?): List<Row> {
        val k = key?.trim().orEmpty(); val a = app?.trim().orEmpty()
        return rows.filter { it.clearable && !it.ongoing }.filter {
            when { k.isNotEmpty() -> it.key == k; a.isNotEmpty() -> it.app.contains(a, true) || it.pkg.equals(a, true); else -> true }
        }
    }
}
