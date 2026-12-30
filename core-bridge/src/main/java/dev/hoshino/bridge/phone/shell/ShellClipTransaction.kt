// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package dev.hoshino.bridge.phone.shell

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PersistableBundle
import android.os.Process
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SuppressLint("NewApi")
internal class ShellClipTransaction(private val context: Context) {
    // Same reason: the clipboard must be used as com.android.shell. The system honours the "no copied overlay"
    // extra only for clips set by the shell, and reads/writes in the background are allowed for the shell uid.
    // Reads go straight to IClipboard: on some ROMs ClipboardManager first queries Settings, which this process
    // cannot do ("calling package android does not match caller's uid 2000", Mika e35865f/7d2c48b).
    private val clipboard by lazy { ShellClipboard(context) }
    private val clipLock = Any()
    private val clip = ClipSwap(AndroidClipStore())
    private val clipWatchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "hoshino-clip-watchdog").apply { isDaemon = true } }

    /**
     * WP-2: borrows the clipboard for one paste. Never touches it unless the user's clip was read first
     * ([ClipSwap]); a watchdog gives it back if the app dies before [restoreClip]. Content is never logged.
     */
    fun setClipText(text: String): Int = synchronized(clipLock) {
        if (text.isEmpty() || text.length > CLIP_MAX_CHARS) return ClipSwap.CLIP_FAILED
        try {
            val r = clip.set(text)
            if (r == ClipSwap.CLIP_SET) {
                val gen = clip.generation
                clipWatchdog.schedule(Runnable { synchronized(clipLock) { runCatching { clip.restoreIfStill(gen) } } }, CLIP_WATCHDOG_S, TimeUnit.SECONDS)
            } else {
                Log.i(TAG, "setClipText: user clip unreadable, clipboard left untouched")
            }
            r
        } catch (t: Throwable) {
            Log.w(TAG, "setClipText failed: ${t.javaClass.simpleName}")
            // Never leave ours behind half-way.
            runCatching { clip.restore() }
            ClipSwap.CLIP_FAILED
        }
    }

    fun restoreClip() {
        synchronized(clipLock) {
            runCatching { clip.restore() }.onFailure { Log.w(TAG, "restoreClip failed: ${it.javaClass.simpleName}") }
        }
    }

    private inner class AndroidClipStore : ClipStore<ClipData> {
        override fun canRead(): Boolean = runCatching {
            val granted = context.checkPermission(READ_CLIPBOARD_IN_BACKGROUND, Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED
            val ops = context.getSystemService(AppOpsManager::class.java)
            granted && ops.unsafeCheckOpNoThrow(OPSTR_READ_CLIPBOARD, Process.myUid(), ShellContext.SHELL_PACKAGE) == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
        override fun current(): ClipData? = clipboard.primaryClip
        override fun hasClip(): Boolean = clipboard.hasPrimaryClip()
        override fun hasDescription(): Boolean = clipboard.primaryClipDescription != null
        override fun isOurs(clip: ClipData, ours: String): Boolean =
            clip.description.label == CLIP_LABEL && clip.itemCount == 1 && clip.getItemAt(0).text?.toString() == ours
        override fun putOurs(text: String) {
            val c = ClipData.newPlainText(CLIP_LABEL, text)
            val extras = PersistableBundle()
            extras.putBoolean(EXTRA_SUPPRESS_CLIPBOARD_OVERLAY, true)
            // Typed text may be an address or phone number: keep it out of clipboard previews and keyboard history.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            c.description.extras = extras
            clipboard.setPrimaryClip(c)
        }
        override fun putBack(clip: ClipData) {
            val extras = clip.description.extras?.let { PersistableBundle(it) } ?: PersistableBundle()
            extras.putBoolean(EXTRA_SUPPRESS_CLIPBOARD_OVERLAY, true)
            clip.description.extras = extras
            clipboard.setPrimaryClip(clip)
        }
        override fun clear() = clipboard.clearPrimaryClip()
    }

    private companion object {
        private const val TAG = "HoshinoPhoneShell"
        private const val CLIP_LABEL = "hoshino"
        private const val CLIP_MAX_CHARS = 4_000
        private const val CLIP_WATCHDOG_S = 10L
        // Hidden names (AppOpsManager.OPSTR_READ_CLIPBOARD, ClipDescription.EXTRA_SUPPRESS_CLIPBOARD_OVERLAY).
        private const val OPSTR_READ_CLIPBOARD = "android:read_clipboard"
        private const val READ_CLIPBOARD_IN_BACKGROUND = "android.permission.READ_CLIPBOARD_IN_BACKGROUND"
        private const val EXTRA_SUPPRESS_CLIPBOARD_OVERLAY = "com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY"
    }
}
