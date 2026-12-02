package app.hoshino.harness.phone

/**
 * m2.27 动画帧耗时自测：形变（吐出 / 吸入）期间每帧记一次时间，结束时给出帧数、最长帧间隔、掉帧数，
 * 写进 [OverlayLog]（诊断页 / 崩溃记录 / self_inspect 都能看到）。纯数据，JVM 可测。
 * 掉帧 = 帧间隔 > 1.5 × 预期帧间隔（120Hz ≈ 8.3ms，60Hz ≈ 16.7ms）。
 */
class FrameStats(private val expectedNs: Long = 16_666_667L) {
    private var last = 0L
    var frames = 0; private set
    var maxGapNs = 0L; private set
    var janks = 0; private set

    fun reset() { last = 0L; frames = 0; maxGapNs = 0L; janks = 0 }

    fun frame(nowNs: Long) {
        if (last != 0L) {
            val gap = nowNs - last
            if (gap > maxGapNs) maxGapNs = gap
            if (gap * 2 > expectedNs * 3) janks++
        }
        last = nowNs; frames++
    }

    fun summary(label: String): String = "$label: frames=$frames max=${"%.1f".format(maxGapNs / 1e6)}ms jank=$janks"
}
