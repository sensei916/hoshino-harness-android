package dev.hoshino.bridge.voice

/** Short, deliberate, local voice commands. No transcript matching against conversational substrings. */
data class ScreenCommand(
    val kind: Kind, val arg: String = "", val count: Int = 1, val x: Int = 0, val y: Int = 0,
) {
    enum class Kind { Back, Swipe, Pause, Resume, Stop, Cancel, Rotate, Resize, Lane, Open, Tap, Hold, Position, Type }
    override fun toString() = "ScreenCommand(" + kind.name + ")"
}

object ScreenGrammar {
    private val digits = mapOf('一' to 1, '二' to 2, '两' to 2, '三' to 3, '1' to 1, '2' to 2, '3' to 3)
    private val points = mapOf("左上角" to (90 to 90), "右上角" to (910 to 90), "左下角" to (90 to 900),
        "右下角" to (910 to 900), "中间" to (500 to 500), "中心" to (500 to 500), "正中间" to (500 to 500),
        "左边" to (180 to 500), "右边" to (820 to 500), "上方" to (500 to 180), "下方" to (500 to 820))
    private val switch = Regex("(?:切换到|切换|切到|选择|打开|第)?([一二两三123])(?:号|个)?(?:虚拟)?屏(?:幕)?")
    private val swipe = Regex("(?:向|往)?([上下左右])(?:滑动|滑|划动|划)(?:一下|一点|一页|([一二两三123])次)?")
    private val select = Regex("(点击|点一下|点按|轻触|点|长按)(.+)")
    private val launch = Regex("(?:打开|启动)(.{1,22})")
    private val dictation = Regex("(?:输入文字|输入文本|输入|键入)(.{1,130})")
    private val space = Regex("\\s+")
    private val trim = "。，！？、,.!? "
    private val fixed = buildMap {
        fun named(words: String, op: ScreenCommand.Kind, arg: String = "", count: Int = 1) {
            for (w in words.split(" ")) put(w, ScreenCommand(op, arg, count))
        }
        named("返回 回退 向后返回 返回上一级 退回上一级 上一步 后退 返回上一页 返回上一层 关闭键盘 隐藏键盘", ScreenCommand.Kind.Back)
        named("下一页 下翻一页 往下翻 向下翻 翻到下一页", ScreenCommand.Kind.Swipe, "上")
        named("上一页 上翻一页 往上翻 向上翻 翻到上一页", ScreenCommand.Kind.Swipe, "下")
        named("滑到底部 滚到底部 翻到底部", ScreenCommand.Kind.Swipe, "上", 3)
        named("滑到顶部 滚到顶部 回到顶部", ScreenCommand.Kind.Swipe, "下", 3)
        named("刷新 下拉刷新", ScreenCommand.Kind.Swipe, "下")
        named("暂停 暂停一下 暂停操作 接管 接管屏幕 开始接管 保持接管", ScreenCommand.Kind.Pause)
        named("继续 继续操作 恢复操作 交还 交还控制 退出接管 结束接管", ScreenCommand.Kind.Resume)
        named("停止 停止操作 停止任务 立即停止 急停", ScreenCommand.Kind.Stop)
        named("取消 取消操作 算了", ScreenCommand.Kind.Cancel)
        named("切换横屏 切到横屏 横屏", ScreenCommand.Kind.Rotate, "横")
        named("切换竖屏 切到竖屏 竖屏", ScreenCommand.Kind.Rotate, "竖")
        named("跟随应用 自动旋转", ScreenCommand.Kind.Rotate, "自动")
        named("放大 放大一点", ScreenCommand.Kind.Resize, "+")
        named("缩小 缩小一点", ScreenCommand.Kind.Resize, "-")
        named("重置大小 还原大小 原始大小", ScreenCommand.Kind.Resize, "=")
    }
    fun clean(raw: String) = raw.trim().trim { it in trim }.replace(space, " ")
    fun parse(raw: String): ScreenCommand? {
        if (raw.length > 160 || raw.any { it.isISOControl() || it == '\uFFFD' }) return null
        val text = clean(raw).removePrefix("请帮我").removePrefix("请").removePrefix("您").trim()
        dictation.matchEntire(text)?.let {
            val value = it.groupValues[1].trimStart(' ', '，', '：', ':', ',')
            return value.takeIf { s -> s.isNotBlank() }?.let { s -> ScreenCommand(ScreenCommand.Kind.Type, s) }
        }
        if (Regex("怎么|能否|是否|要不要|可否|请问|是不是|可不可以|怎样|如何|什么|为啥|哪个|哪里|哪儿|谁|可不|能不能|[吗嘛呢么呀啊吧呗哇哦马码]$|[?？]").containsMatchIn(raw)) return null
        val q = text.replace(" ", "").replace(Regex("号[品瓶平评]$"), "号屏")
            .replace(Regex("^返回上一[集级]$"), "返回上一级")
        fixed[q]?.let { return it }
        switch.matchEntire(q)?.let { return ScreenCommand(ScreenCommand.Kind.Lane, count = digits.getValue(it.groupValues[1][0])) }
        swipe.matchEntire(q)?.let {
            val n = it.groupValues[2].firstOrNull()?.let { d -> digits.getValue(d) } ?: 1
            return ScreenCommand(ScreenCommand.Kind.Swipe, it.groupValues[1], n)
        }
        select.matchEntire(q)?.let {
            val word = it.groupValues[2]
            if (word.length > 30) return null
            if (it.groupValues[1] == "长按") return ScreenCommand(ScreenCommand.Kind.Hold, word)
            val point = points[word]
            if (point != null) return ScreenCommand(ScreenCommand.Kind.Position, x = point.first, y = point.second)
            if (it.groupValues[1] == "点") return null
            return ScreenCommand(ScreenCommand.Kind.Tap, word)
        }
        launch.matchEntire(q)?.let { return ScreenCommand(ScreenCommand.Kind.Open, it.groupValues[1]) }
        return null
    }

    /** Local vocabulary is a recognition aid. It never accepts arbitrary model output as a gesture. */
    fun vocabulary() = buildSet {
        addAll(fixed.keys)
        for (d in "上下左右") for (prefix in listOf("", "向", "往"))
            for (suffix in listOf("滑", "滑动", "滑一下", "滑一点", "滑一页", "滑两次", "滑三次"))
                add(prefix + d + suffix)
        for (p in points.keys) for (verb in listOf("点击", "点一下", "点")) add(verb + p)
        for (d in "一二三") for (prefix in listOf("", "切换到", "切到", "选择"))
            for (suffix in listOf("号屏", "号屏幕", "号虚拟屏")) add(prefix + d + suffix)
    }
}

/** Only an exact unique label on the bound display (or one installed launcher entry) can become an action. */
object ScreenVoiceLabels {
    fun applicable(command: ScreenCommand, labels: Iterable<String>): Boolean {
        if (command.kind !in listOf(ScreenCommand.Kind.Open,ScreenCommand.Kind.Tap,ScreenCommand.Kind.Hold)) return true
        fun norm(s:String)=s.trim().replace(Regex("\\s+"),"").lowercase()
        val key = norm(command.arg)
        return key.isNotEmpty() && labels.count { norm(it)==key } == 1
    }
}
