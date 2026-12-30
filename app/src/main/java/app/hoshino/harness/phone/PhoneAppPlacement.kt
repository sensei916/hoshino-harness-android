// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.RESTART_COLD
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.RESTART_WARM
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.PLACEMENT_WAIT_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.PLACEMENT_POLL_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.POLL_MS

/**
 * Opens [app] on the agent display and returns only once it is usable (A-5): in front and past its splash screen
 * ([LaunchReady]), or a chooser asks which copy to open, or [LaunchReady.CAP_MS] passed. [cold]: force-stop first
 * (helper restartApp, only when every task of the app is on our display) so it starts from its first page.
 */
internal suspend fun PhoneSurface.openApp(app: String, cold: Boolean = false, route: AtlasLaunch? = null): ActionOutcome {
    val s = shell() ?: return ActionOutcome(false, "helper_not_running")
    if (display == null) return ActionOutcome(false, "apps are only opened on the agent display")
    val pkg = route?.entry?.pkg ?: PhoneApps.resolve(context, app) ?: return ActionOutcome(false, "no installed app matches \"$app\"" + PhoneApps.suggest(context, app).let { if (it.isEmpty()) "; use phone_list_apps" else "; did you mean: " + it.joinToString { a -> "${a.label} (${a.packageName})" } })
    if (pkg == context.packageName) return ActionOutcome(false, "own_app: Hoshino does not operate itself")
    val mainBefore = runCatching { s.topPackage(Display.DEFAULT_DISPLAY) }.getOrNull()
    val started = now()
    // startApp/restartApp only ever target our display (PhoneShellService checks ownership; no main-screen fallback).
    var note: String? = null
    if (route!=null && (displayId <= 0 || cold || route.entry.pkg!=app || mainBefore==pkg))
        return ActionOutcome(false,"直达入口不能接管主屏或冷启动")
    var code = if(route!=null && route.entry.kind!="launcher") route.launch(context,displayId)
        else if (cold) runCatching { s.restartApp(displayId, pkg) }.getOrDefault(3) else runCatching { s.startApp(displayId, pkg) }.getOrDefault(3)
    if (cold) when (code) {
        RESTART_COLD -> { code = 0; note = "cold start" }
        RESTART_WARM -> { code = 0; note = "cold ignored: $pkg also has a task outside the agent display, so it was not force-stopped" }
        // An older helper without restartApp answers 0: it did nothing, so start warm and say so.
        0 -> { code = runCatching { s.startApp(displayId, pkg) }.getOrDefault(3); note = "cold not supported by this helper; started warm (restart the helper to update it)" }
    }
    return when (code) {
        0 -> placeOnAgent(s, pkg, mainBefore) ?: run { agentPkg = pkg; PhoneLedger.mute(context, s, pkg); awaitUsable(s, pkg, started, note) }
        1 -> ActionOutcome(false, "in_use: the user is using $pkg on the main screen; ask before taking it over")
        2 -> ActionOutcome(false, "no launcher entry for $pkg")
        // m2.9.3: the system refused the start (both the binder call and `am start --display` as the shell uid).
        4 -> ActionOutcome(false, "blocked_by_system: Android/the ROM refused to start $pkg on the agent display (e.g. MIUI/HyperOS 关联启动 or 自启动 interception). Tell the user to allow it for $pkg in the system security settings or reconnect the phone helper in 设置 → 设置手机操作; do not retry with system_shell")
        7 -> ActionOutcome(false, "busy: the agent display is used by another task")
        else -> ActionOutcome(false, "could not start $pkg")
    }
}

/** A-5: polls the agent display until [LaunchReady] says the app is usable, a chooser is up, or the cap. */
private suspend fun PhoneSurface.awaitUsable(s: IHoshinoPhoneShell, pkg: String, started: Long, note: String?): ActionOutcome {
    val tracker = LaunchReady.Tracker(pkg, started)
    while (true) {
        val windows = runCatching { service().windowsOn(displayId) }.getOrDefault(emptyList())
        val raw = runCatching { AccessibilityReader.read(windows, width, height) }.getOrNull()
        val snap = raw?.let { ScreenSnapshot("launch", it.packageName, width, height, it.elements, it.hash, it.overlayPackages) }
        val look = LaunchReady.Look(
            atMs = now(),
            taskPackage = runCatching { s.topPackage(displayId) }.getOrNull(),
            activity = runCatching { s.topActivity(displayId) }.getOrNull(),
            windowPackage = raw?.packageName,
            clickable = raw?.elements?.count { it.clickable || it.editable } ?: 0,
            named = raw?.elements?.count { it.name.isNotBlank() } ?: 0,
            treeHash = raw?.hash ?: 0L,
            chooser = snap?.let { SystemScreens.chooser(it) != null } ?: false,
        )
        val v = tracker.next(look)
        val ms = now() - started
        val tail = note?.let { "; $it" }.orEmpty()
        when (v.state) {
            LaunchReady.State.Ready -> return ActionOutcome(true, "opened $pkg on the agent display in ${ms}ms (${v.why})$tail", ms)
            LaunchReady.State.Chooser -> return ActionOutcome(true, "opened $pkg: the system asks which app to use; pick an option$tail", ms)
            LaunchReady.State.Timeout -> return when {
                v.inFront -> ActionOutcome(true, "opened $pkg but it was not interactive after ${ms}ms (still loading?); read the screen before acting$tail", ms)
                // Something else is confirmed in front: say so instead of reporting success.
                look.taskPackage != null && look.taskPackage != pkg -> ActionOutcome(false, "app_not_in_front: $pkg did not come to front within ${ms}ms; in front now: ${look.taskPackage}", ms)
                else -> ActionOutcome(true, "started $pkg but could not confirm it is in front after ${ms}ms; read the screen$tail", ms)
            }
            LaunchReady.State.Waiting -> delay(LaunchReady.POLL_MS)
        }
    }
}

/** m2.9: null when the app is on the agent display (or not visible anywhere yet); an error outcome if it landed on the main screen and could not be moved back. */
private suspend fun PhoneSurface.placeOnAgent(s: IHoshinoPhoneShell, pkg: String, mainBefore: String?): ActionOutcome? {
    val deadline = SystemClock.uptimeMillis() + PLACEMENT_WAIT_MS
    while (true) {
        val agentTop = runCatching { s.topPackage(displayId) }.getOrNull()
        val mainTop = runCatching { s.topPackage(Display.DEFAULT_DISPLAY) }.getOrNull()
        when (LaunchPlacement.verdict(pkg, mainBefore, agentTop, mainTop)) {
            Placement.OnAgent -> return null
            Placement.LeakedToMain -> {
                val task = runCatching { s.topTaskId(Display.DEFAULT_DISPLAY) }.getOrDefault(-1)
                val moved = task >= 0 && runCatching { s.moveTask(task, displayId) }.getOrDefault(false)
                return if (moved) null
                else ActionOutcome(false, "opened_on_main_screen: Android put $pkg on the user's main screen and it could not be moved to the agent display; tell the user, do not retry with system_shell")
            }
            Placement.Pending -> if (SystemClock.uptimeMillis() >= deadline) return null
        }
        delay(PLACEMENT_POLL_MS)
    }
}

internal fun PhoneSurface.ancestorOrSelf(n: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
    var cur: AccessibilityNodeInfo? = n
    var depth = 0
    while (cur != null && depth++ < 30) { if (test(cur)) return cur; cur = cur.parent }
    return null
}

internal fun PhoneSurface.descendant(n: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
    var seen = 0
    while (queue.isNotEmpty() && seen++ < 200) {
        val c = queue.removeFirst()
        if (test(c)) return c
        for (i in 0 until c.childCount) c.getChild(i)?.let(queue::add)
    }
    return null
}
