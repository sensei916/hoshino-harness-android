// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.graphics.Bitmap
import android.view.View
import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.TurnOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal fun PhoneCapsule.Host.updateSendButton() {
    val show = !pendingFiles.isEmpty || !input.text.isNullOrBlank()
    if ((sendButton.visibility == View.VISIBLE) != show) sendButton.visibility = if (show) View.VISIBLE else View.GONE
}

/**
 * 发给此刻对着的那件事：有待回答的问题就回答；任务在跑就插话（语音说的整句「停止」按停止处理）；否则作为新消息发出。
 * 面板输入和长按说话共用。
 */
internal fun PhoneCapsule.Host.deliver(text: String, voice: Boolean) {
    questions.value.firstOrNull()?.let { answer(it, text); if (voice) toast("已回答：" + text.take(20)); return }
    val sid = currentSid() ?: return toast("先在 Hoshino 里开一个对话")
    scope.launch(Dispatchers.IO) {
        val running = Hoshino.client.sessions.value.firstOrNull { it.id == sid }?.running == true
        if (voice && running && dev.hoshino.bridge.voice.VoiceRouting.isStop(text)) {
            withContext(Dispatchers.Main) { stopTask(); toast("已按你说的停止当前任务") }
            return@launch
        }
        runCatching { if (running) Hoshino.client.steer(sid, text) else Hoshino.client.send(sid, text, emptyList(), options(sid)) }
            .onSuccess { if (voice) withContext(Dispatchers.Main) { toast((if (running) "已插话：" else "已发送：") + text.take(20)) } }
            .onFailure { withContext(Dispatchers.Main) { toast("没有发出去：" + (it.message ?: "")) } }
    }
}

/** 长按说话拖到「改一改」：打开面板、把字放进输入框，接着改再发。 */
internal fun PhoneCapsule.Host.editSpoken(text: String) {
    if (!cardAdded) expand()
    input.setText(text)
    input.setSelection(text.length)
    focusable(true)
    input.requestFocus()
}

internal fun PhoneCapsule.Host.options(sid: String): TurnOptions {
    val row = Hoshino.client.sessions.value.firstOrNull { it.id == sid }
    return TurnOptions(row?.presetId ?: "standard", row?.tier ?: app.hoshino.harness.core.PermissionTier.entries.first(), Hoshino.client.routing.value.main, ReasoningEffort.Medium, false)
}

internal fun PhoneCapsule.Host.stopTask() {
    // Stop wins over a takeover: hand back first so the waiting action sees the stop and ends.
    if (controller.manual.active.value != null) controller.endManualTakeover()
    val sid = controller.state.value.sessionId
    controller.stop(sid, "用户在悬浮球里停止")
    if (sid != null) scope.launch(Dispatchers.IO) { runCatching { Hoshino.client.stop(sid) } }
}

/**
 * CU5: hide the overlay, wait two frames so it is not in the picture, read the main screen's tree
 * (OCR when thin) and screenshot, then send both to the conversation. Secure screens send only the app name.
 */
internal fun PhoneCapsule.Host.sendScreen() {
    val sid = currentSid() ?: return toast("先在 Hoshino 里开一个对话")
    scope.launch {
        // m2.26：卡片不收起，只在截屏那两帧藏起来（截完原样回来）。
        dot.visibility = View.INVISIBLE
        cardFrame.visibility = View.INVISIBLE
        delay(2 * 17L + 30)
        val read = runCatching { withContext(Dispatchers.Default) { controller.readMainScreen() } }
        dot.visibility = View.VISIBLE
        cardFrame.visibility = View.VISIBLE
        val (snap, frame) = read.getOrElse { return@launch toast("读不到当前屏幕：" + (it.message ?: "")) }
        withContext(Dispatchers.IO) {
            val attachments = mutableListOf<Attachment>()
            frame?.let { bmp ->
                val name = UUID.randomUUID().toString() + ".jpg"
                val file = File(File(ctx.cacheDir, "imports").apply { mkdirs() }, name)
                file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                bmp.recycle()
                attachments += Attachment(name, "此刻的屏幕.jpg", AttachmentKind.Image, "${file.length() / 1024} KB")
            }
            val text = UserScreenText.build(snap)
            runCatching { Hoshino.client.send(sid, text, attachments, options(sid)) }
                .onFailure { withContext(Dispatchers.Main) { toast("没有发出去：" + (it.message ?: "")) } }
        }
        toast("已把此刻的屏幕发给 Hoshino")
    }
}
