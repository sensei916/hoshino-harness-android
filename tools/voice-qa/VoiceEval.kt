package app.hoshino.harness.voice

import dev.hoshino.bridge.voice.LogMel80
import dev.hoshino.bridge.voice.ScreenVoiceLabels
import dev.hoshino.bridge.voice.ScreenCommand
import dev.hoshino.bridge.voice.VoiceWindow
import dev.hoshino.bridge.voice.ScreenGrammar
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Run only with synthetic WAV files created by the test fixture generator. */
fun main(args: Array<String>) {
    val base = File(args[0])
    val suite = File(args[1])
    val fixtures = File(args[2])
    val waveTest = File(args[3])
    fun samples(f: File): ShortArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        require(b.getInt(24) == 16000 && b.getShort(34).toInt() == 16 && b.getShort(22).toInt() == 1)
        b.position(44)
        return ShortArray(b.remaining()/2).also { b.asShortBuffer().get(it) }
    }
    val sample = samples(waveTest.resolve("00.wav"))
    val actual = LogMel80.compute(sample)
    val ref = ByteBuffer.wrap(waveTest.resolve("fbank-test.float").readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    check(actual.size == ref.remaining())
    val error = actual.indices.map { abs(actual[it] - ref[it]) }
    println("feature\t" + actual.size + "\t" + error.average() + "\t" + error.maxOrNull())
    check(error.average() < 0.001 && error.maxOrNull()!! < .05)
    val modelStart = System.nanoTime()
    LocalSpeech(base.resolve("model.int8.onnx"), base.resolve("tokens.txt").readLines()).use { engine ->
        println("load_ms\t" + (System.nanoTime() - modelStart)/1e6)
        // Same fixed test screen for every sample, including negatives and unrelated alternatives.
        val buttons="搜索 取消 设置 退出 导航 确定 收藏 应用 工具 文件 返回 主页 相册 发送 添加 编辑 关闭 播放 更多 全部 帮助 邮件 收件箱 下载 收起 通话 选择 保存 文档 确认 联系人 发现 朋友".split(' ')
        val apps="相机 地图 日历 时间 时钟 计算器 电话 相册 图库 笔记 邮箱 提醒事项 文档管理 工具箱".split(' ')
        for ((i, line) in fixtures.readLines().withIndex()) {
            val (id, label, ideal) = line.split('\t')
            val original = samples(if (id.startsWith("seed")) waveTest.resolve(id.removePrefix("seed") + ".wav") else suite.resolve(id + ".wav"))
            val detector = VoiceWindow()
            val input = ShortArray(4000) + original + ShortArray(12000)
            for (offset in input.indices step 800) detector.offer(input.copyOfRange(offset, minOf(offset + 800, input.size)))
            val captured = detector.finish()
            val pcm = if (args.last() == "vad") captured ?: ShortArray(16000) else original
            val start = System.nanoTime()
            val (g, recognized) = engine.decide(pcm)
            val raw = if (args.last() == "vad" && captured == null) null else recognized
            val result = raw?.takeIf { ScreenVoiceLabels.applicable(it, if (it.kind==ScreenCommand.Kind.Open) apps else buttons) }
            val ms = (System.nanoTime() - start)/1e6
            val expected = if (ideal == "-") null else requireNotNull(ScreenGrammar.parse(ideal)) { "missing $i" }
            val state = when {
                result == null && expected == null -> "reject"
                result == null -> "miss"
                result == expected -> "ok"
                else -> "wrong"
            }
            println(listOf("record", id, label, ideal, state, result?.kind ?: "-", g.greedy, g.phrase, g.gap, g.margin, g.confidence, ms, if(raw!=null && raw!=result) "label_rejected" else "-").joinToString("\t"))
            pcm.fill(0)
        }
    }
}
