package app.hoshino.harness.voice

import android.content.Context
import app.hoshino.harness.phone.ocr.OcrModels
import dev.hoshino.bridge.voice.MicGate
import dev.hoshino.bridge.voice.ScreenCommand
import dev.hoshino.bridge.voice.VoiceWindow
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream

/** No cloud fallback. The bundled Mandarin model and a single recording stay local. */
internal object DisplayVoice {
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var engine: LocalSpeech? = null
    private var expiry: Job? = null
    private const val checksum = "32e5f17cc9a77d480f8d94bda97b7cc7a40965b6651b35385813f561a74129c8"
    private const val bytes = 62666860L
    private fun load(ctx: Context): LocalSpeech {
        val folder = File(ctx.noBackupFilesDir, "local-voice").apply { mkdirs() }
        val model = File(folder, "command-" + checksum.take(12) + ".onnx")
        if (!model.isFile || model.length() != bytes || OcrModels.sha256(model) != checksum) {
            val tmp = File.createTempFile("voice", ".pending", folder)
            try {
                ctx.assets.open("voice/model.int8.onnx").use { input ->
                    FileOutputStream(tmp).use { output -> input.copyTo(output, 65536); output.fd.sync() }
                }
                check(tmp.length() == bytes && OcrModels.sha256(tmp) == checksum)
                check(tmp.renameTo(model))
            } finally { tmp.delete() }
        }
        val words = ctx.assets.open("voice/tokens.txt").bufferedReader().use { it.readLines() }
        return LocalSpeech(model, words)
    }
    private fun acquire(ctx: Context): LocalSpeech {
        expiry?.cancel()
        val e = engine ?: load(ctx.applicationContext).also { engine = it }
        expiry = scope.launch {
            delay(90000)
            lock.withLock {
                ensureActive()
                if (engine === e) {
                    engine = null
                    e.close()
                }
            }
        }
        return e
    }
    suspend fun warm(ctx: Context) = withContext(Dispatchers.IO) { lock.withLock { acquire(ctx); Unit } }
    suspend fun recognize(ctx: Context, pcm: ShortArray): ScreenCommand? = withContext(Dispatchers.Default) {
        lock.withLock {
            ensureActive()
            acquire(ctx).command(pcm)
        }
    }
}

internal class DisplayRecording {
    private val end = CompletableDeferred<Unit>()
    private val segment = VoiceWindow()
    fun finish() { end.complete(Unit) }

    suspend fun record(meter: (Float, Boolean) -> Unit): ShortArray? {
        val recorder = PcmRecorder()
        require(MicGate.acquire(this)) { "麦克风正被使用" }
        try {
            val started = withContext(Dispatchers.IO) {
                recorder.start { chunk ->
                    try {
                        when (segment.offer(chunk)) {
                            VoiceWindow.Phase.Complete, VoiceWindow.Phase.Quiet -> end.complete(Unit)
                            else -> Unit
                        }
                    } finally { chunk.fill(0) }
                }
            }
            if (!started) throw IllegalStateException("麦克风暂时不可用")
            withTimeoutOrNull(7500L) {
                while (!end.isCompleted) {
                    meter(segment.level, segment.state == VoiceWindow.Phase.Speaking)
                    delay(40)
                }
            }
        } catch (e: Throwable) {
            segment.clear()
            throw e
        } finally {
            try { withContext(NonCancellable + Dispatchers.IO) { recorder.stop() } }
            finally {
                MicGate.release(this)
                if (!currentCoroutineContext().isActive) segment.clear()
            }
        }
        return segment.finish()
    }
}
