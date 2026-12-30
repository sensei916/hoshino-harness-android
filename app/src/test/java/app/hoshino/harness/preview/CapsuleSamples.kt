package app.hoshino.harness.preview

import app.hoshino.harness.phone.CapsuleAttachments
import app.hoshino.harness.phone.AspectBox
import app.hoshino.harness.phone.CornerGrips
import app.hoshino.harness.phone.CapsuleSize
import app.hoshino.harness.core.AttachmentKind
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import app.hoshino.harness.phone.MiniChatLog
import app.hoshino.harness.phone.PhoneAccessibilityService
import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.HarnessEvent
import java.io.File
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import app.hoshino.harness.preview.UiPreviewScreenshots.Capsule

internal fun UiPreviewScreenshots.capsuleHost(): Capsule {
    val service = Robolectric.buildService(PhoneAccessibilityService::class.java).create().get()
    val hostClass = Class.forName("app.hoshino.harness.phone.PhoneCapsule\$Host")
    val ctor = hostClass.getDeclaredConstructor(PhoneAccessibilityService::class.java).apply { isAccessible = true }
    return Capsule(hostClass, ctor.newInstance(service))
}

/** 手机尺寸画布：浅/深灰底示意下层桌面，[place] 把视图放进去；按真机一样 measure/layout/draw 写 PNG。 */
internal fun UiPreviewScreenshots.drawPhone(name: String, dark: Boolean, after: () -> Unit = {}, place: (FrameLayout) -> Unit) {
    val dm = app.resources.displayMetrics
    val frame = FrameLayout(app).apply { setBackgroundColor(if (dark) 0xFF2A2A30.toInt() else 0xFFD9DCE3.toInt()) }
    place(frame)
    frame.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
    frame.layout(0, 0, dm.widthPixels, dm.heightPixels)
    after()
    org.robolectric.shadows.ShadowLooper.idleMainLooper(3, java.util.concurrent.TimeUnit.SECONDS)
    frame.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
    frame.layout(0, 0, dm.widthPixels, dm.heightPixels)
    val bmp = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
    frame.draw(Canvas(bmp))
    File(out, "$name-${if (dark) "dark" else "light"}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

internal fun UiPreviewScreenshots.detach(v: View) { (v.parent as? android.view.ViewGroup)?.removeView(v) }

internal fun UiPreviewScreenshots.capsule(dark: Boolean) {
    theme(dark)
    val h = chatHost()
    val frame = h.field("cardFrame") as View
    drawCapsule("06-capsule-mini-chat", dark, h, "chat", 360, 500, frame)
}

/** m2.26：卡片在舞台里按给定尺寸（dp）摆好；先排一次版拿到真实高度，再按它摆第二次（与真机 onCardLaidOut 一致）。 */
internal fun UiPreviewScreenshots.drawCapsule(name: String, dark: Boolean, h: Capsule, mode: String, wDp: Int, hDp: Int, frame: View, before: () -> Unit = {}) {
    val dm = app.resources.displayMetrics
    val lay = h.hostClass.getDeclaredMethod("layoutForPreview", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }
    val w = (wDp * dm.density).toInt(); val ht = (hDp * dm.density).toInt()
    lay.invoke(h.host, mode, w, ht)
    drawPhone(name, dark, after = {
        before()
        Thread.sleep(300)
        lay.invoke(h.host, mode, w, ht)
        (h.field("chatScroll") as android.widget.ScrollView).fullScroll(View.FOCUS_DOWN)
    }) { f -> detach(frame); f.addView(frame, FrameLayout.LayoutParams(-1, -1)) }
}

internal fun UiPreviewScreenshots.chatHost(): Capsule {
    val sid = "capsule-demo"
    val h = capsuleHost()
    h.hostClass.getDeclaredField("capsuleSid").apply { isAccessible = true }.set(h.host, sid)
    val log = h.field("chatLog") as MiniChatLog
    listOf(
        HarnessEvent.UserMessage(sid, "u1", "打开汽水音乐，静音看 30 条广告领金币", emptyList()),
        HarnessEvent.Notice(sid, "error:1", "请求未完成：连接模型服务失败，重试后仍然不通。请检查网络和 Base URL。"),
        HarnessEvent.UserMessage(sid, "u2", "帮我把微信今天的群文件存到「下载」，只要 PDF", emptyList()),
        HarnessEvent.AssistantDelta(sid, "a2", "好了，季度报告.pdf 已保存到 下载/微信，跳过了 2 张图片。"),
    ).forEach { log.onEvent(it) }
    (h.field("title") as TextView).text = "接着「汽水音乐看广告领金币」"
    h.call("applyChatMode")
    return h
}

internal fun UiPreviewScreenshots.capsuleAttach(dark: Boolean) {
    theme(dark)
    val h = chatHost()
    val dir = java.io.File(app.cacheDir, "imports").apply { mkdirs() }
    val id = "00000000-0000-0000-0000-000000000001.jpg"
    java.io.File(dir, id).outputStream().use { demoShot().compress(Bitmap.CompressFormat.JPEG, 80, it) }
    val pending = h.field("pendingFiles") as CapsuleAttachments
    pending.add(listOf(Attachment(id, "IMG_20261201_190412.jpg", AttachmentKind.Image, "84 KB"), Attachment("10000000-0000-0000-0000-000000000002", "2026Q4经营分析.pdf", AttachmentKind.File, "1.2 MB")))
    h.call("renderChips")
    h.hostClass.getDeclaredMethod("attachMenuShown", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(h.host, true)
    (h.field("attachMenu") as View).alpha = 1f
    drawCapsule("06e-capsule-attach", dark, h, "chat", 360, 560, h.field("cardFrame") as View)
}

internal fun UiPreviewScreenshots.capsuleSizes(dark: Boolean) {
    theme(dark)
    val a = chatHost()
    drawCapsule("06f-capsule-chat-min", dark, a, "chat", 264, 240, a.field("cardFrame") as View)
    val b = chatHost()
    drawCapsule("06g-capsule-chat-large", dark, b, "chat", 384, 680, b.field("cardFrame") as View)
}

/** 演示画面：一张模拟 App 界面的位图，放进后备 ImageView（与零拷贝 TextureView 同一个圆角容器）。 */
internal fun UiPreviewScreenshots.demoShot(): Bitmap = Bitmap.createBitmap(540, 1200, Bitmap.Config.ARGB_8888).also { b ->
    val cv = Canvas(b); val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    cv.drawColor(0xFFEDEDED.toInt())
    p.color = 0xFF07C160.toInt(); cv.drawRect(0f, 0f, 540f, 150f, p)
    for (i in 0 until 9) { p.color = 0xFFFFFFFF.toInt(); cv.drawRect(0f, 170f + i * 112f, 540f, 270f + i * 112f, p); p.color = 0xFFB9C3CF.toInt(); cv.drawRoundRect(24f, 186f + i * 112f, 92f, 254f + i * 112f, 10f, 10f, p); p.color = 0xFF9AA0A6.toInt(); cv.drawRect(112f, 200f + i * 112f, 420f, 220f + i * 112f, p) }
}

/** 把卡片摆成「有虚拟屏」的样子（display 在 JVM 上拿不到，按 applyChatMode 的结果手动设）。 */
internal fun UiPreviewScreenshots.screenMode(h: Capsule, takeover: Boolean = false, more: Boolean = false) {
    (h.field("title") as TextView).text = if (takeover) "你在操作 · AI 已暂停" else "正在操作 微信"
    (h.field("elapsed") as TextView).text = "0:42"
    (h.field("current") as TextView).text = "点击「文件传输助手」"
    (h.field("previewArea") as View).visibility = View.VISIBLE
    (h.field("previewArea") as AspectBox).setSource(540, 1200)
    (h.field("chatScroll") as View).visibility = View.GONE
    (h.field("newChatButton") as View).visibility = View.GONE
    (h.field("placeholder") as View).visibility = View.GONE
    (h.field("controls") as View).visibility = View.VISIBLE
    (h.field("takeButton") as View).visibility = View.VISIBLE
    (h.field("statusRow") as View).visibility = View.VISIBLE
    (h.field("moreScroll") as View).visibility = if (more) View.VISIBLE else View.GONE
    if (takeover) {
        h.hostClass.getDeclaredMethod("showTakeover", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(h.host, true)
        (h.field("takeButton") as TextView).text = "交还"
    }
    (h.field("fallbackView") as android.widget.ImageView).apply { visibility = View.VISIBLE; scaleType = android.widget.ImageView.ScaleType.FIT_XY; setImageBitmap(demoShot()) }
}

internal fun UiPreviewScreenshots.capsuleScreen(dark: Boolean) {
    theme(dark)
    val h = capsuleHost()
    screenMode(h)
    drawCapsule("06b-capsule-virtual-screen", dark, h, "screen", 288, 640, h.field("cardFrame") as View)
}

internal fun UiPreviewScreenshots.capsuleScreenResized(dark: Boolean) {
    theme(dark)
    val h = capsuleHost()
    screenMode(h)
    val grips = h.field("grips") as CornerGrips
    grips.all = true; grips.active = CapsuleSize.Corner.BottomRight
    drawCapsule("06h-capsule-screen-resized", dark, h, "screen", 380, 420, h.field("cardFrame") as View)
}

internal fun UiPreviewScreenshots.capsuleTakeover(dark: Boolean) {
    theme(dark)
    val h = capsuleHost()
    screenMode(h, takeover = true)
    drawCapsule("06c-capsule-takeover", dark, h, "screen", 320, 700, h.field("cardFrame") as View)
}
