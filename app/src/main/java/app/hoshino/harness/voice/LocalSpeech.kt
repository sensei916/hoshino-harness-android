package app.hoshino.harness.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import dev.hoshino.bridge.voice.CommandCtc
import dev.hoshino.bridge.voice.LogMel80
import dev.hoshino.bridge.voice.ScreenCommand
import java.io.Closeable
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.io.File

/** One serialized inference engine for the push-to-talk surface. No provider, network or transcript log. */
internal class LocalSpeech(model: File, vocabulary: List<String>) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val decoder = CommandCtc(vocabulary)
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        options.setInterOpNumThreads(1)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        options.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        options.addConfigEntry("session.inter_op.allow_spinning", "0")
        env.createSession(model.absolutePath, options)
    }

    @Synchronized
    fun infer(waveform: ShortArray, padding: Int = 4800, tail: Int = 6400): CommandCtc.Guess {
        val features = LogMel80.compute(waveform, padding, tail)
        val length = (features.size / LogMel80.Bands).toLong()
        try {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(features), longArrayOf(1, length, 80)).use { input ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(length)), longArrayOf(1)).use { size ->
                    session.run(mapOf("x" to input, "x_lens" to size)).use { result ->
                        val row = result.get("log_probs").get() as OnnxTensor
                        val dims = result.get("log_probs_len").get() as OnnxTensor
                        val frames = dims.longBuffer.get().toInt()
                        require(frames in 1..280)
                        val scores = FloatArray(frames * 1000)
                        try {
                            row.floatBuffer.get(scores)
                            return decoder.decode(scores, frames)
                        } finally { scores.fill(0f) }
                    }
                }
            }
        } finally { features.fill(0f) }
    }

    fun command(pcm: ShortArray): ScreenCommand? = decide(pcm).second

    /** Exact speech stays on the one-pass path. Corrections need independent agreement. */
    fun decide(pcm: ShortArray): Pair<CommandCtc.Guess, ScreenCommand?> {
        val g = infer(pcm)
        if (g.exact || g.blocked) return g to g.command
        if (g.command == null && (g.greedy.length !in 2..24 || g.confidence < -1.75f || (g.gap > 13f && !g.greedy.contains('\uFFFD')))) return g to null
        val other = infer(pcm, 2400, 3200)
        if (other.blocked) return g to null
        if (g.command != null && other.command == g.command) return g to g.command
        val candidate = g.command ?: other.command
        if (g.command != null && other.command != null) return g to null
        if (candidate == null && !g.greedy.contains('\uFFFD')) return g to null
        val stretched = ShortArray(pcm.size * 5 / 4)
        try {
            for (i in stretched.indices) {
                val j = i * 4 / 5
                val f = i * 4 % 5
                stretched[i] = ((pcm[j] * (5-f) + pcm[minOf(j+1,pcm.lastIndex)] * f) / 5).toShort()
            }
            val slow = infer(stretched, 3000, 5600)
            val cmd = slow.command ?: return g to null
            if (candidate != null) return g to candidate.takeIf { it == cmd }
            if (!slow.exact || cmd.kind != ScreenCommand.Kind.Type || cmd.arg.length < 2 || !g.greedy.endsWith(cmd.arg))
                return g to null
            val confirm = infer(stretched, 1000, 3000)
            return g to cmd.takeIf { confirm.exact && it == confirm.command && other.greedy.endsWith(cmd.arg) }
        } finally { stretched.fill(0) }
    }

    @Synchronized override fun close() = session.close()
}
