package dev.hoshino.bridge.voice

import java.io.ByteArrayOutputStream

/** BBPE byte decoder and bounded Viterbi CTC rescoring for a local command vocabulary. */
class CommandCtc(lines: List<String>, words: Set<String> = ScreenGrammar.vocabulary()) {
    private val symbols = Array(lines.size) { byteArrayOf() }
    private val roots = arrayOf(0 to 256, 32 to 32, 127 to 288, 145 to 308, 156 to 321, 164 to 330, 217 to 384)
    private val byteMapping = buildMap {
        for ((i, pair) in roots.withIndex()) {
            val next = roots.getOrNull(i+1)?.first ?: 256
            for (b in pair.first until next) put((pair.second + b - pair.first).toChar(), b.toByte())
        }
    }
    private val edges = ArrayList<Edge>()
    private val terminals = linkedMapOf<Int, String>()
    private val states: Int
    private data class Edge(val from: Int, val to: Int, val label: Int)

    init {
        require(lines.size == 1000)
        val tokenMap = HashMap<String, MutableList<Int>>()
        for ((i, line) in lines.withIndex()) {
            require(line.substringAfterLast(" ").trim().toInt() == i)
            if (i <= 2) continue
            val raw = line.substringBeforeLast(" ").mapNotNull { byteMapping[it] }.toByteArray()
            symbols[i] = raw
            if (raw.isNotEmpty()) tokenMap.getOrPut(raw.toString(Charsets.ISO_8859_1)) { arrayListOf() }.add(i)
        }
        val nodes = linkedMapOf("" to 0)
        val max = symbols.maxOf { it.size }
        val vocabulary = words + words.asSequence().filter { it.length in 3..8 }.map { "请" + it }.toList()
        for (phrase in vocabulary.sorted()) {
            val raw = phrase.encodeToByteArray().toString(Charsets.ISO_8859_1)
            for (i in 1..raw.length) nodes.getOrPut(raw.substring(0, i)) { nodes.size }
            terminals[nodes.getValue(raw)] = phrase
        }
        states = nodes.size
        for ((text, target) in nodes) {
            for (n in 1..minOf(max, text.length)) {
                val ids = tokenMap[text.takeLast(n)] ?: continue
                val from = nodes.getValue(text.dropLast(n))
                for (id in ids) edges += Edge(from, target, id)
            }
        }
    }

    class Guess(val command: ScreenCommand?, val greedy: String, val phrase: String, val gap: Float, val margin: Float,
        val confidence: Float, val exact: Boolean, val blocked: Boolean = false) {
        override fun toString() = command?.kind?.name ?: "unrecognized"
    }

    private val nonCommand = Regex("不|别|莫|勿|怎么|是否|如何|可以吗|能否|什么|为啥|哪个|哪里|哪儿|谁|怎样|可否|请问|^[也还都没]|[吗嘛呢么呀啊吧呗哇哦马码]$|[?？]")
    fun decode(p: FloatArray, frames: Int): Guess {
        val width = symbols.size
        require(frames in 1..280 && frames * width <= p.size)
        val bytes = ByteArrayOutputStream()
        var previous = -1
        var emitted = 0
        var special = false
        var reference = 0f
        var best = Float.NEGATIVE_INFINITY
        var next = Float.NEGATIVE_INFINITY
        var phrase = ""
        for (i in 0 until frames) {
            val offset = i * width
            var winner = 0
            for (j in 1 until width) if (p[offset+j] > p[offset+winner]) winner = j
            reference += p[offset+winner]
            if (winner != previous && winner > 0) {
                emitted++
                if (winner < 3) special = true
                bytes.write(symbols[winner])
            }
            previous = winner
        }
        val raw = String(bytes.toByteArray(), Charsets.UTF_8).trim()
        val strength = reference / maxOf(1, emitted)
        val direct = ScreenGrammar.parse(raw)
        if (special || emitted == 0 || !reference.isFinite()) return Guess(null, "", "", 100f, 0f, strength, false, true)
        if (direct?.kind != ScreenCommand.Kind.Type && nonCommand.containsMatchIn(raw))
            return Guess(null, raw, "", 100f, 0f, strength, false, true)
        if (direct != null && strength >= -1.5f) return Guess(direct, raw, raw, 0f, 100f, strength, true)
        val impossible = -1e8f
        val blank = FloatArray(states) { impossible }
        val top = FloatArray(states) { impossible }
        val alt = FloatArray(states) { impossible }
        val last = IntArray(states)
        val repeat = FloatArray(edges.size) { impossible }
        blank[0] = 0f
        for (t in 0 until frames) {
            val start = t * width
            for (i in edges.indices) {
                val arc = edges[i]
                val j = arc.from
                val other = if (last[j] != arc.label) top[j] else alt[j]
                repeat[i] = maxOf(repeat[i], blank[j], other) + p[start + arc.label]
            }
            for (i in 0 until states) {
                blank[i] = maxOf(blank[i], top[i]) + p[start]
                alt[i] = impossible
                top[i] = impossible
            }
            for (i in edges.indices) {
                val arc = edges[i]
                val j = arc.to
                val score = repeat[i]
                if (score > top[j]) {
                    alt[j] = top[j]
                    top[j] = score
                    last[j] = arc.label
                } else if (score > alt[j]) alt[j] = score
            }
        }
        var action: ScreenCommand? = null
        for ((id, text) in terminals) {
            val score = maxOf(blank[id], top[id])
            if (score <= next) continue
            val option = ScreenGrammar.parse(text) ?: continue
            if (score > best) {
                if (action != option) next = best
                best = score
                action = option
                phrase = text
            } else if (action != option) next = score
        }
        val delta = reference - best
        val margin = best - next
        val forgiving = action?.kind in listOf(ScreenCommand.Kind.Swipe, ScreenCommand.Kind.Back, ScreenCommand.Kind.Resize,
            ScreenCommand.Kind.Lane, ScreenCommand.Kind.Pause) && raw.length >= 3 && raw.length <= phrase.length + 1
        val similar = action?.kind == ScreenCommand.Kind.Lane && Regex("换到[一二三123]号[屏品瓶平评�]|[一二三123]号[屏品瓶平评]$").containsMatchIn(raw)
        val location = action?.kind == ScreenCommand.Kind.Position && raw.length >= 4 && Regex("点击|点按|[机击][左中右上正]|[机击].间$").containsMatchIn(raw)
        val vetoPrefix = action?.kind in listOf(ScreenCommand.Kind.Stop, ScreenCommand.Kind.Pause, ScreenCommand.Kind.Resume,
            ScreenCommand.Kind.Cancel, ScreenCommand.Kind.Position) && raw.length > phrase.length && !raw.startsWith("请")
        val reliable = !vetoPrefix && ((delta <= 3.8f && margin >= 2.2f) || (forgiving && delta <= 7.5f && margin >= 4.5f)
            || (similar && delta <= 12f && margin >= 4.8f) || (location && delta <= 8.5f && margin >= 9f)) &&
            emitted >= 2 && strength >= -1.65f
        return Guess(action.takeIf { reliable }, raw, phrase, delta, margin, strength, false)
    }
}
