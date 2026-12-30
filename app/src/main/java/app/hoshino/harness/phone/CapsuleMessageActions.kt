// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.Hoshino
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.hoshino.harness.phone.PhoneCapsule.Approval
import app.hoshino.harness.phone.PhoneCapsule.Question

internal fun PhoneCapsule.Host.respond(a: Approval, d: ApprovalDecision) {
    approvals.value = approvals.value.filterNot { it.id == a.id }
    scope.launch(Dispatchers.IO) { runCatching { Hoshino.client.respondApproval(a.sessionId, a.id, d) } }
}

internal fun PhoneCapsule.Host.answer(q: Question, text: String) {
    questions.value = questions.value.filterNot { it.id == q.id }
    scope.launch(Dispatchers.IO) { runCatching { Hoshino.client.answerQuestion(q.sessionId, q.id, text) } }
}

/** Panel input: answer the open question, else steer the running task (CU3/RT18). */
internal fun PhoneCapsule.Host.submit() {
    val text = input.text?.toString()?.trim().orEmpty()
    if (text.isEmpty() && pendingFiles.isEmpty) return
    if (!pendingFiles.isEmpty) return sendWithAttachments(text)
    input.setText("")
    focusable(false)
    deliver(text, voice = false)
}

/**
 * m2.26 带附件发送：与主对话页同一条链路——任务在跑就插话（dsh `session/prompt mode=steer`，内容里带 image / file 块），
 * 否则作为新消息发出。发出成功才清掉这些附件和输入框（失败时都还在，可以重试）。附件不回答「待回答的问题」。
 */
internal fun PhoneCapsule.Host.sendWithAttachments(text: String) {
    val sid = currentSid() ?: return toast("先在 Hoshino 里开一个对话")
    val files = pendingFiles.list
    if (pendingFiles.hasImages && !modelSeesImages()) return toast("当前模型未开启视觉：去掉图片，或在 Hoshino 的模型设置里开启")
    val body = CapsuleAttachments.textFor(text, files)
    focusable(false)
    scope.launch(Dispatchers.IO) {
        val running = Hoshino.client.sessions.value.firstOrNull { it.id == sid }?.running == true
        runCatching { if (running) Hoshino.client.steer(sid, body, files) else Hoshino.client.send(sid, body, files, options(sid)) }
            .onSuccess { withContext(Dispatchers.Main) { pendingFiles.sent(files); if (input.text?.toString()?.trim() == text) input.setText(""); renderChips() } }
            .onFailure { withContext(Dispatchers.Main) { toast("没有发出去：" + (it.message ?: "")) } }
    }
}

internal fun PhoneCapsule.Host.modelSeesImages(): Boolean = runCatching {
    val ref = Hoshino.client.routing.value.main ?: return@runCatching true
    Hoshino.client.providers.value.firstOrNull { it.id == ref.providerId }?.models?.firstOrNull { it.id == ref.modelId }?.vision ?: true
}.getOrDefault(true)
