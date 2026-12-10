package app.hoshino.harness.phone

import android.content.ComponentName
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/** m2.36 AI「媒体与感官」工具 phone_media：读正在播放（任意 App 的 MediaSession）、播放/暂停/下一首/上一首/停止/跳转/单个 App 音量、手电筒、振动、本机朗读。
 *  读取会话需要「通知使用权」（已有 HoshinoNotificationService 授权即可）。 */
object AgentMedia {
    private fun sessions(ctx: Context): Result<List<MediaController>> {
        val svc = HoshinoNotificationService.instance
            ?: return Result.failure(IllegalStateException("需要先在系统设置里给 Hoshino 开「通知使用权」（phone_intent settings notification_listener）"))
        return runCatching { (ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager).getActiveSessions(ComponentName(ctx, svc.javaClass)) }
    }

    private fun describe(c: MediaController): JSONObject {
        val m = c.metadata; val st = c.playbackState
        val state = when (st?.state) { PlaybackState.STATE_PLAYING -> "playing"; PlaybackState.STATE_PAUSED -> "paused"; PlaybackState.STATE_STOPPED -> "stopped"
            PlaybackState.STATE_BUFFERING -> "buffering"; null -> "none"; else -> "other" }
        val dur = m?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        return JSONObject().put("package", c.packageName).put("state", state)
            .put("title", m?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) ?: "")
            .put("artist", m?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) ?: "")
            .put("album", m?.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM) ?: "")
            .put("position", MediaSpec.fmt(st?.position ?: 0)).put("duration", if (dur > 0) MediaSpec.fmt(dur) else "")
    }

    /** 优先指定包名，其次正在播放的，其次排第一的会话。 */
    private fun pick(list: List<MediaController>, pkg: String): MediaController? =
        if (pkg.isNotEmpty()) list.firstOrNull { it.packageName == pkg }
        else list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()

    suspend fun handle(ctx: Context, body: JSONObject): JSONObject = withContext(Dispatchers.Main) {
        val op = MediaSpec.op(body.optString("op")).getOrElse { return@withContext JSONObject().put("error", it.message) }
        val pkg = body.optString("package")
        fun fail(m: String) = JSONObject().put("error", m)
        when (op) {
            "sessions", "now_playing" -> {
                val l = sessions(ctx).getOrElse { return@withContext fail(it.message ?: "读取失败") }
                if (op == "now_playing") {
                    val c = pick(l, pkg) ?: return@withContext JSONObject().put("playing", false).put("note", "没有活动的媒体会话")
                    JSONObject().put("playing", c.playbackState?.state == PlaybackState.STATE_PLAYING).put("session", describe(c))
                } else JSONObject().put("count", l.size).put("sessions", JSONArray(l.map { describe(it) }))
            }
            "play", "pause", "toggle", "next", "prev", "stop", "seek", "volume_app" -> {
                val l = sessions(ctx).getOrElse { return@withContext fail(it.message ?: "读取失败") }
                val c = pick(l, pkg) ?: return@withContext fail(if (pkg.isNotEmpty()) "没有找到 $pkg 的媒体会话" else "没有活动的媒体会话")
                val t = c.transportControls
                when (op) {
                    "play" -> t.play(); "pause" -> t.pause(); "next" -> t.skipToNext(); "prev" -> t.skipToPrevious(); "stop" -> t.stop()
                    "toggle" -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) t.pause() else t.play()
                    "seek" -> {
                        val sk = MediaSpec.seek(if (body.has("position_ms")) body.getLong("position_ms") else null, if (body.has("delta_ms")) body.getLong("delta_ms") else null)
                            .getOrElse { return@withContext fail(it.message ?: "参数错误") }
                        val dur = c.metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L
                        t.seekTo(MediaSpec.clampSeek(sk, c.playbackState?.position ?: 0, dur))
                    }
                    "volume_app" -> {
                        val vi = c.playbackInfo ?: return@withContext fail("该会话不支持音量")
                        if (!body.has("percent")) return@withContext JSONObject().put("package", c.packageName).put("volume", vi.currentVolume).put("max", vi.maxVolume)
                        c.setVolumeTo((body.getInt("percent").coerceIn(0, 100) * vi.maxVolume + 50) / 100, 0)
                    }
                }
                PhoneConsent.of(ctx).audit("media $op ${c.packageName}")
                JSONObject().put("ok", true).put("op", op).put("package", c.packageName)
            }
            "torch" -> {
                val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                    ?: return@withContext fail("这台手机没有闪光灯")
                val on = body.optBoolean("on", true)
                runCatching { cm.setTorchMode(id, on) }.fold({ JSONObject().put("ok", true).put("torch", on).put("note", "手电筒会在相机被占用时自动熄灭") }, { fail("手电筒失败：" + (it.message ?: "")) })
            }
            "vibrate" -> {
                if (ctx.checkSelfPermission(android.Manifest.permission.VIBRATE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    return@withContext fail("应用未获系统振动权限")
                }
                val v = if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
                    else @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (!v.hasVibrator()) return@withContext fail("这台手机没有振动马达")
                val arr = body.optJSONArray("pattern")?.let { a -> (0 until a.length()).map { a.optLong(it) } }
                val pat = MediaSpec.vibratePattern(if (body.has("ms")) body.getLong("ms") else null, arr)
                if (!vibrateIfPermitted(ctx, v, pat)) return@withContext fail("应用未获系统振动权限")
                JSONObject().put("ok", true).put("total_ms", pat.sum())
            }
            else -> speak(ctx, body)
        }
    }

    // The app does not request new privileges. The call is guarded at this boundary
    // because lint otherwise treats the missing manifest declaration as unconditional.
    @android.annotation.SuppressLint("MissingPermission")
    private fun vibrateIfPermitted(ctx: Context, vibrator: Vibrator, pattern: LongArray): Boolean {
        if (ctx.checkSelfPermission(android.Manifest.permission.VIBRATE) != android.content.pm.PackageManager.PERMISSION_GRANTED) return false
        return runCatching { vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1)) }.isSuccess
    }

    private suspend fun speak(ctx: Context, body: JSONObject): JSONObject {
        val text = MediaSpec.speakText(body.optString("text")).getOrElse { return JSONObject().put("error", it.message) }
        val ready = suspendCancellableCoroutine<TextToSpeech?> { cont ->
            var tts: TextToSpeech? = null
            tts = TextToSpeech(ctx.applicationContext) { st -> if (cont.isActive) cont.resume(if (st == TextToSpeech.SUCCESS) tts else null) }
            cont.invokeOnCancellation { tts?.shutdown() }
        } ?: return JSONObject().put("error", "手机没有可用的语音合成引擎")
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        ready.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { done.complete(Unit) }
            @Deprecated("x") override fun onError(id: String?) { done.complete(Unit) }
        })
        ready.speak(text, TextToSpeech.QUEUE_FLUSH, null, "hoshino-media")
        PhoneConsent.of(ctx).audit("media speak ${text.length} chars")
        val finished = withTimeoutOrNull(60_000) { done.await(); true } ?: false
        ready.shutdown()
        return JSONObject().put("ok", true).put("chars", text.length).put("finished", finished)
    }
}
