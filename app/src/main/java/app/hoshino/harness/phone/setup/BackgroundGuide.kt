package app.hoshino.harness.phone.setup

import java.util.Locale

internal enum class BackgroundGuide {
    Android, Xiaomi, Oppo, Vivo, Huawei, Honor;

    companion object {
        fun forDevice(manufacturer: String, brand: String): BackgroundGuide {
            val brands = setOf(manufacturer.trim().lowercase(Locale.ROOT), brand.trim().lowercase(Locale.ROOT))
            return when {
                "honor" in brands -> Honor
                "huawei" in brands -> Huawei
                brands.any { it in setOf("xiaomi", "redmi", "poco") } -> Xiaomi
                brands.any { it in setOf("oppo", "oneplus", "realme") } -> Oppo
                brands.any { it in setOf("vivo", "iqoo") } -> Vivo
                else -> Android
            }
        }
    }
}
