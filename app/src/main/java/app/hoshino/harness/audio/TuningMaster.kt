package app.hoshino.harness.audio

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.os.Handler
import android.os.Looper
import app.hoshino.harness.core.M2SafeMode
import dev.hoshino.bridge.OfficialPluginStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal enum class TuningMode { Off, Own, Mix }
internal data class TuningStatus(
    val enabled: Boolean,
    val safeMode: Boolean = false,
    val aiAllowed: Boolean = false,
    val mode: TuningMode = TuningMode.Off,
    val attached: Boolean = false,
    val bypass: Boolean = false,
    val volume: Float = 0f,
    val outputs: List<String> = emptyList(),
    val notice: String = "尚未开始调音",
    val restartNeeded: Boolean = false,
    val profile: String = "通用",
)
internal data class TuningChange(val revision: Long, val curve: TuningCurve)

/** Native session control. All entry points run on Main; there are no background processes or elevated APIs. */
internal class TuningMaster private constructor(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val flags = OfficialPluginStore(context)
    private val prefs = context.getSharedPreferences("tuning-master-profiles", Context.MODE_PRIVATE)
    private val startup = context.getSharedPreferences("hoshino-startup", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(TuningStatus(enabled = flags.tuningEnabled(),
        safeMode = M2SafeMode.enabled(context), aiAllowed = flags.aiTuningAllowed()))
    val status = state.asStateFlow()
    private val curveState = MutableStateFlow(load("curve") ?: TuningCurve.preset("flat"))
    val curve = curveState.asStateFlow()
    private var revision = 0L
    private var ownSession: Int? = null
    private var ownRoute: String? = null
    private var profile = "通用"
    private var effect: DynamicsProcessing? = null
    private var activatedByUs = false
    private var applied: TuningPoint? = null
    private var listening = false
    private val handler = Handler(Looper.getMainLooper())
    private val routes = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { routeChanged() }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { routeChanged() }
    }
    private var rampGeneration = 0
    private val tick = object : Runnable {
        override fun run() {
            if (state.value.mode == TuningMode.Off || effect == null) return
            if (!flags.tuningEnabled() || M2SafeMode.enabled(context)) {
                stop("调音已关停")
                return
            }
            val volume = readVolume()
            if (effect != null && !ownsControl()) {
                stop("当前音效已失去控制权，调音已停止")
                return
            }
            if (volume != state.value.volume) {
                state.value = state.value.copy(volume = volume)
                ramp()
            }
            handler.postDelayed(this, 180L)
        }
    }

    private val safeModeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "safe") syncSafeMode()
    }

    init { startup.registerOnSharedPreferenceChangeListener(safeModeListener) }

    private fun syncSafeMode() {
        val safe = M2SafeMode.enabled(context)
        if (state.value.safeMode == safe) return
        if (safe) stop("安全模式已暂停调音")
        else revision++
        state.value = state.value.copy(safeMode = safe, restartNeeded = true,
            notice = if (safe) "安全模式已暂停调音" else "尚未开始调音")
    }

    fun exitSafeMode() {
        M2SafeMode.set(context, false)
        check(!M2SafeMode.enabled(context)) { "没能退出安全模式" }
        syncSafeMode()
    }

    private fun checkAvailable() {
        check(flags.tuningEnabled()) { "调音大师已关停，请在官方插件页开启" }
        check(!M2SafeMode.enabled(context)) { "安全模式已暂停调音，请在官方插件页退出安全模式" }
    }

    fun setAiAllowed(allowed: Boolean) {
        if (allowed) checkAvailable()
        check(flags.setAiTuningAllowed(allowed)) { "没能保存 AI 调音授权" }
        revision++
        state.value = state.value.copy(aiAllowed = flags.aiTuningAllowed())
    }

    /** Returns null when native one-use approval is still required. Run atomically on Main. */
    fun applyIfDelegated(body: JSONObject): JSONObject? {
        checkAvailable()
        if (!flags.aiTuningAllowed()) return null
        return apply(prepare(body)).put("authorization", "audio-only-delegation")
    }

    private fun load(key: String): TuningCurve? = runCatching {
        prefs.getString(key, null)?.let { TuningCurve.refreshFactoryPreset(TuningCurve.read(JSONArray(it))) }
    }.getOrNull()

    fun setOfficial(enabled: Boolean) {
        if (flags.tuningEnabled() == enabled) return
        check(flags.setTuningEnabled(enabled)) { "没能保存插件开关" }
        if (!enabled) stop("插件已关停")
        revision++
        state.value = state.value.copy(enabled = enabled, aiAllowed = flags.aiTuningAllowed(), restartNeeded = true,
            notice = if (enabled) "尚未开始调音" else "插件已关停")
    }

    fun kernelReconfigured() { state.value = state.value.copy(restartNeeded = false) }

    fun start(mode: TuningMode) {
        require(mode != TuningMode.Off)
        checkAvailable()
        check(context.checkSelfPermission(Manifest.permission.MODIFY_AUDIO_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
            "缺少 Android 音效权限"
        }
        stop()
        selectProfile(if (mode == TuningMode.Own) ownRoute else null)
        state.value = state.value.copy(mode = mode, volume = readVolume(), outputs = availableOutputs(),
            notice = if (mode == TuningMode.Own) "等待应用内音频播放" else "正在尝试连接系统混音")
        try {
            audio.registerAudioDeviceCallback(routes, handler)
            listening = true
            if (mode == TuningMode.Mix) attach(0)
            else ownSession?.let(::attach)
        } catch (_: Exception) {
            stop("当前音频通路不支持调音")
        }
    }

    fun stop(notice: String = "已停止调音") {
        revision++
        handler.removeCallbacks(tick)
        if (listening) runCatching { audio.unregisterAudioDeviceCallback(routes) }
        listening = false
        release()
        selectProfile(null)
        state.value = state.value.copy(mode = TuningMode.Off, attached = false, bypass = false, notice = notice)
    }

    /** Only media players created by this app can provide ordinary (non-mix) session IDs. */
    fun registerOwned(session: Int) {
        if (session <= 0) return
        if (ownSession != session) ownRoute = null
        ownSession = session
        if (state.value.mode == TuningMode.Own) {
            selectProfile(ownRoute)
            attach(session)
        }
    }

    fun unregisterOwned(session: Int) {
        if (ownSession != session) return
        ownSession = null
        ownRoute = null
        if (state.value.mode == TuningMode.Own) {
            release()
            revision++
            selectProfile(null)
            state.value = state.value.copy(attached = false, notice = "等待应用内音频播放")
        }
    }

    fun ownedRouteChanged(session: Int, type: Int?) {
        if (ownSession != session || type == null) return
        val next = outputType(type)
        if (ownRoute == next) return
        ownRoute = next
        if (state.value.mode == TuningMode.Own) {
            selectProfile(next)
            ramp()
        }
    }

    private fun key(base: String) = if (profile == "通用") base else "$base:$profile"

    private fun selectProfile(route: String?) {
        val next = route ?: "通用"
        if (next == profile) return
        profile = next
        curveState.value = load(key("curve")) ?: load("curve") ?: TuningCurve.preset("flat")
        revision++
        state.value = state.value.copy(profile = profile)
    }

    fun bypass(value: Boolean) {
        val current = effect ?: return
        if (!flags.tuningEnabled() || M2SafeMode.enabled(context) || !ownsControl()) {
            stop("已释放音效控制")
            return
        }
        if (runCatching { setProcessing(current, !value && applied?.shouldProcess(current.channelCount) == true) }.isFailure) {
            stop("无法切换音效，已停止")
            return
        }
        revision++
        state.value = state.value.copy(bypass = value)
    }

    fun nativeSave(next: TuningCurve) = persist(next)
    fun rollback() { persist(requireNotNull(load(key("previous"))) { "没有可恢复的方案" }) }

    private fun persist(next: TuningCurve) {
        checkAvailable()
        if (!prefs.edit().putString(key("previous"), curveState.value.json().toString())
                .putString(key("curve"), next.json().toString()).commit()) error("没有保存新的调音方案")
        curveState.value = next
        revision++
        ramp()
    }

    /** Offline edits are saved; audio is changed only if the user's chosen audio route is active. */
    fun prepare(body: JSONObject): TuningChange {
        checkAvailable()
        val values = body.optJSONArray("anchors")
        val next = when (body.getString("action")) {
            "set_curve" -> TuningCurve.read(requireNotNull(values))
            "set_eq" -> {
                val gains = body.getJSONArray("eq")
                require(gains.length() == tuningFrequencies.size) { "需要 10 个频段" }
                curveState.value.adjusted(anchor(body)) { point ->
                    point.copy(eq = List(gains.length()) { TuningPoint.number(gains.get(it)) },
                        preamp = if (body.has("preamp")) TuningPoint.number(body.get("preamp")) else point.preamp,
                        balance = if (body.has("balance")) TuningPoint.number(body.get("balance")) else point.balance)
                }
            }
            "set_dynamics" -> curveState.value.adjusted(anchor(body)) { point ->
                point.copy(ratio = TuningPoint.number(body.get("ratio")),
                    threshold = TuningPoint.number(body.get("threshold")), ceiling = TuningPoint.number(body.get("ceiling")))
            }
            "preset" -> TuningCurve.preset(body.getString("profile"))
            "rollback" -> requireNotNull(load(key("previous"))) { "没有可恢复的方案" }
            else -> error("不支持该调音操作")
        }
        return TuningChange(revision, next)
    }

    private fun anchor(body: JSONObject): Int {
        val value = body.get("anchor")
        require(value is Number && value.toDouble() in 0.0..7.0 && value.toDouble() == value.toInt().toDouble()) {
            "锚点编号必须为 0 至 7 的整数"
        }
        return value.toInt()
    }

    fun apply(change: TuningChange): JSONObject {
        checkAvailable()
        check(change.revision == revision) { "调音状态已变更，请重新确认" }
        persist(change.curve)
        return result().put("saved", true).put("scope", if (ownsControl() && !state.value.bypass)
            "方案已保存；实际听感取决于当前音频通路" else "方案已保存，将在用户启用并连接音效后使用")
    }

    fun result(): JSONObject {
        if (!flags.tuningEnabled() || M2SafeMode.enabled(context)) return JSONObject()
            .put("officialEnabled", flags.tuningEnabled()).put("safeMode", M2SafeMode.enabled(context))
            .put("aiControlAllowed", false).put("attached", false)
            .put("status", if (M2SafeMode.enabled(context)) "安全模式已暂停调音" else "插件已关停")
        val now = state.value
        return JSONObject().put("officialEnabled", true).put("safeMode", false)
            .put("aiControlAllowed", flags.aiTuningAllowed()).put("mode", now.mode.name)
            .put("attached", now.attached && ownsControl())
            .put("bypassed", now.bypass).put("mediaVolume", readVolume().toDouble())
            .put("availableOutputs", JSONArray(availableOutputs())).put("status", now.notice).put("profileCategory", now.profile)
            .put("bandsHz", JSONArray(tuningFrequencies)).put("anchors", curveState.value.json())
    }

    private fun attach(session: Int) {
        release()
        try {
            val config = DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2, true, tuningFrequencies.size, true, 3, false, 0, true).build()
            // Low priority: do not take an OEM or another app’s existing effect away.
            val created = DynamicsProcessing(-1000, session, config)
            effect = created
            if (created.enabled) {
                stop("检测到已有音效开启，未接管或关闭它")
                return
            }
            check(created.hasControl() && created.channelCount in 1..2) { "无法控制此音效" }
            val volume = readVolume()
            val point = curveState.value.at(volume)
            writeAndSwitch(created, point)
            applied = point
            state.value = state.value.copy(attached = true, volume = volume,
                notice = if (session == 0) "已连接系统混音音效，其他应用是否经过该通路取决于设备"
                else "已连接本应用播放会话")
            revision++
            handler.postDelayed(tick, 180L)
        } catch (_: Exception) {
            stop("设备没有提供可控制的多段音效，已释放通路")
        }
    }

    private fun ownsControl(): Boolean = runCatching { effect?.hasControl() == true }.getOrDefault(false)

    private fun release() {
        handler.removeCallbacks(tick)
        rampGeneration++
        effect?.let { current ->
            runCatching { if (activatedByUs && current.hasControl()) current.setEnabled(false) }
            runCatching { current.release() }
        }
        effect = null
        activatedByUs = false
        applied = null
    }

    private fun ramp() {
        val current = effect ?: return
        val from = applied ?: return
        val to = curveState.value.at(state.value.volume)
        // Invalidate pending steps even when rollback restored the current value.
        val generation = ++rampGeneration
        if (from == to) return
        for (step in 1..3) handler.postDelayed({
            if (generation != rampGeneration || effect !== current || !flags.tuningEnabled() || M2SafeMode.enabled(context)) return@postDelayed
            val point = from.mix(to, step / 3f)
            try { writeAndSwitch(current, point); applied = point }
            catch (_: Exception) { stop("设备拒绝本次调音，已释放音效") }
        }, 10L * step)
    }

    private fun routeChanged() {
        if (state.value.mode == TuningMode.Off) return
        revision++
        state.value = state.value.copy(outputs = availableOutputs(), volume = readVolume())
        ramp()
    }

    private fun readVolume(): Float = runCatching {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        (audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max).coerceIn(0f, 1f)
    }.getOrDefault(0f)

    // Connected output types are not a claim about the OEM’s actually playing route; no device identifiers collected.
    private fun availableOutputs(): List<String> = runCatching {
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { outputType(it.type) }.distinct()
    }.getOrDefault(emptyList())

    private fun outputType(type: Int): String? = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "外放"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "有线耳机"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB 音频"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "蓝牙音频"
        else -> null
    }

    private fun setProcessing(dsp: DynamicsProcessing, desired: Boolean) {
        if (activatedByUs == desired) return
        check(dsp.setEnabled(desired) == AudioEffect.SUCCESS)
        activatedByUs = desired
    }

    private fun writeAndSwitch(dsp: DynamicsProcessing, point: TuningPoint) {
        check(dsp.hasControl())
        val process = !state.value.bypass && point.shouldProcess(dsp.channelCount)
        if (!process) setProcessing(dsp, false)
        write(dsp, point)
        if (process) setProcessing(dsp, true)
    }

    private fun write(dsp: DynamicsProcessing, point: TuningPoint) {
        check(dsp.hasControl())
        for (channel in 0 until dsp.channelCount) {
            val config = dsp.getChannelByChannelIndex(channel)
            val eq = config.preEq.apply { setEnabled(point.eqActive) }
            tuningFrequencies.forEachIndexed { band, hz -> eq.setBand(band, DynamicsProcessing.EqBand(true, hz, point.eq[band])) }
            val compressor = config.mbc.apply { setEnabled(point.compressorActive) }
            listOf(160f, 2500f, 18000f).forEachIndexed { band, hz ->
                val current = compressor.getBand(band)
                current.cutoffFrequency = hz
                current.threshold = point.threshold
                current.ratio = point.ratio
                // The compressor can be on without expanding/gating quiet sound.
                current.expanderRatio = TUNING_EXPANDER_RATIO
                current.attackTime = 12f
                current.releaseTime = 110f
                current.preGain = 0f
                current.postGain = 0f
                compressor.setBand(band, current)
            }
            val limiter = config.limiter.apply {
                setEnabled(point.limiterActive)
                threshold = point.ceiling
                ratio = 20f
                postGain = 0f
            }
            config.inputGain = point.inputGain(channel, dsp.channelCount)
            config.preEq = eq
            config.mbc = compressor
            config.limiter = limiter
            dsp.setChannelTo(channel, config)
        }
    }

    companion object {
        @Volatile private var instance: TuningMaster? = null
        fun of(context: Context): TuningMaster = instance ?: synchronized(this) {
            instance ?: TuningMaster(context.applicationContext).also { instance = it }
        }
    }
}
