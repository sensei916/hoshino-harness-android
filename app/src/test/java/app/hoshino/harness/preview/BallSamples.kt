package app.hoshino.harness.preview

import app.hoshino.harness.phone.BallView
import app.hoshino.harness.phone.BallFace
import app.hoshino.harness.phone.OverlayMotion
import app.hoshino.harness.phone.BallGeometry
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.background
import app.hoshino.harness.R
import java.io.File
import org.robolectric.annotation.Config

internal fun UiPreviewScreenshots.capsuleMore(dark: Boolean) {
    theme(dark)
    val h = capsuleHost()
    screenMode(h, more = true)
    val decision = h.hostClass.getDeclaredMethod("decision", String::class.java, List::class.java).apply { isAccessible = true }
    decision.invoke(h.host, "运行命令：rm -rf ~/Download/cache", listOf<Pair<String, () -> Unit>>("允许一次" to {}, "本轮允许" to {}, "拒绝" to {}))
    drawCapsule("06d-capsule-more-approval", dark, h, "screen", 300, 600, h.field("cardFrame") as View)
}

internal fun UiPreviewScreenshots.capsuleMorph(dark: Boolean) {
    theme(dark)
    for (p in listOf(0.15f, 0.5f, 1.02f)) {
        val h = chatHost()
        val dm = app.resources.displayMetrics
        val lay = h.hostClass.getDeclaredMethod("layoutForPreview", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }
        val w = (360 * dm.density).toInt(); val ht = (500 * dm.density).toInt()
        val morph = h.hostClass.getDeclaredMethod("applyMorph", Float::class.javaPrimitiveType).apply { isAccessible = true }
        val frame = h.field("cardFrame") as View
        lay.invoke(h.host, "chat", w, ht)
        drawPhone("06i-capsule-morph-${(p * 100).toInt()}", dark, after = {
            lay.invoke(h.host, "chat", w, ht)
            h.hostClass.getDeclaredField("morphing").apply { isAccessible = true }.set(h.host, true)
            morph.invoke(h.host, p)
        }) { f -> detach(frame); f.addView(frame, FrameLayout.LayoutParams(-1, -1)) }
    }
}

internal fun UiPreviewScreenshots.ball(dark: Boolean) {
    theme(dark)
    val a = capsuleHost(); val b = capsuleHost(); val c = capsuleHost()
    val dotA = a.field("dot") as BallView
    val dotB = b.field("dot") as BallView
    val dotC = c.field("dot") as BallView
    a.hostClass.getDeclaredMethod("indicator", Int::class.javaObjectType).apply { isAccessible = true }.invoke(a.host, 0xFF0A84FF.toInt())
    dotA.setLabel("12", BallFace.textSp("12"))
    c.hostClass.getDeclaredMethod("indicator", Int::class.javaObjectType).apply { isAccessible = true }.invoke(c.host, 0xFFFF9F0A.toInt())
    dotC.setLabel("!", 16f)
    dotB.face = OverlayMotion.IDLE_ALPHA
    val dm = app.resources.displayMetrics
    fun px(v: Int) = (v * dm.density + 0.5f).toInt()
    val d = (44 * dm.density).toInt(); val room = (6 * dm.density).toInt(); val m = (4 * dm.density).toInt()
    val win = BallGeometry.windowSize(d, room)
    drawPhone("08-floating-ball", dark) { f ->
        detach(dotA); detach(dotB); detach(dotC)
        f.clipChildren = false
        f.addView(dotB, FrameLayout.LayoutParams(win, win).apply { leftMargin = BallGeometry.windowX(false, dm.widthPixels, d, room, m, true); topMargin = (dm.heightPixels * 0.35f).toInt() })
        f.addView(dotA, FrameLayout.LayoutParams(win, win).apply { leftMargin = BallGeometry.windowX(true, dm.widthPixels, d, room, m, false); topMargin = (dm.heightPixels * 0.55f).toInt() })
        f.addView(dotC, FrameLayout.LayoutParams(win, win).apply { leftMargin = BallGeometry.windowX(false, dm.widthPixels, d, room, m, false); topMargin = (dm.heightPixels * 0.70f).toInt() })
    }
    px(0)
}

internal fun UiPreviewScreenshots.scenarioLauncherIcon() {
    val size = 512
    val icon = app.getDrawable(R.mipmap.ic_launcher) as android.graphics.drawable.AdaptiveIconDrawable
    fun save(name: String, draw: (Canvas) -> Unit) {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888); draw(Canvas(bmp))
        File(out, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    // 圆角方形（squircle 近似）遮罩：直接画背景 + 前景层，再用圆角矩形裁剪，避免依赖设备的遮罩形状。
    save("09-launcher-icon.png") { cv ->
        val path = android.graphics.Path().apply { addRoundRect(0f, 0f, size.toFloat(), size.toFloat(), size * 0.225f, size * 0.225f, android.graphics.Path.Direction.CW) }
        cv.clipPath(path)
        val inset = -size / 4 // adaptive 层是 108dp，可见区 72dp：四周各外扩 1/4
        icon.background.setBounds(inset, inset, size - inset, size - inset); icon.background.draw(cv)
        icon.foreground.setBounds(inset, inset, size - inset, size - inset); icon.foreground.draw(cv)
    }
    save("09b-launcher-icon-monochrome.png") { cv ->
        cv.drawColor(0xFF3A3F4A.toInt())
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD6E3FF.toInt() }
        cv.drawCircle(size / 2f, size / 2f, size * 0.45f, paint)
        val mono = icon.monochrome!!.mutate(); mono.setTint(0xFF1B3A6B.toInt())
        val inset = -size / 4 + (size * 0.05f).toInt()
        mono.setBounds(inset, inset, size - inset, size - inset); mono.draw(cv)
    }
}
