package app.hoshino.harness.ui.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hoshino.harness.core.DesktopFrameEnvelope
import app.hoshino.harness.core.DesktopFramePacket
import app.hoshino.harness.core.DesktopRemoteClient
import app.hoshino.harness.core.DesktopRemotePairing
import app.hoshino.harness.core.DesktopRemotePeer
import app.hoshino.harness.core.DesktopRemoteProtocol
import app.hoshino.harness.core.DesktopRemoteStatus
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SecureKeyScope
import app.hoshino.harness.ui.theme.HoshinoTheme
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun decodeDesktopFrame(png: ByteArray, expectedWidth: Int? = null, expectedHeight: Int? = null): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
    if (bounds.outMimeType != "image/png" || bounds.outWidth !in 1..DesktopRemoteProtocol.maxWidth ||
        bounds.outHeight !in 1..DesktopRemoteProtocol.maxHeight ||
        expectedWidth != null && bounds.outWidth != expectedWidth ||
        expectedHeight != null && bounds.outHeight != expectedHeight) throw IOException("Invalid bounded frame")
    val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false }
    return BitmapFactory.decodeByteArray(png, 0, png.size, options) ?: throw IOException("PNG decode failed")
}

private fun failure(e: Exception, duringPair: Boolean = false): String = when {
    e is SSLException -> "安全连接未建立。请核对电脑地址和本次配对串，不要继续使用旧串。"
    e is DesktopRemoteStatus && e.status in listOf(401,403,409,410) ->
        "电脑未授权这次请求，或本次授权已结束。请在电脑端重新开启共享并获取新串。"
    e is DesktopRemoteStatus && e.status == 429 -> "电脑端暂时限制了请求。本次连接已停止，不会自动重试。"
    duringPair -> "没能配对。请确认电脑端已共享、手机能到达该私网地址，再用新的配对串连接。"
    else -> "共享已中断，已停止接收并清除画面。请在电脑端确认共享状态后重新配对。"
}

@Composable
internal fun DesktopRemotePanel(
    onBack: () -> Unit,
    createPeer: (DesktopRemotePairing) -> DesktopRemotePeer = ::DesktopRemoteClient,
) {
    SecureKeyScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var raw by remember { mutableStateOf("") } // never rememberSaveable
    val parsed = remember(raw) { runCatching { DesktopRemotePairing.parse(raw) }.getOrNull() }
    var peer by remember { mutableStateOf<DesktopRemotePeer?>(null) }
    var endpoint by remember { mutableStateOf("") }
    var paired by remember { mutableStateOf(false) }
    var allowTap by remember { mutableStateOf(false) }
    var tapArmed by remember { mutableStateOf(false) }
    var tapJob by remember { mutableStateOf<Job?>(null) }
    var paused by remember { mutableStateOf(false) }
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    var note by remember { mutableStateOf("") }

    fun disarm() { tapArmed = false; tapJob?.cancel(); tapJob = null }
    fun reset(message: String) {
        val old = peer
        peer = null; raw = ""; endpoint = ""; paired = false; allowTap = false
        disarm(); paused = false; image = null; note = message
        old?.close() // immediate local cancellation, best-effort remote revocation, PC enforces expiry independently
    }
    fun leave() { reset(""); onBack() }
    BackHandler { leave() }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY)
                reset("已停止共享查看，配对串和画面均已清除。")
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); reset("") }
    }

    LaunchedEffect(peer) {
        val current = peer ?: return@LaunchedEffect
        try {
            val manual = current.pair()
            if (peer === current) { paired = true; allowTap = manual; note = "" }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (peer === current) reset(failure(e, duringPair = true)) }
    }
    LaunchedEffect(peer, paired, paused) {
        val current = peer ?: return@LaunchedEffect
        if (!paired || paused) return@LaunchedEffect
        try {
            // This state belongs to one uninterrupted view; leave/pause creates a new keyframe-only session.
            var base: Bitmap? = null
            var sequence: Long? = null
            var idle = 0
            while (peer === current && !paused) {
                val packet = current.framePacket(sequence)
                when (packet) {
                    is DesktopFramePacket.Full -> {
                        val received = withContext(Dispatchers.Default) { decodeDesktopFrame(packet.png) }
                        base = received
                        sequence = packet.sequence
                        idle = 0
                    }
                    is DesktopFramePacket.Patch -> {
                        val previous = base
                        val rect = packet.rect
                        if (previous == null || sequence != packet.base || !rect.fits(previous.width, previous.height)) {
                            base = null
                            sequence = null
                            idle = 0
                            image = null
                            continue
                        }
                        val composed = withContext(Dispatchers.Default) {
                            val patch = decodeDesktopFrame(packet.png, rect.width, rect.height)
                            try {
                                val next = previous.copy(Bitmap.Config.ARGB_8888, true)
                                    ?: throw IOException("Cannot allocate bounded frame")
                                val paint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
                                Canvas(next).drawBitmap(patch, rect.x.toFloat(), rect.y.toFloat(), paint)
                                next
                            } finally { patch.recycle() }
                        }
                        base = composed
                        sequence = packet.sequence
                        idle = 0
                    }
                    is DesktopFramePacket.Idle -> {
                        if (packet.sequence != sequence || base == null) throw IOException("Missing base frame")
                        idle = (idle + 1).coerceAtMost(8)
                    }
                    DesktopFramePacket.Resync -> {
                        base = null
                        sequence = null
                        idle = 0
                        image = null
                        continue
                    }
                }
                if (packet !is DesktopFramePacket.Idle && peer === current && !paused) image = base?.asImageBitmap()
                delay(if (sequence == null) 300L else DesktopFrameEnvelope.idleDelay(idle))
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (peer === current && !paused) reset(failure(e)) }
    }

    val type = HoshinoTheme.type
    val colors = HoshinoTheme.colors
    PageScaffold("已配对画面", ::leave, subtitle = "电脑端演示应用") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (peer == null) {
                Text("只看电脑端主动共享的演示应用，不会录制整个桌面。手机和电脑需要位于同一局域网，或已连通的私有组网。", style = type.body, color = colors.text2)
                HTextField(raw, { raw = it.take(513); note = "" }, label = "本次配对串", password = true,
                    placeholder = "hoshino-pc://pair?…", hint = "从自己的电脑端手动填入。不会保存或自动读取剪贴板。")
                if (raw.isNotEmpty() && parsed == null)
                    Text("格式不对：需要完整的私网配对串，不能用网址或旧版连接令牌。", style = type.caption, color = colors.danger)
                parsed?.let { Text("即将连接：${it.host}:${it.port}", style = type.caption, color = colors.text2) }
                HButton("配对并查看", {
                    val target = parsed
                    if (target != null && peer == null && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        raw = ""; note = ""
                        try { endpoint = "${target.host}:${target.port}"; peer = createPeer(target) }
                        catch (e: Exception) { target.discard(); reset(failure(e, duringPair = true)) }
                    }
                }, style = BtnStyle.Primary, enabled = parsed != null)
            } else {
                Text(if (!paired) "正在验证电脑身份…" else if (paused) "画面已暂停" else
                    if (allowTap) "已配对 · 电脑允许手动点按" else "已配对 · 仅查看", style = type.title, color = colors.text)
                Text(endpoint, style = type.caption, color = colors.text2)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (paired) HButton(if (paused) "继续查看" else "暂停画面", {
                        disarm(); image = null; paused = !paused; note = ""
                    }, compact = true)
                    HButton(if (paired) "断开并清除" else "取消连接", { reset("已断开，手机上的画面和授权已清除。") },
                        compact = true, style = BtnStyle.DangerSoft)
                }
                if (paired && allowTap && !paused) HButton(if (tapArmed) "关闭手动点按" else "开启手动点按", {
                    if (tapArmed) disarm() else tapArmed = true
                    note = ""
                }, enabled = image != null, compact = true)
                if (paired && !paused && image == null) Text("等待电脑传来第一帧…", style = type.caption, color = colors.text2)
                val shown = image
                val current = peer
                if (shown != null && current != null) {
                    // Fill the exact source aspect ratio. No letterbox / system chrome coordinate can reach the PC.
                    val touches = if (!tapArmed || !allowTap || paused) Modifier else Modifier.pointerInput(current, shown.width, shown.height) {
                        detectTapGestures { point ->
                            if (!tapArmed || !allowTap || paused || peer !== current || tapJob?.isActive == true ||
                                size.width <= 0 || size.height <= 0 ||
                                point.x !in 0f..size.width.toFloat() || point.y !in 0f..size.height.toFloat()) return@detectTapGestures
                            val x = point.x.toDouble() / size.width
                            val y = point.y.toDouble() / size.height
                            tapJob = scope.launch {
                                try { current.tap(x,y) }
                                catch (e: CancellationException) { throw e }
                                catch (e: Exception) {
                                    if (peer === current && !paused) {
                                        if (e is DesktopRemoteStatus && e.status == 429) note = "点按太快，本次未发送成功，不会重放。"
                                        else reset(failure(e))
                                    }
                                }
                            }
                        }
                    }
                    Image(shown, "电脑共享的演示应用画面", Modifier.fillMaxWidth()
                        .aspectRatio(shown.width.toFloat() / shown.height).then(touches), contentScale = ContentScale.FillBounds)
                    Text(if (tapArmed) "仅把你在画面内的单次点按发给演示应用。" else
                        "仅查看。离开本页或将应用切到后台会断开。", style = type.caption, color = colors.text2)
                }
            }
            if (note.isNotEmpty()) Text(note, style = type.caption, color = colors.text2)
        }
    }
}
