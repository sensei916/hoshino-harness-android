// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package dev.hoshino.bridge.phone.shell

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Bundle
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import kotlin.system.exitProcess

/**
 * Privileged phone service. It runs only as an authorized, non-daemon Shizuku UserService. It owns the
 * agent virtual displays: when this process dies the displays and the apps on them go with it.
 *
 * Hidden framework interfaces are always called through reflection, with an equivalent shell command
 * as fallback. Only [allowedUid] (Hoshino) may call it.
 */
@SuppressLint("NewApi")
class PhoneShellService(private val allowedUid: Int, private val hostName: String) : IHoshinoPhoneShell.Stub() {
    /** Shizuku UserService entry: Shizuku v13 passes the app's context. */
    constructor(context: Context) : this(context.applicationInfo.uid, HOST_SHIZUKU)

    private val context: Context = ShellContext.create()
    private val displays = HashMap<Int, VirtualDisplay>()
    private val launchLock = Any()

    // getSystemService would bind the system context, whose package does not match the shell uid.
    @SuppressLint("PrivateApi")
    private val displayManager: DisplayManager =
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(context)

    private val clipboardTransaction = ShellClipTransaction(context)

    private val taskManager: Any by lazy { Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!! }

    override fun host(): String = hostName

    override fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int): Int = try {
        val vd = displayManager.createVirtualDisplay("hoshino-agent", width, height, dpi, surface, ShellDisplayPolicy.displayFlags())
        val id = vd.display.displayId
        synchronized(displays) { displays[id] = vd }
        ShellDisplayPolicy.setImePolicy(id)
        id
    } catch (t: Throwable) {
        Log.e(TAG, "createDisplay failed", t)
        -1
    }

    /** m2.9.2: portrait ⇄ landscape for the agent display (see the AIDL). The new Surface must already have the new size. */
    override fun resizeDisplay(displayId: Int, surface: Surface, width: Int, height: Int, dpi: Int): Int = try {
        val vd = synchronized(displays) { displays[displayId] }
        if (vd == null || width <= 0 || height <= 0 || dpi <= 0) RESIZE_ERROR
        else {
            vd.surface = null
            vd.resize(width, height, dpi)
            vd.surface = surface
            RESIZE_OK
        }
    } catch (t: Throwable) {
        Log.e(TAG, "resizeDisplay failed", t)
        RESIZE_ERROR
    }

    private fun ownDisplay(displayId: Int): Boolean = synchronized(displays) { displayId in displays }

    override fun releaseDisplay(displayId: Int) {
        synchronized(displays) { displays.remove(displayId) }?.release()
    }

    /**
     * Starts [packageName] on our display without refusing when the app is also visible on the main screen.
     */
    override fun startApp(displayId: Int, packageName: String): Int = synchronized(launchLock) {
        if (!ownDisplay(displayId)) return START_ERROR
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return START_NOT_FOUND
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        // m2.9.3: positive refusal codes (100–102, e.g. a ROM's launch interception) are no longer counted as started
        // ([StartResult]); a refused or failed binder start is retried once with the shell's `am start --display`.
        val binder = try {
            val start = taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
            // (caller, callingPackage, callingFeatureId, intent, resolvedType, resultTo, resultWho, requestCode, flags, profilerInfo, options, userId)
            val result = start.invoke(taskManager, null, ShellContext.SHELL_PACKAGE, null, intent, null, null, null, 0, 0, null, options, USER_CURRENT) as Int
            if (result !in 0..3) Log.w(TAG, "startActivityAsUser on display $displayId returned $result")
            StartResult.ofCode(result)
        } catch (t: Throwable) {
            Log.w(TAG, "startActivityAsUser unavailable, falling back to am start", t)
            StartResult.ERROR
        }
        val outcome = if (binder == StartResult.STARTED) binder else {
            val component = intent.component?.flattenToShortString() ?: return START_NOT_FOUND
            val (exit, out) = ShellProcesses.sh("am", "start", "--display", "$displayId", "--user", "current", "-n", component)
            StartResult.ofAmOutput(exit, out).let { if (it == StartResult.ERROR && binder == StartResult.BLOCKED) StartResult.BLOCKED else it }
        }
        when (outcome) {
            StartResult.STARTED -> START_OK
            StartResult.BLOCKED -> START_BLOCKED
            StartResult.ERROR -> START_ERROR
        }
    }

    /**
     * launch_app cold=true (A-5, WP-1). Force-stops the app only when every task of it is on this agent display
     * ([ColdStart]); otherwise starts it normally. Never touches the main screen or a display we do not own.
     */
    override fun restartApp(displayId: Int, packageName: String): Int = synchronized(launchLock) {
        if (!ownDisplay(displayId)) return START_ERROR
        val decision = try {
            val displayField = TASK_INFO.getField("displayId")
            val taskDisplays = allTasks().filter { packageName in packagesOf(it) }.map { displayField.getInt(it) }
            ColdStart.decide(taskDisplays, displayId, inUseOnMainScreen(packageName))
        } catch (t: Throwable) {
            Log.e(TAG, "cannot inspect tasks", t)
            return START_ERROR
        }
        if (context.packageManager.getLaunchIntentForPackage(packageName) == null) return START_NOT_FOUND
        when (decision) {
            ColdStart.IN_USE, ColdStart.WARM -> startApp(displayId, packageName).let { if (it == START_OK) RESTART_WARM else it }
            ColdStart.RESTART -> {
                if (ShellProcesses.sh("am", "force-stop", "--user", "current", packageName).first != 0) return START_ERROR
                startApp(displayId, packageName).let { if (it == START_OK) RESTART_COLD else it }
            }
        }
    }

    override fun topActivity(displayId: Int): String? = try {
        if (!ownDisplay(displayId)) null
        else tasksOn(displayId).firstOrNull()?.let { (TASK_INFO.getField("topActivity").get(it) as? ComponentName)?.className }
    } catch (t: Throwable) { null }

    private fun packagesOf(task: Any): List<String> = listOf("baseActivity", "topActivity").mapNotNull {
        (TASK_INFO.getField(it).get(task) as? ComponentName)?.packageName
    }

    private fun inUseOnMainScreen(packageName: String): Boolean {
        val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
        return tasksOn(Display.DEFAULT_DISPLAY).withIndex().any { (index, task) ->
            packageName in packagesOf(task) && (visibleField?.getBoolean(task) ?: (index == 0))
        }
    }

    private fun allTasks(): List<Any> {
        val methods = taskManager.javaClass.methods.filter { it.name == "getTasks" }
        val withDisplay = methods.firstOrNull { it.parameterTypes.size == 4 }
        val tasks = if (withDisplay != null) withDisplay.invoke(taskManager, MAX_TASKS, false, false, Display.INVALID_DISPLAY)
        else methods.first { it.parameterTypes.size == 3 }.invoke(taskManager, MAX_TASKS, false, false)
        return (tasks as List<*>).filterNotNull()
    }

    private fun tasksOn(displayId: Int): List<Any> {
        val displayField = TASK_INFO.getField("displayId")
        return allTasks().filter { displayField.getInt(it) == displayId }
    }

    override fun topTaskId(displayId: Int): Int = try {
        tasksOn(displayId).firstOrNull()?.let { TASK_INFO.getField("taskId").getInt(it) } ?: -1
    } catch (t: Throwable) { -1 }

    override fun topPackage(displayId: Int): String? = try {
        tasksOn(displayId).firstOrNull()?.let { (TASK_INFO.getField("topActivity").get(it) as? ComponentName)?.packageName }
    } catch (t: Throwable) { null }

    override fun displayOfTask(taskId: Int): Int = try {
        val id = TASK_INFO.getField("taskId")
        allTasks().firstOrNull { id.getInt(it) == taskId }?.let { TASK_INFO.getField("displayId").getInt(it) } ?: -1
    } catch (t: Throwable) { -1 }

    /** IActivityTaskManager.moveRootTaskToDisplay, i.e. `am display move-stack`. Used for user takeover. */
    override fun moveTask(taskId: Int, displayId: Int): Boolean {
        // Only between our own displays and the main screen.
        if (displayId != Display.DEFAULT_DISPLAY && !ownDisplay(displayId)) return false
        return try {
            taskManager.javaClass.getMethod("moveRootTaskToDisplay", Int::class.java, Int::class.java).invoke(taskManager, taskId, displayId)
            true
        } catch (t: Throwable) {
            ShellProcesses.sh("am", "display", "move-stack", "$taskId", "$displayId").first == 0
        }
    }

    override fun injectKey(displayId: Int, keyCode: Int): Boolean {
        if (!ownDisplay(displayId) || keyCode !in ALLOWED_KEYS) return false
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        return injectPair(down, up, displayId) { ShellProcesses.sh("input", "-d", "$displayId", "keyevent", "$keyCode").first == 0 }
    }

    override fun injectCtrlKey(displayId: Int, keyCode: Int): Boolean {
        if (!ownDisplay(displayId) || (keyCode != KeyEvent.KEYCODE_A && keyCode != KeyEvent.KEYCODE_V)) return false
        val now = SystemClock.uptimeMillis()
        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta, VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        return injectPair(down, KeyEvent.changeAction(down, KeyEvent.ACTION_UP), displayId) { false }
    }

    override fun injectTap(displayId: Int, x: Int, y: Int): Boolean {
        if (!ownDisplay(displayId)) return false
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0)
        val up = MotionEvent.obtain(now, now + TAP_MS, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), 0)
        return try {
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            injectPair(down, up, displayId) { ShellProcesses.sh("input", "-d", "$displayId", "tap", "$x", "$y").first == 0 }
        } finally {
            down.recycle(); up.recycle()
        }
    }

    /** Down, timed moves, up — each injected at its own moment so apps see the planned speed. */
    override fun injectStroke(displayId: Int, xs: IntArray, ys: IntArray, times: LongArray): Boolean {
        if (!ownDisplay(displayId)) return false
        val n = times.size
        if (n < 2 || n > STROKE_MAX_POINTS || xs.size != n || ys.size != n || times[0] != 0L ||
            times.last() > STROKE_MAX_MS || (1 until n).any { times[it] < times[it - 1] }) return false
        val down = SystemClock.uptimeMillis()
        fun send(i: Int, action: Int): Boolean {
            val wait = down + times[i] - SystemClock.uptimeMillis()
            if (wait > 0) SystemClock.sleep(wait)
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { x = xs[i].toFloat(); y = ys[i].toFloat(); pressure = 1f; size = 1f }
            val e = MotionEvent.obtain(down, down + times[i], action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            return try { inject(e, displayId) } finally { e.recycle() }
        }
        if (!send(0, MotionEvent.ACTION_DOWN)) return false
        for (i in 1 until n) send(i, MotionEvent.ACTION_MOVE)
        return send(n - 1, MotionEvent.ACTION_UP) || send(n - 1, MotionEvent.ACTION_UP)
    }

    override fun setClipText(text: String): Int = clipboardTransaction.setClipText(text)
    override fun restoreClip() = clipboardTransaction.restoreClip()

    /**
     * WP-2: types [text] key by key (KeyCharacterMap of the virtual keyboard) into an own display, used when the
     * clipboard may not be borrowed. All-or-nothing: if any character has no key, nothing is sent.
     */
    override fun injectText(displayId: Int, text: String): Int {
        if (!ownDisplay(displayId)) return ShellText.TEXT_FAILED
        if (!ShellText.typeable(text)) return ShellText.TEXT_UNMAPPABLE
        val events = try {
            KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
        } catch (t: Throwable) { null } ?: return ShellText.TEXT_UNMAPPABLE
        // Only plain character keys (plus the shift/meta keys the map adds): never Enter, Tab, Home or app keys.
        if (events.any { !KeyEvent.isModifierKey(it.keyCode) && it.keyCode !in TEXT_KEYS }) return ShellText.TEXT_UNMAPPABLE
        for (e in events) {
            val now = SystemClock.uptimeMillis()
            val ev = KeyEvent(now, now, e.action, e.keyCode, 0, e.metaState, VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
            if (!inject(ev, displayId) && !inject(ev, displayId)) return ShellText.TEXT_FAILED
        }
        return ShellText.TEXT_TYPED
    }

    private inline fun injectPair(down: InputEvent, up: InputEvent, displayId: Int, fallback: () -> Boolean): Boolean {
        if (!inject(down, displayId)) return fallback()
        return inject(up, displayId) || inject(up, displayId)
    }

    @SuppressLint("PrivateApi")
    private fun inject(event: InputEvent, displayId: Int): Boolean = try {
        event.javaClass.getMethod("setDisplayId", Int::class.java).invoke(event, displayId)
        val manager = runCatching { Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null) }.getOrNull()
            ?: Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null)
        manager!!.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java).invoke(manager, event, INJECT_MODE_ASYNC) as Boolean
    } catch (t: Throwable) {
        Log.w(TAG, "injectInputEvent failed", t)
        false
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        // The helper outlives the app and its binder may leak: only Hoshino may call interface methods.
        if (code in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION && Binder.getCallingUid() != allowedUid) {
            throw SecurityException("caller ${Binder.getCallingUid()} is not allowed")
        }
        return super.onTransact(code, data, reply, flags)
    }

    override fun identity(): IntArray = intArrayOf(Process.myUid(), Process.myPid())

    override fun runCommand(command: String): Bundle = ShellProcesses.runCommand(command)

    override fun releaseAll() {
        restoreClip()
        synchronized(displays) { displays.values.toList().also { displays.clear() } }.forEach { runCatching { it.release() } }
    }

    override fun destroy() {
        releaseAll()
        exitProcess(0)
    }

    companion object {
        private const val TAG = "HoshinoPhoneShell"
        const val RESIZE_OK = 1
        const val RESIZE_ERROR = 3
        const val HOST_SHIZUKU = "shizuku"
        private const val MAX_TASKS = 100
        private const val TAP_MS = 50L
        private const val STROKE_MAX_POINTS = 1_024
        private const val STROKE_MAX_MS = 10_000L
        const val START_OK = 0
        const val START_IN_USE_ON_MAIN = 1
        const val START_NOT_FOUND = 2
        const val START_ERROR = 3
        /** m2.9.3: the system refused the start (positive refusal code / am start error code 10x), e.g. ROM launch interception. */
        const val START_BLOCKED = 4
        /** restartApp results (never 0: an older helper answers 0). */
        const val RESTART_COLD = 10
        const val RESTART_WARM = 11
        /** Navigation/editing keys only: never volume, power or home from here. */
        val ALLOWED_KEYS = setOf(4, 19, 20, 21, 22, 23, 61, 62, 66, 67, 84, 92, 93, 111, 112, 122, 123, 160)
        private val TASK_INFO: Class<*> by lazy { Class.forName("android.app.TaskInfo") }
        private const val INJECT_MODE_ASYNC = 0
        private const val VIRTUAL_KEYBOARD = -1
        private const val USER_CURRENT = -2
        /** Letters, digits, space and punctuation keys that KeyCharacterMap produces for printable text. */
        private val TEXT_KEYS: Set<Int> = (KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9).toSet() + (KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) +
            setOf(KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_GRAVE, KeyEvent.KEYCODE_MINUS,
                KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.KEYCODE_RIGHT_BRACKET, KeyEvent.KEYCODE_BACKSLASH,
                KeyEvent.KEYCODE_SEMICOLON, KeyEvent.KEYCODE_APOSTROPHE, KeyEvent.KEYCODE_SLASH, KeyEvent.KEYCODE_AT, KeyEvent.KEYCODE_PLUS,
                KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_POUND)
    }
}
