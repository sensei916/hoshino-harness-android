package app.hoshino.harness.phone

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/** Panel pick. Fixed orientations apply at once; Follow-App applies from the next observation. */
internal fun PhoneLane.setOrientationMode(mode: OrientationMode) {
    shapePrefs.edit().putString("orientation", mode.key).apply()
    _orientationMode.value = mode
}

internal fun PhoneLane.setResolution(percent: Int) {
    if (percent !in frameSizes) return
    shapePrefs.edit().putInt("resolution-percent", percent).apply()
    _resolution.value = percent
}

internal fun PhoneLane.applyOrientation(d: AgentDisplay, o: DisplayOrientation): Boolean {
    val scale = _resolution.value / 100f
    val (w, h) = OrientationPolicy.sizeFor(o, (d.shortSide * scale).toInt(), (d.longSide * scale).toInt())
    if (w == d.width && h == d.height) return true
    val ok = d.resize(w, h)
    if (ok) {
        guide.value = null
        lastImage = null
    }
    consent.audit("agent display ${o.key} ${w}x$h ok=$ok")
    if (!ok) _state.update { it.copy(reason = "后台屏横竖切换需要新版手机助手：到 设置 → 设置手机操作 重新连接助手后再试") }
    return ok
}

internal suspend fun PhoneLane.followApp(d: AgentDisplay) {
    if (_display.value !== d) return
    val shell = services.shell.value ?: return
    val pkg = runCatching { shell.topPackage(d.displayId) }.getOrNull()
    val cls = runCatching { shell.topActivity(d.displayId) }.getOrNull()
    val manifest = if (pkg != null && cls != null) runCatching {
        @Suppress("DEPRECATION") context.packageManager.getActivityInfo(android.content.ComponentName(pkg, if (cls.startsWith(".")) pkg + cls else cls), 0).screenOrientation
    }.getOrNull() else null
    val window = appWindowSize(d.displayId)?.let { (w, h) -> OrientationPolicy.fromWindow(w, h, d.width, d.height) }
    val target = OrientationPolicy.target(OrientationMode.FollowApp, d.orientation, OrientationPolicy.fromManifest(manifest), window)
    val change = follower.observe(d.orientation, target) ?: return
    // Never reshape the display under a running step: try again on the next observation.
    if (!lock.tryLock()) return
    try { applyOrientation(d, change) } finally { lock.unlock() }
}

/** Bounds of the largest application window on [displayId] (accessibility windows), or null. */
private fun PhoneLane.appWindowSize(displayId: Int): Pair<Int, Int>? {
    val svc = PhoneAccessibilityService.instance.value ?: return null
    return runCatching {
        svc.windowsOn(displayId).filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .map { android.graphics.Rect().also(it::getBoundsInScreen) }
            .maxByOrNull { it.width().toLong() * it.height() }?.let { it.width() to it.height() }
    }.getOrNull()
}

internal fun PhoneLane.localTiming(): String = JSONObject().put("schema","hoshino-phone-realtime/1")
    .put("clock","elapsedRealtimeNanos").put("marks",JSONArray(trace.snapshot().map {
        JSONArray(listOf(it.batch,it.phase.name,it.ns))
    })).toString()

internal fun PhoneLane.mountPreview(token: Any, display: AgentDisplay, generation: Long) {
    previewPresence.mount(token, display, generation)
}

internal fun PhoneLane.previewFrame(token: Any, display: AgentDisplay, generation: Long, ready: Boolean) {
    previewPresence.frame(token, ready)
}

internal fun PhoneLane.unmountPreview(token: Any, display: AgentDisplay, generation: Long) {
    previewPresence.unmount(token)
}

internal fun PhoneLane.previewState(d: AgentDisplay) = previewPresence.state(d, d.generation)

internal fun PhoneLane.clearGuide() {
    guide.value = null
}
