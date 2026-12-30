// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.hoshino.harness.core.AttachmentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import app.hoshino.harness.phone.CapsuleMetrics.CHIP_DP

internal fun PhoneCapsule.Host.toggleAttachMenu() = attachMenuShown(attachMenu.visibility != View.VISIBLE)

internal fun PhoneCapsule.Host.updateAttachMenuShown(on: Boolean) {
    if ((attachMenu.visibility == View.VISIBLE) == on) return
    attachMenu.visibility = if (on) View.VISIBLE else View.GONE
    if (on && st.motion > 0f) { attachMenu.alpha = 0f; attachMenu.animate().alpha(1f).setDuration(OverlayMotion.duration(OverlayMotion.FADE_MS, st.motion)).setInterpolator(decel).start() }
}

internal fun PhoneCapsule.Host.pick(source: CapsuleAttachInbox.Source) {
    attachMenuShown(false)
    if (pendingFiles.list.size >= CapsuleAttachments.MAX) return toast("最多 ${CapsuleAttachments.MAX} 个附件")
    focusable(false)
    OverlayLog.add("card: pick ${source.key}")
    if (!CapsuleAttachInbox.start(ctx, source)) return toast("打不开系统选择器")
    // 隐藏 / 恢复与超时都由 applyPickState 按状态机处理（蹦床没起来 4s 超时；不再按选择器包名猜）。
}

internal fun PhoneCapsule.Host.applyPickState() {
    val hide = CapsuleAttachInbox.picking
    if (hide && overlay.phase == OverlayState.Phase.Card) overlay.on(OverlayState.Event.PickStart)
    if (!hide) overlay.on(OverlayState.Event.PickEnd)
    if (hide != hiddenForPick) { if (cardAdded || !hide) setHiddenForPick(hide && cardAdded) }
    pickTick?.cancel(); pickTick = null
    CapsuleAttachInbox.nextCheckAt()?.let { at -> pickTick = scope.launch { delay((at - System.currentTimeMillis()).coerceAtLeast(0) + 16); CapsuleAttachInbox.tick(ctx) } }
    refreshVisibility()
}

internal fun PhoneCapsule.Host.setHiddenForPick(on: Boolean) {
    hiddenForPick = on
    cardFrame.visibility = if (on) View.INVISIBLE else View.VISIBLE
    cardParams.flags = if (on) cardParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else cardParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
    if (cardFrame.isAttachedToWindow) runCatching { wm.updateViewLayout(cardFrame, cardParams) }
    updateTouchRegion()
}

internal fun PhoneCapsule.Host.attachResult(r: CapsuleAttachInbox.Result) {
    OverlayLog.add("card: pick result ${r.attachments.size}${if (r.error != null) " error" else ""} cardAdded=$cardAdded")
    if (hiddenForPick) setHiddenForPick(false)
    refreshVisibility()
    // 进程被杀重建、或卡片在挂起期间被别的原因收掉了：球在就把卡片重新吐出来，附件放回去。
    if (!cardAdded && dotAdded && r.attachments.isNotEmpty()) expand()
    r.error?.let { toast(it) }
    if (r.attachments.isEmpty()) return
    val added = pendingFiles.add(r.attachments)
    if (added < r.attachments.size) toast("最多 ${CapsuleAttachments.MAX} 个附件，多出的没加")
    if (r.attachments.any { it.kind == AttachmentKind.Image } && !modelSeesImages()) toast("当前模型未开启视觉，图片发不出去")
    renderChips()
}

/** 输入框上方的附件 chip：图片 = 缩略图 + 名字，文件 = 文件图标 + 名字；右侧 ✕ 删除。 */
internal fun PhoneCapsule.Host.updateRenderChips() {
    chipList.removeAllViews()
    val items = pendingFiles.list
    chipsRow.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    for ((i, a) in items.withIndex()) {
        val image = a.kind == AttachmentKind.Image || a.kind == AttachmentKind.Camera
        val thumb: View = if (image) ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { cornerRadius = px(8).toFloat(); setColor(st.stroke) }
            clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            loadThumb(this, a.id)
        } else GlyphView(ctx, Glyph.File, st.ink2, 0)
        val chip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), 0, 0, 0)
            background = glass.background(st.fill, px(CHIP_DP).toFloat())
            contentDescription = (if (image) "图片 " else "文件 ") + a.name
            addView(thumb, LinearLayout.LayoutParams(px(28), px(28)))
            addView(TextView(ctx).apply {
                text = CapsuleAttachments.chipLabel(a.name); textSize = 13f; setTextColor(st.ink); maxLines = 1
                setPadding(px(6), 0, 0, 0)
            }, LinearLayout.LayoutParams(-2, -2))
            addView(GlyphView(ctx, Glyph.CloseSmall, st.ink3, 0, glass, st.card).apply {
                contentDescription = "移除 " + a.name; isClickable = true
                setOnClickListener { pendingFiles.remove(a.id); runCatching { File(File(ctx.cacheDir, "imports"), a.id).delete() }; renderChips() }
            }, LinearLayout.LayoutParams(px(CHIP_DP), px(CHIP_DP)))
        }
        chipList.addView(chip, LinearLayout.LayoutParams(-2, px(CHIP_DP)).apply { if (i > 0) leftMargin = px(CapsuleStyle.GAP_DP) })
    }
    updateSendButton()
    if (items.isNotEmpty()) chipsRow.post { chipsRow.fullScroll(View.FOCUS_RIGHT) }
}

internal fun PhoneCapsule.Host.loadThumb(v: ImageView, id: String) {
    scope.launch {
        val bmp = withContext(Dispatchers.IO) {
            runCatching {
                val f = File(File(ctx.cacheDir, "imports"), id)
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(f.path, o)
                var sample = 1; while (maxOf(o.outWidth, o.outHeight) / sample > px(56)) sample *= 2
                android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
        }
        if (bmp != null) v.setImageBitmap(bmp)
    }
}
