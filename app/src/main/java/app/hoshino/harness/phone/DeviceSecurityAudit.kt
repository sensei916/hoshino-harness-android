package app.hoshino.harness.phone

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneOffset

/** Dated offline comparison, not a vulnerability detector. No shell, network or logs. */
internal object DeviceSecurityAudit {
    const val SOURCE = "https://source.android.com/docs/security/bulletin/2026/2026-12-01"
    private val bulletinPublished = LocalDate.of(2026, 12, 7)
    private val reference = LocalDate.of(2026, 12, 5)
    private val isoDay = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

    data class Patch(val sdk: Int, val reported: LocalDate?, val relation: String, val referenceStatus: String) {
        val description get() = when (relation) {
            "earlier" -> "设备报告的补丁日期早于离线参考；可到系统更新查看。"
            "at_or_after" -> "设备报告的补丁日期不早于该期参考；这不能证明设备已修复全部漏洞。"
            else -> "无法比较补丁日期。缺失、日期无效或设备时钟异常都可能导致这个结果。"
        }
        fun json() = JSONObject().put("sdk", sdk).put("reported_patch", reported?.toString() ?: JSONObject.NULL)
            .put("reference_patch", reference.toString()).put("bulletin_published", bulletinPublished.toString())
            .put("source", SOURCE).put("reference_status", referenceStatus).put("comparison", relation)
            .put("note", description).put("scope", "patch_status").put("network_used", false)
    }

    fun patch(raw: String?, sdk: Int, today: LocalDate): Patch {
        val observed = raw?.takeIf(isoDay::matches)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?.takeUnless { it > today || it.year < 2000 }
        val age = when {
            today < bulletinPublished -> "clock_before_reference"
            today > bulletinPublished.plusDays(45) -> "stale"
            else -> "dated_offline_reference"
        }
        return Patch(sdk, observed, when {
            observed == null || age == "clock_before_reference" -> "unknown"
            observed < reference -> "earlier"
            else -> "at_or_after"
        }, age)
    }

    fun readPatch() = patch(Build.VERSION.SECURITY_PATCH, Build.VERSION.SDK_INT, LocalDate.now(ZoneOffset.UTC))

    /** Only computes counts for ONE explicitly selected package. A manifest flag is not proof of a vulnerability. */
    data class Metadata(val exported: Int, val withoutDeclaredGuard: Int, val debuggable: Boolean,
                        val backupFlag: Boolean, val cleartextFlag: Boolean) {
        fun json() = JSONObject().put("exported_enabled_manifest_count", exported)
            .put("without_declared_guard_count", withoutDeclaredGuard).put("debuggable", debuggable)
            .put("allow_backup_flag", backupFlag).put("cleartext_app_flag", cleartextFlag)
            .put("note", "仅为单个应用的清单配置；不包含运行时校验、网络安全配置或厂商备份策略。导出不等于漏洞。")
    }

    fun metadata(info: PackageInfo): Metadata? {
        val app = info.applicationInfo ?: return null
        // MATCH_DISABLED_COMPONENTS is deliberately not requested. Exclude disabled metadata as reported.
        val acts = info.activities.orEmpty().toList() + info.receivers.orEmpty().toList()
        val exportedActs = acts.filter { app.enabled && it.enabled && it.exported }
        val services = info.services.orEmpty().filter { app.enabled && it.enabled && it.exported }
        val providers = info.providers.orEmpty().filter { app.enabled && it.enabled && it.exported }
        val inherited = !app.permission.isNullOrBlank()
        val unguarded = if (inherited) 0 else exportedActs.count { it.permission.isNullOrBlank() } +
            services.count { it.permission.isNullOrBlank() } +
            providers.count { it.readPermission.isNullOrBlank() && it.writePermission.isNullOrBlank() && it.pathPermissions.isNullOrEmpty() }
        return Metadata(exportedActs.size + services.size + providers.size, unguarded,
            app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0, app.flags and ApplicationInfo.FLAG_ALLOW_BACKUP != 0,
            app.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC != 0)
    }
}
