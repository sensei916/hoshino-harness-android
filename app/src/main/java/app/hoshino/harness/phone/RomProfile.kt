package app.hoshino.harness.phone

import android.content.Context
import android.os.Build
import java.util.Locale

internal enum class RomFamily(val label: String, val versionProperties: List<String>, val batterySettings: String) {
    HyperOs("澎湃 OS", listOf("ro.mi.os.version.name", "ro.miui.ui.version.name"), "检查后台自启动和应用省电策略。"),
    ColorOs("ColorOS / OxygenOS / realme UI", listOf("ro.build.version.oplusrom", "ro.build.version.opporom"), "检查应用的自启动与允许后台活动。"),
    OriginOs("OriginOS / Funtouch OS", listOf("ro.vivo.os.version", "ro.vivo.product.version"), "检查后台高耗电管理与自启动。"),
    MagicOs("MagicOS", listOf("ro.build.version.magic", "ro.build.version.emui"), "检查应用启动管理和后台运行。"),
    Harmony("HarmonyOS / EMUI", listOf("hw_sc.build.platform.version", "ro.build.version.emui"), "检查应用启动管理和后台运行。"),
    OneUi("One UI", listOf("ro.build.version.oneui", "ro.build.version.sem"), "检查后台使用限制中的休眠与深度休眠名单。"),
    Android("Android", emptyList(), "检查应用电池用量以及电池优化设置。");

    companion object {
        fun identify(manufacturer: String, brand: String): RomFamily {
            val names = setOf(manufacturer.trim().lowercase(Locale.ROOT), brand.trim().lowercase(Locale.ROOT))
            return when {
                names.any { it in setOf("xiaomi", "redmi", "poco", "blackshark") } -> HyperOs
                names.any { it in setOf("oppo", "oneplus", "realme") } -> ColorOs
                names.any { it in setOf("vivo", "iqoo") } -> OriginOs
                "honor" in names -> MagicOs
                "huawei" in names -> Harmony
                "samsung" in names -> OneUi
                else -> Android
            }
        }

        fun current() = identify(Build.MANUFACTURER, Build.BRAND)
    }

    suspend fun version(context: Context): String? {
        for (key in versionProperties) {
            val result = TweaksRunner.run(context, "getprop $key")
            val value = result.output.trim()
            if (result.ok && value.matches(Regex("[A-Za-z0-9 ._-]{1,64}"))) {
                if (this == OneUi && key == "ro.build.version.oneui" && value.length == 5) {
                    val code = value.toIntOrNull() ?: return value
                    return "${code / 10000}.${code / 100 % 100}"
                }
                return value
            }
        }
        return null
    }
}
