package app.hoshino.harness.phone

/**
 * m2.27：悬浮层最近事件（环形，最多 [MAX] 条，进程内）。崩溃记录会附上它，诊断页与 self_inspect 也能读到。
 * 只记状态与动作名，不记用户输入、文件名、屏幕内容。
 */
object OverlayLog {
    const val MAX = 80
    private val items = ArrayDeque<String>()
    private val fmt = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT)

    fun add(event: String) {
        val line = synchronized(fmt) { fmt.format(java.util.Date()) } + " " + event.take(160)
        synchronized(items) { items.addLast(line); while (items.size > MAX) items.removeFirst() }
    }

    fun snapshot(): List<String> = synchronized(items) { items.toList() }
    fun clear() = synchronized(items) { items.clear() }
}
