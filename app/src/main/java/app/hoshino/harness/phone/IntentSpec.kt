package app.hoshino.harness.phone

import org.json.JSONObject

/** m2.28 纯函数：把 AI 的意图（op + 参数）翻成一份与 Android 无关的 Intent 描述，便于单测；真正发射在 AgentIntents。 */
object IntentSpec {
    data class Spec(
        val action: String, val data: String? = null, val pkg: String? = null, val type: String? = null,
        val extras: Map<String, Any> = emptyMap(), val chooser: Boolean = false, val clipText: String? = null,
    )

    val SETTINGS = mapOf(
        "wifi" to "android.settings.WIFI_SETTINGS", "bluetooth" to "android.settings.BLUETOOTH_SETTINGS",
        "display" to "android.settings.DISPLAY_SETTINGS", "sound" to "android.settings.SOUND_SETTINGS",
        "battery" to "android.settings.BATTERY_SAVER_SETTINGS", "location" to "android.settings.LOCATION_SOURCE_SETTINGS",
        "apps" to "android.settings.APPLICATION_SETTINGS", "storage" to "android.settings.INTERNAL_STORAGE_SETTINGS",
        "notifications" to "android.settings.NOTIFICATION_SETTINGS", "accessibility" to "android.settings.ACCESSIBILITY_SETTINGS",
        "developer" to "android.settings.APPLICATION_DEVELOPMENT_SETTINGS", "date" to "android.settings.DATE_SETTINGS",
        "language" to "android.settings.LOCALE_SETTINGS", "vpn" to "android.settings.VPN_SETTINGS",
        "nfc" to "android.settings.NFC_SETTINGS", "airplane" to "android.settings.AIRPLANE_MODE_SETTINGS",
        "security" to "android.settings.SECURITY_SETTINGS", "privacy" to "android.settings.PRIVACY_SETTINGS",
        "default_apps" to "android.settings.MANAGE_DEFAULT_APPS_SETTINGS", "input" to "android.settings.INPUT_METHOD_SETTINGS",
        "overlay" to "android.settings.action.MANAGE_OVERLAY_PERMISSION", "all_files" to "android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION",
        "battery_optimization" to "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS", "home" to "android.settings.HOME_SETTINGS",
        "data_usage" to "android.settings.DATA_USAGE_SETTINGS", "wireless" to "android.settings.WIRELESS_SETTINGS",
    )

    fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** 只放行 http/https/常见协议里的安全部分，拒绝 file:/content: 等能读本机文件的 scheme。 */
    fun safeUrl(u: String): String? {
        val t = u.trim()
        if (t.isEmpty()) return null
        val withScheme = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(t)) t else "https://$t"
        val scheme = withScheme.substringBefore(':').lowercase()
        return if (scheme in setOf("http", "https", "tel", "sms", "smsto", "mailto", "geo", "market")) withScheme else null
    }

    /** 解析 "HH:MM" / "H点M分" / "7:5" → 小时分钟。 */
    fun parseClock(s: String): Pair<Int, Int>? {
        val m = Regex("^\\s*(\\d{1,2})\\s*[:：点时]\\s*(\\d{1,2})?\\s*分?\\s*$").find(s) ?: return null
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].ifEmpty { "0" }.toInt()
        return if (h in 0..23 && mi in 0..59) h to mi else null
    }

    fun build(op: String, a: JSONObject): Result<Spec> = runCatching {
        fun s(k: String) = a.optString(k).trim()
        fun need(k: String) = s(k).ifEmpty { error("需要参数 $k") }
        when (op) {
            "open_url" -> Spec("android.intent.action.VIEW", safeUrl(need("url")) ?: error("不支持的链接协议（只允许 http/https/tel/sms/mailto/geo/market）"), pkg = s("package").ifEmpty { null })
            "dial" -> Spec("android.intent.action.DIAL", "tel:" + enc(need("number")).replace("%2B", "+"))
            "sms" -> Spec("android.intent.action.SENDTO", "smsto:" + enc(need("number")).replace("%2B", "+"), extras = mapOf("sms_body" to s("text")))
            "email" -> Spec("android.intent.action.SENDTO", "mailto:" + s("to"), extras = buildMap {
                put("android.intent.extra.SUBJECT", s("subject")); put("android.intent.extra.TEXT", s("text"))
            })
            "map" -> Spec("android.intent.action.VIEW", "geo:0,0?q=" + enc(need("query")))
            "navigate" -> Spec("android.intent.action.VIEW", "google.navigation:q=" + enc(need("destination")))
            "alarm" -> {
                val (h, m) = parseClock(need("time")) ?: error("time 格式应为 HH:MM")
                Spec("android.intent.action.SET_ALARM", extras = buildMap {
                    put("android.intent.extra.alarm.HOUR", h); put("android.intent.extra.alarm.MINUTES", m)
                    put("android.intent.extra.alarm.MESSAGE", s("label")); put("android.intent.extra.alarm.SKIP_UI", true)
                })
            }
            "timer" -> {
                val sec = a.optInt("seconds", 0).let { if (it > 0) it else a.optInt("minutes", 0) * 60 }
                if (sec !in 1..86400) error("seconds/minutes 需在 1 秒到 24 小时之间")
                Spec("android.intent.action.SET_TIMER", extras = mapOf("android.intent.extra.alarm.LENGTH" to sec,
                    "android.intent.extra.alarm.MESSAGE" to s("label"), "android.intent.extra.alarm.SKIP_UI" to true))
            }
            "calendar_event" -> {
                val start = a.optLong("start_ms", 0L); if (start <= 0) error("需要 start_ms（毫秒时间戳）")
                val end = a.optLong("end_ms", start + 3600_000L)
                Spec("android.intent.action.INSERT", "content://com.android.calendar/events", extras = buildMap {
                    put("title", need("title")); put("beginTime", start); put("endTime", end)
                    if (s("location").isNotEmpty()) put("eventLocation", s("location"))
                    if (s("description").isNotEmpty()) put("description", s("description"))
                })
            }
            "share" -> Spec("android.intent.action.SEND", type = "text/plain", extras = mapOf("android.intent.extra.TEXT" to need("text")), chooser = true)
            "settings" -> Spec(SETTINGS[s("page").lowercase()] ?: error("page 可选：" + SETTINGS.keys.sorted().joinToString("、")))
            "app_info" -> Spec("android.settings.APPLICATION_DETAILS_SETTINGS", "package:" + need("package"))
            "camera" -> Spec(if (s("mode") == "video") "android.media.action.VIDEO_CAMERA" else "android.media.action.STILL_IMAGE_CAMERA")
            "copy" -> Spec("clipboard", clipText = need("text"))
            "intent" -> {
                val act = need("action")
                if (act.startsWith("android.intent.action.DELETE") || act == "android.intent.action.PACKAGE_REMOVED") error("拒绝卸载类 intent，请用 phone_tweak_destructive")
                val d = s("data").ifEmpty { null }
                if (d != null && d.substringBefore(':').lowercase() in setOf("file", "content")) error("不允许 file:/content: 数据")
                val ex = mutableMapOf<String, Any>(); a.optJSONObject("extras")?.let { o -> o.keys().forEach { k -> ex[k] = o.get(k) } }
                Spec(act, d, s("package").ifEmpty { null }, s("type").ifEmpty { null }, ex)
            }
            else -> error("未知 op：$op")
        }
    }
}
