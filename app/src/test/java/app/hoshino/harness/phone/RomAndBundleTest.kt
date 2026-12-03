package app.hoshino.harness.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RomAndBundleTest {
    @Test fun recognizedVendorsUseTheirOwnSettingsLabels() {
        for ((vendor, family) in mapOf(
            "Xiaomi" to RomFamily.HyperOs, "Redmi" to RomFamily.HyperOs, "OPPO" to RomFamily.ColorOs,
            "OnePlus" to RomFamily.ColorOs, "realme" to RomFamily.ColorOs, "Vivo" to RomFamily.OriginOs,
            "iQOO" to RomFamily.OriginOs, "Honor" to RomFamily.MagicOs, "Huawei" to RomFamily.Harmony,
            "Samsung" to RomFamily.OneUi, "Google" to RomFamily.Android, "unknown" to RomFamily.Android,
        )) assertEquals(vendor, family, RomFamily.identify(vendor, ""))
        assertEquals(RomFamily.HyperOs, RomFamily.identify("", "POCO"))
    }

    @Test fun readsBaseBundlePermissionsAndVersionFromAaptXml() {
        fun field(id: Int, data: ByteArray): ByteArray {
            require(data.size < 16_384)
            val length = if (data.size < 128) byteArrayOf(data.size.toByte())
                else byteArrayOf((data.size or 128).toByte(), (data.size shr 7).toByte())
            return byteArrayOf((id * 8 + 2).toByte()) + length + data
        }
        fun text(id: Int, value: String) = field(id, value.encodeToByteArray())
        fun attribute(name: String, value: String) = field(4, text(2, name) + text(3, value))
        val permissions = field(5, field(1, text(3, "uses-permission") + attribute("name", "android.permission.CAMERA")))
        val manifest = field(1, text(3, "manifest") + attribute("package", "dev.fixture") +
            attribute("versionName", "1.2") + attribute("versionCode", "12") + permissions)
        assertEquals(BundleManifest.Info("dev.fixture", "1.2", "12", listOf("android.permission.CAMERA")), BundleManifest.read(manifest))
        assertThrows(IllegalArgumentException::class.java) { BundleManifest.read(byteArrayOf(10, 20)) }
    }
}
