// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.hoshino.harness.core.Hoshino
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun PhoneCapsule.Host.renderChat() {
    chatList.removeAllViews()
    val lines = chatLog.lines(currentSid())
    if (lines.isEmpty()) { chatList.addView(chatEmpty); renderedLines = 0; return }
    for ((i, l) in lines.withIndex()) {
        // m2.21：用户 = 实心强调色气泡 + 白字 + 右下尾角；AI = 无底（浅色）/ 淡底（深色）正文，和参考图一致。
        val bubble = TextView(ctx).apply {
            text = l.text.take(600); textSize = 15f
            setLineSpacing(px(2).toFloat(), 1f)
            setTextColor(st.ink)
            setPadding(px(if (l.user || st.answer != 0) 14 else 2), px(9), px(14), px(9))
            background = GradientDrawable().apply { cornerRadii = st.bubbleRadii(l.user, dp); setColor(if (l.user) st.userBubble else st.answer) }
        }
        l.status?.let { stText ->
            // AI 这条上方的小灰字状态（没办成 / 已停止）。
            chatList.addView(TextView(ctx).apply { text = stText; textSize = 12f; setTextColor(st.ink3); setPadding(px(2), 0, 0, 0) },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(10) })
        }
        if (l.text.isBlank()) continue
        chatList.addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (l.user) Gravity.END else Gravity.START
            topMargin = if (l.status != null) px(2) else px(8); if (l.user) leftMargin = px(40) else rightMargin = px(24)
        })
        // 新出现的那几条淡入上移（动效强度「关闭」时不动）。
        if (i >= renderedLines && renderedLines > 0 && st.motion > 0f) {
            bubble.alpha = 0f; bubble.translationY = px(8).toFloat()
            bubble.animate().alpha(1f).translationY(0f).setDuration(OverlayMotion.duration(OverlayMotion.IN_MS, st.motion)).setInterpolator(decel).start()
        }
    }
    renderedLines = lines.size
    chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
}

internal fun PhoneCapsule.Host.newChat() {
    val base = currentSid()?.let { sid -> Hoshino.client.sessions.value.firstOrNull { it.id == sid } } ?: Hoshino.client.sessions.value.firstOrNull()
        ?: return toast("先在 Hoshino 里开一个对话")
    scope.launch(Dispatchers.IO) {
        runCatching { Hoshino.client.createSession(base.workspaceId, base.presetId, base.tier) }
            .onSuccess { s -> withContext(Dispatchers.Main) { capsuleSid = s.id; renderChat(); toast("已开新对话") } }
            .onFailure { withContext(Dispatchers.Main) { toast("没开成：" + (it.message ?: "")) } }
    }
}
