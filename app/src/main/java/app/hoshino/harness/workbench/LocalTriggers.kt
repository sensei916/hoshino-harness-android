package app.hoshino.harness.workbench

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.service.notification.StatusBarNotification
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.KernelKeepAlive
import app.hoshino.harness.core.M2Notifications
import app.hoshino.harness.core.ModelRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

internal enum class TriggerKind(val label: String) { Daily("每天定时"), Notice("指定应用的通知"), Wifi("连上 Wi-Fi"), LowBattery("电量跌至阈值"), Charging("开始充电") }
internal data class LocalTrigger(
    val id: String = UUID.randomUUID().toString(), val name: String = "", val kind: TriggerKind = TriggerKind.Notice,
    val appId: String = "", val keyword: String = "", val percent: Int = 20, val prompt: String = "",
    val model: ModelRef = ModelRef("", ""), val enabled: Boolean = false,
    val time: String = "08:00", val workflowId: String = "", val workflowRevision: String = "",
    val workflowInput: String = "{}",
)
internal data class TriggerRun(val id: String, val rule: String, val at: Long, val status: String, val detail: String = "", val manual: Boolean = false)
internal data class DeviceTriggerState(val wifi: Boolean?, val battery: Int?, val charging: Boolean?)

internal fun LocalTrigger.matches(state: DeviceTriggerState): Boolean? = when (kind) {
    TriggerKind.Notice, TriggerKind.Daily -> null
    TriggerKind.Wifi -> state.wifi
    TriggerKind.LowBattery -> state.battery?.let { it <= percent }
    TriggerKind.Charging -> state.charging
}

internal fun LocalTrigger.matchesNotice(packageId: String, text: CharSequence): Boolean =
    kind == TriggerKind.Notice && appId == packageId && keyword.isNotBlank() && text.contains(keyword, ignoreCase = true)

internal fun triggerSessionId(dispatchId: String): String = UUID.nameUUIDFromBytes(("local-trigger:" + dispatchId).toByteArray(Charsets.UTF_8)).toString()

internal fun shouldFireTrigger(previous: Boolean?, current: Boolean?): Boolean = previous == false && current == true

/** Persists rules, last observed levels and a bounded audit of dispatches. Notification text is never stored. */
internal class LocalTriggers private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("local-event-triggers", Context.MODE_PRIVATE)
    private val changes = MutableStateFlow(0L)
    private val serial = Mutex()
    val revision = changes.asStateFlow()

    @Synchronized fun rules(): List<LocalTrigger> = array("rules").objects().map { o ->
        LocalTrigger(o.getString("id"), o.getString("name"), TriggerKind.valueOf(o.getString("kind")),
            o.optString("app"), o.optString("keyword"), o.optInt("percent", 20), o.getString("prompt"),
            ModelRef(o.getString("provider"), o.getString("model")), o.optBoolean("enabled"),
            o.optString("time", "08:00"), o.optString("workflowId"), o.optString("workflowRevision"), o.optString("workflowInput", "{}"))
    }

    @Synchronized fun runs(): List<TriggerRun> = array("runs").objects().map { o ->
        TriggerRun(o.getString("id"), o.getString("rule"), o.getLong("at"), o.getString("status"),
            o.optString("detail"), o.optBoolean("manual"))
    }

    fun addWorkflow(body: JSONObject): JSONObject {
        val kind = when (body.optString("trigger")) {
            "daily" -> TriggerKind.Daily
            "wifi" -> TriggerKind.Wifi
            "battery" -> TriggerKind.LowBattery
            "charging" -> TriggerKind.Charging
            "notice" -> TriggerKind.Notice
            else -> error("不支持这项触发条件")
        }
        val rule = LocalTrigger(
            name = body.optString("title").take(64), kind = kind, appId = body.optString("package"),
            keyword = body.optString("keyword"), percent = body.optInt("percent", 20), enabled = true,
            time = body.optString("time", "08:00"), workflowId = body.getString("id"),
            workflowRevision = body.getString("revision"), workflowInput = body.optJSONObject("input")?.toString() ?: "{}",
        )
        save(rule)
        return JSONObject().put("ok", true).put("trigger", rule.id).put("name", rule.name)
    }

    @Synchronized fun save(rule: LocalTrigger) {
        val current = rules()
        val clean = rule.copy(name = rule.name.trim(), appId = rule.appId.trim(), keyword = rule.keyword.trim(), prompt = rule.prompt.trim())
        require(clean.name.length in 1..64) { "请输入 1 至 64 字的名称" }
        if (clean.workflowId.isBlank()) {
            require(clean.prompt.length in 1..3000) { "请填写任务内容，最多 3000 字" }
            require(clean.model.providerId.isNotEmpty() && clean.model.modelId.isNotEmpty()) { "请先选择可用模型" }
        } else {
            require(clean.workflowId.matches(Regex("[a-z][a-z0-9_-]{0,39}")) &&
                clean.workflowRevision.matches(Regex("[a-f0-9]{64}"))) { "请重新选择要运行的流程" }
            require(clean.workflowInput.toByteArray().size <= 24000 && runCatching { JSONObject(clean.workflowInput) }.isSuccess) {
                "流程参数需要 JSON 对象"
            }
        }
        if (clean.kind == TriggerKind.Daily) require(clean.time.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))) {
            "请输入 24 小时时间，如 08:00"
        }
        if (clean.kind == TriggerKind.Notice) {
            require(clean.appId.matches(Regex("[a-zA-Z_][a-zA-Z0-9_]*(\\.[a-zA-Z_][a-zA-Z0-9_]*)+")) && clean.appId != context.packageName) { "请填写要监听的应用包名" }
            require(clean.keyword.length in 1..64) { "请填写 1 至 64 字的通知关键词" }
        }
        require(clean.percent in 1..99) { "电量阈值须在 1 至 99 之间" }
        require(current.any { it.id == clean.id } || current.size < 30) { "最多创建 30 条触发器" }
        val next = current.filterNot { it.id == clean.id } + clean
        val edit = prefs.edit().putString("rules", encodeRules(next).toString())
            .remove("level.${clean.id}").remove("last.${clean.id}")
        clean.matches(deviceState(context))?.let { edit.putBoolean("level.${clean.id}", it) }
        val previous = current.firstOrNull { it.id == clean.id }
        if (clean.kind == TriggerKind.Daily && clean.enabled &&
            (previous?.kind != TriggerKind.Daily || !previous.enabled || previous.time != clean.time)) {
            val local = java.time.LocalDateTime.now()
            if (local.toLocalTime() >= java.time.LocalTime.parse(clean.time)) {
                edit.putLong("daily.${clean.id}", local.toLocalDate().toEpochDay())
            } else edit.remove("daily.${clean.id}")
        }
        if (!clean.enabled) {
            cancelQueued(edit, clean.id)
        }
        commit(edit)
        syncPeriodic(next)
    }

    @Synchronized fun capsuleData(): JSONArray = encodeRules(rules())

    @Synchronized fun restoreCapsule(data: JSONArray) {
        require(data.length() <= 40)
        val edit = prefs.edit().putString("rules", data.toString())
        for (id in rules().map { it.id }) {
            cancelQueued(edit, id)
            edit.remove("level.$id").remove("last.$id").remove("daily.$id")
        }
        commit(edit)
        syncPeriodic(rules())
    }

    @Synchronized fun delete(id: String) {
        val next = rules().filterNot { it.id == id }
        val edit = prefs.edit().putString("rules", encodeRules(next).toString()).remove("level.$id").remove("last.$id").remove("daily.$id")
        cancelQueued(edit, id)
        commit(edit)
        syncPeriodic(next)
    }

    @Synchronized fun sample(state: DeviceTriggerState) {
        val local = java.time.LocalDateTime.now()
        for (rule in rules().filter { it.enabled }) {
            if (rule.kind == TriggerKind.Daily) {
                val day = "daily.${rule.id}"
                val now = local.toLocalTime()
                if (now >= java.time.LocalTime.parse(rule.time) && prefs.getLong(day, -1) != local.toLocalDate().toEpochDay() &&
                    queue(rule, manual = false)) {
                    prefs.edit().putLong(day, local.toLocalDate().toEpochDay()).commit()
                }
                continue
            }
            val value = rule.matches(state) ?: continue
            val key = "level.${rule.id}"
            val previous = if (prefs.contains(key)) prefs.getBoolean(key, false) else null
            if (previous != value && prefs.edit().putBoolean(key, value).commit() && shouldFireTrigger(previous, value)) {
                queue(rule, manual = false)
            }
        }
    }

    @Synchronized fun notice(packageId: String, title: CharSequence?, text: CharSequence?) {
        val matchText = "${title?.toString().orEmpty()}\n${text?.toString().orEmpty()}".take(2048)
        for (rule in rules().filter { it.enabled && it.matchesNotice(packageId, matchText) }) queue(rule, manual = false)
    }

    @Synchronized fun trial(id: String) {
        val rule = rules().firstOrNull { it.id == id } ?: error("这条规则已删除")
        queue(rule, manual = true)
    }

    @Synchronized fun restoreQueue() {
        syncPeriodic(rules())
        runs().filter { it.status in setOf("queued", "retry") }.forEach(::enqueue)
    }

    private fun queue(rule: LocalTrigger, manual: Boolean): Boolean {
        val now = System.currentTimeMillis()
        val last = prefs.getLong("last.${rule.id}", 0)
        val known = runs()
        if (known.count { it.status in setOf("queued", "retry") } >= 20) {
            if (manual) error("待提交队列已满")
            return false
        }
        if (!manual && (now - last in 0 until COOLDOWN_MS || known.any { it.rule == rule.id && it.status in setOf("queued", "retry") })) return false
        val run = TriggerRun(UUID.randomUUID().toString(), rule.id, now, "queued", manual = manual)
        commit(prefs.edit().putString("runs", encodeRuns(retainRuns(known + run)).toString()).putLong("last.${rule.id}", now))
        enqueue(run)
        return true
    }

    private fun enqueue(run: TriggerRun) {
        val request = OneTimeWorkRequestBuilder<TriggerDispatchWorker>()
            .setInputData(workDataOf("id" to run.id))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("local-trigger-${run.id}", ExistingWorkPolicy.KEEP, request)
    }

    suspend fun dispatch(id: String, attempts: Int): Boolean = serial.withLock {
        val run = runs().firstOrNull { it.id == id && it.status in setOf("queued", "retry") } ?: return@withLock true
        val rule = rules().firstOrNull { it.id == run.rule }
        if (rule == null || !rule.enabled && !run.manual) {
            status(id, "cancelled", "规则已关闭")
            return@withLock true
        }
        if (KernelKeepAlive.userStopped(context)) {
            status(id, "failed", "内核已由你手动停止")
            return@withLock true
        }
        try {
            val client = Hoshino.client as? DshHarnessClient ?: error("内核暂时不可用")
            client.dispatchLocalRule(rule, id)
            status(id, if (rule.workflowId.isBlank()) "submitted" else "workflow", "")
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (attempts < 2) {
                status(id, "retry", "尚未确认提交，稍后重试")
                false
            } else {
                status(id, "failed", "内核或模型未就绪，可在规则中重试")
                M2Notifications.post(context, "触发器未提交", "打开自动化中心查看记录或重试。")
                true
            }
        }
    }

    @Synchronized private fun status(id: String, value: String, detail: String) {
        val next = runs().map {
            if (it.id == id && it.status in setOf("queued", "retry")) it.copy(status = value, detail = detail) else it
        }
        commit(prefs.edit().putString("runs", encodeRuns(next).toString()))
    }

    private fun cancelQueued(edit: android.content.SharedPreferences.Editor, ruleId: String) {
        val next = runs().map {
            if (it.rule == ruleId && it.status in setOf("queued", "retry")) {
                WorkManager.getInstance(context).cancelUniqueWork("local-trigger-${it.id}")
                it.copy(status = "cancelled", detail = "规则已关闭")
            } else it
        }
        edit.putString("runs", encodeRuns(next).toString())
    }

    private fun syncPeriodic(rules: List<LocalTrigger>) {
        val scheduler = WorkManager.getInstance(context)
        if (rules.any { it.enabled && it.kind != TriggerKind.Notice }) {
            scheduler.enqueueUniquePeriodicWork("local-events-sample", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<DeviceSampleWorker>(15, TimeUnit.MINUTES).build())
        } else scheduler.cancelUniqueWork("local-events-sample")
    }

    private fun commit(edit: android.content.SharedPreferences.Editor) {
        check(edit.commit()) { "无法保存触发器状态" }
        changes.value++
    }
    private fun array(key: String) = JSONArray(prefs.getString(key, "[]"))
    private fun encodeRules(values: List<LocalTrigger>) = JSONArray(values.map { r ->
        JSONObject().put("id", r.id).put("name", r.name).put("kind", r.kind.name).put("app", r.appId).put("keyword", r.keyword)
            .put("percent", r.percent).put("prompt", r.prompt).put("provider", r.model.providerId).put("model", r.model.modelId).put("enabled", r.enabled)
            .put("time", r.time).put("workflowId", r.workflowId).put("workflowRevision", r.workflowRevision).put("workflowInput", r.workflowInput)
    })
    private fun encodeRuns(values: List<TriggerRun>) = JSONArray(values.map { r ->
        JSONObject().put("id", r.id).put("rule", r.rule).put("at", r.at).put("status", r.status).put("detail", r.detail).put("manual", r.manual)
    })
    private fun retainRuns(values: List<TriggerRun>): List<TriggerRun> =
        values.filter { it.status in setOf("queued", "retry") }.let { pending ->
            (values.filterNot { it.status in setOf("queued", "retry") }.takeLast(100 - pending.size) + pending).sortedBy { it.at }
        }

    companion object {
        private const val COOLDOWN_MS = 60_000L
        @Volatile private var instance: LocalTriggers? = null

        fun of(context: Context): LocalTriggers = instance ?: synchronized(this) {
            instance ?: LocalTriggers(context.applicationContext).also { instance = it }
        }

        fun install(context: Context) {
            val app = context.applicationContext
            fun signal() {
                Hoshino.appScope.launch(Dispatchers.IO) { runCatching { of(app).sample(deviceState(app)) } }
            }
            val battery = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            androidx.core.content.ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = signal()
            }, battery, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            val connection = app.getSystemService(ConnectivityManager::class.java)
            connection?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = signal()
                override fun onLost(network: Network) = signal()
            })
            Hoshino.appScope.launch(Dispatchers.IO) { runCatching { of(app).restoreQueue() } }
        }

        fun posted(context: Context, notice: StatusBarNotification) {
            if (notice.packageName == context.packageName) return
            val title = notice.notification.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)
            val text = notice.notification.extras?.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)
                ?: notice.notification.extras?.getCharSequence(android.app.Notification.EXTRA_TEXT)
            Hoshino.appScope.launch(Dispatchers.IO) { runCatching { of(context).notice(notice.packageName, title, text) } }
        }
    }
}

internal fun deviceState(context: Context): DeviceTriggerState {
    val connection = context.getSystemService(ConnectivityManager::class.java)
    val wifi = runCatching {
        connection?.getNetworkCapabilities(connection.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ?: false
    }.getOrNull()
    val battery = context.getSystemService(BatteryManager::class.java)
    val percentage = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
    return DeviceTriggerState(wifi, percentage, battery?.isCharging)
}

class DeviceSampleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        LocalTriggers.of(applicationContext).sample(deviceState(applicationContext))
        return Result.success()
    }
}

class TriggerDispatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        return if (LocalTriggers.of(applicationContext).dispatch(id, runAttemptCount)) Result.success() else Result.retry()
    }
}
