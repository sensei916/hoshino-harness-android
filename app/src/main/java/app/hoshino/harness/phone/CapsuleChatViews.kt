// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.hoshino.harness.core.Hoshino
import java.io.File
import app.hoshino.harness.phone.CapsuleMetrics.HEADER_DP

internal fun PhoneCapsule.Host.buildTitle() = TextView(ctx).apply {
    setTextColor(st.ink); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL); textSize = 16f
    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
}

internal fun PhoneCapsule.Host.currentSid(): String? = capsuleSid ?: controller.state.value.sessionId ?: Hoshino.client.preferredSessionId

internal fun PhoneCapsule.Host.buildMcpButton() = ui.pill("MCP", CapsuleWidgets.Kind.Link) {
    showingMcp = !showingMcp
    applyChatMode()
    bindPreview()
}.apply { visibility = View.GONE }

internal fun PhoneCapsule.Host.buildChatScroll() = android.widget.ScrollView(ctx).apply {
    isClickable = true; isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
    // 顶部淡出而不是硬切（m2.23 第一行被滚动区上沿切掉半行）。
    isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(px(20))
    addView(chatList, ViewGroup.LayoutParams(-1, -2))
}

/** 点 ＋ 后在输入行上方出现的一行：照片 / 文件 / 此刻屏幕（m2.19 的「发此刻屏幕」收进这里）。 */

internal fun PhoneCapsule.Host.buildAttachMenu() = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; isClickable = true
    addView(ui.pill("照片") { pick(CapsuleAttachInbox.Source.Photo) }, LinearLayout.LayoutParams(0, px(CapsuleStyle.BUTTON_DP), 1f))
    addView(ui.pill("文件") { pick(CapsuleAttachInbox.Source.File) }, LinearLayout.LayoutParams(0, px(CapsuleStyle.BUTTON_DP), 1f).apply { leftMargin = px(CapsuleStyle.GAP_DP) })
    addView(ui.pill("此刻屏幕") { attachMenuShown(false); sendScreen() }, LinearLayout.LayoutParams(0, px(CapsuleStyle.BUTTON_DP), 1f).apply { leftMargin = px(CapsuleStyle.GAP_DP) })
}

internal fun PhoneCapsule.Host.buildChipsRow() = android.widget.HorizontalScrollView(ctx).apply {
    isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; visibility = View.GONE; isClickable = true
    isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(px(16))
    addView(chipList, ViewGroup.LayoutParams(-2, -1))
}

/** 有字或有附件时才出现的发送键（只有键盘发送键时，光有附件没法发）。 */

internal fun PhoneCapsule.Host.buildSendButton() = GlyphView(ctx, Glyph.Send, st.onAccent, st.accent, glass).apply {
    contentDescription = "发送"; isClickable = true; isFocusable = true; visibility = View.GONE
    setOnClickListener { submit() }
}

internal fun PhoneCapsule.Host.buildBackToApp() = ui.pill("回到 Hoshino", CapsuleWidgets.Kind.Link) {
    ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let { i -> i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK); runCatching { ctx.startActivity(i) } }
    collapse()
}

internal fun PhoneCapsule.Host.buildLogo() = FrameLayout(ctx).apply {
    background = glass.background(if (st.dark) 0xFF2C2C2E.toInt() else 0xFF1D1D1F.toInt(), corner = 0f, oval = true)
    addView(ImageView(ctx).apply { setImageResource(app.hoshino.harness.R.drawable.ic_hoshino_mark_mono); imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) },
        FrameLayout.LayoutParams(px(16), px(16), Gravity.CENTER))
}

/** Title bar: drag = move, single tap = 更多, double tap = minimize (m2.9.2, [TapClassifier]). */

internal fun PhoneCapsule.Host.buildHeader() = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    minimumHeight = px(HEADER_DP)
    // Mika 式：圆形 logo + 单行标题 + 蓝字「新对话」（只在对话模式）+ ✕。全部 44dp 触控高。
    addView(logo, LinearLayout.LayoutParams(px(28), px(28)).apply { rightMargin = px(10); leftMargin = px(2) })
    addView(title, LinearLayout.LayoutParams(0, -2, 1f)); addView(mcpButton, LinearLayout.LayoutParams(-2, px(HEADER_DP)))
    addView(newChatButton, LinearLayout.LayoutParams(-2, px(HEADER_DP)))
    addView(minimizeButton, LinearLayout.LayoutParams(px(HEADER_DP), px(HEADER_DP)).apply { rightMargin = -px(8) })
    contentDescription = "拖动移动面板；单击展开更多；双击收回悬浮球"
}
