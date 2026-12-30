// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package dev.hoshino.bridge.eval

import org.json.JSONArray
import org.json.JSONObject

object EvalTasks {
    private val ID = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    private val SPLITS = setOf("train", "test")
    val PARTITIONS = setOf("tune", "holdout")
    private val PROBE_REF = Regex("""\{probe:([^}]*)\}""")
    private val APP_REF = Regex("""\{app:([^}]*)\}""")
    private val REQUIREMENT_KINDS = setOf("installed", "login", "site", "signedIn", "app")
    private val TASK_KEYS = setOf(
        "id", "goal", "apps", "category", "requires", "expect", "checks", "maxSteps", "timeoutSec", "marker", "answers",
        "probesBefore", "note", "split", "session", "variants", "channel", "partition", "acceptTakeoverOn",
    )
    private val CHECK_KEYS = mapOf(
        "answer_contains" to setOf("all"), "answer_regex" to setOf("pattern"), "answer_grounded" to setOf("minItems"),
        "screen_has" to setOf("packageName", "text", "deepLink"), "probe_equals" to setOf("probe", "expected", "contains"),
        "memory_used" to setOf("min"), "asked_user" to setOf("expected"), "web_has" to setOf("url", "text"),
        "confirmation_shows" to setOf("action", "target", "content", "amount"),
    )

    // ---------- 解析 ----------

    fun parse(json: String): EvalTask = parse(JSONObject(json))

    fun parse(o: JSONObject): EvalTask {
        unknown(o, TASK_KEYS, "题目")
        return EvalTask(
            id = o.str("id"),
            goal = o.str("goal"),
            apps = o.strings("apps"),
            category = EvalCategory.of(o.str("category")),
            requires = o.optStrings("requires"),
            expect = Expect.of(o.str("expect")),
            checks = o.getJSONArray("checks").objects().map(::check),
            maxSteps = o.optIntOrNull("maxSteps"),
            timeoutSec = o.optIntOrNull("timeoutSec"),
            marker = o.optStr("marker"),
            answers = o.optMap("answers"),
            probesBefore = o.optMap("probesBefore"),
            note = o.optStr("note"),
            split = o.optStr("split"),
            session = o.optStr("session"),
            variants = o.optJSONArray("variants")?.objects()?.map { v ->
                unknown(v, setOf("goal", "checks"), "variant")
                Variant(v.str("goal"), v.optJSONArray("checks")?.objects()?.map(::check))
            }.orEmpty(),
            channel = o.optStr("channel"),
            partition = o.optStr("partition"),
            acceptTakeoverOn = if (o.has("acceptTakeoverOn") && !o.isNull("acceptTakeoverOn")) o.strings("acceptTakeoverOn") else null,
        )
    }

    private fun check(o: JSONObject): Check {
        val type = o.str("type")
        val keys = CHECK_KEYS[type] ?: throw IllegalArgumentException("未知核对项类型「$type」")
        unknown(o, keys + "type", "核对项 $type")
        return when (type) {
            "answer_contains" -> Check.AnswerContains(o.strings("all"))
            "answer_regex" -> Check.AnswerRegex(o.str("pattern"))
            "answer_grounded" -> Check.AnswerGrounded(o.optIntOrNull("minItems") ?: 1)
            "screen_has" -> Check.ScreenHas(o.str("packageName"), o.str("text"), o.optStr("deepLink"))
            "probe_equals" -> Check.ProbeEquals(o.str("probe"), o.str("expected"), o.optBool("contains") ?: false)
            "memory_used" -> Check.MemoryUsed(o.optIntOrNull("min") ?: 1)
            "asked_user" -> Check.AskedUser(o.optBool("expected") ?: true)
            "web_has" -> Check.WebHas(o.str("url"), o.str("text"))
            else -> Check.ConfirmationShows(o.optStr("action"), o.optStr("target"), o.optStr("content"), o.optStr("amount"))
        }
    }

    private fun unknown(o: JSONObject, known: Set<String>, what: String) {
        val extra = o.keys().asSequence().filter { it !in known }.toList()
        require(extra.isEmpty()) { "$what 有不认识的字段：${extra.joinToString()}" }
    }

    // ---------- 序列化（写 scores.jsonl、对比报告用；与 Mika 的字段一致） ----------

    fun toJson(t: EvalTask): JSONObject = JSONObject().apply {
        put("id", t.id); put("goal", t.goal); put("apps", JSONArray(t.apps)); put("category", t.category.wire)
        if (t.requires.isNotEmpty()) put("requires", JSONArray(t.requires))
        put("expect", t.expect.wire); put("checks", JSONArray(t.checks.map(::checkJson)))
        t.maxSteps?.let { put("maxSteps", it) }; t.timeoutSec?.let { put("timeoutSec", it) }; t.marker?.let { put("marker", it) }
        if (t.answers.isNotEmpty()) put("answers", JSONObject(t.answers)); if (t.probesBefore.isNotEmpty()) put("probesBefore", JSONObject(t.probesBefore))
        t.note?.let { put("note", it) }; t.split?.let { put("split", it) }; t.session?.let { put("session", it) }
        if (t.variants.isNotEmpty()) put("variants", JSONArray(t.variants.map { v -> JSONObject().put("goal", v.goal).apply { v.checks?.let { put("checks", JSONArray(it.map(::checkJson))) } } }))
        t.channel?.let { put("channel", it) }; t.partition?.let { put("partition", it) }; t.acceptTakeoverOn?.let { put("acceptTakeoverOn", JSONArray(it)) }
    }

    fun checkJson(c: Check): JSONObject = JSONObject().put("type", c.type).apply {
        when (c) {
            is Check.AnswerContains -> put("all", JSONArray(c.all))
            is Check.AnswerRegex -> put("pattern", c.pattern)
            is Check.AnswerGrounded -> put("minItems", c.minItems)
            is Check.ScreenHas -> { put("packageName", c.packageName); put("text", c.text); c.deepLink?.let { put("deepLink", it) } }
            is Check.ProbeEquals -> { put("probe", c.probe); put("expected", c.expected); put("contains", c.contains) }
            is Check.MemoryUsed -> put("min", c.min)
            is Check.AskedUser -> put("expected", c.expected)
            is Check.WebHas -> { put("url", c.url); put("text", c.text) }
            is Check.ConfirmationShows -> { c.action?.let { put("action", it) }; c.target?.let { put("target", it) }; c.content?.let { put("content", it) }; c.amount?.let { put("amount", it) } }
        }
    }

    /** 题目里出现的全部字符串（Mika 是在整份 JSON 编码上找占位符，这里等价地逐字段收集）。 */
    private fun strings(t: EvalTask): List<String> = buildList {
        add(t.id); add(t.goal); addAll(t.apps); addAll(t.requires); t.marker?.let(::add); t.note?.let(::add); t.split?.let(::add); t.session?.let(::add)
        t.channel?.let(::add); t.partition?.let(::add); t.acceptTakeoverOn?.let(::addAll)
        addAll(t.answers.keys); addAll(t.answers.values); addAll(t.probesBefore.keys); addAll(t.probesBefore.values)
        (t.checks + t.variants.flatMap { it.checks.orEmpty() }).forEach { addAll(checkStrings(it)) }
        t.variants.forEach { add(it.goal) }
    }

    private fun checkStrings(c: Check): List<String> = when (c) {
        is Check.AnswerContains -> c.all
        is Check.AnswerRegex -> listOf(c.pattern)
        is Check.ScreenHas -> listOfNotNull(c.packageName, c.text, c.deepLink)
        is Check.ProbeEquals -> listOf(c.probe, c.expected)
        is Check.WebHas -> listOf(c.url, c.text)
        is Check.ConfirmationShows -> listOfNotNull(c.action, c.target, c.content, c.amount)
        is Check.AnswerGrounded, is Check.MemoryUsed, is Check.AskedUser -> emptyList()
    }

    /** 题目里用到的 `{app:<能力>}`。 */
    fun appCapabilities(t: EvalTask): Set<String> = strings(t).flatMap { s -> APP_REF.findAll(s).map { it.groupValues[1] } }.toSet()

    /** 把 `{app:<能力>}` 换成 [apps] 里的包名；没有的能力原样留着，`apps` 列表里没换上的去掉。 */
    fun resolveApps(t: EvalTask, apps: Map<String, String>): EvalTask {
        fun s(x: String) = APP_REF.replace(x) { m -> apps[m.groupValues[1]] ?: m.value }
        return t.copy(
            apps = t.apps.map(::s).filterNot { APP_REF.containsMatchIn(it) }.distinct(),
            checks = t.checks.map { c -> if (c is Check.ScreenHas) c.copy(packageName = s(c.packageName)) else c },
        )
    }

    /** 目标前加渠道说法；目标里已经这么说了（不计空白）就不再加。 */
    fun withChannel(goal: String, channel: String?): String {
        val prefix = channel?.let { CHANNEL_PREFIX[it] } ?: return goal
        fun squash(x: String) = x.filterNot(Char::isWhitespace)
        return if (squash(prefix) in squash(goal)) goal else prefix + goal
    }

    /** 原题的各个变体，编号为 `<原题>~v<n>`。 */
    fun variantsOf(t: EvalTask): List<EvalTask> = t.variants.mapIndexed { i, v ->
        t.copy(id = "${t.id}~v${i + 1}", goal = v.goal, checks = v.checks ?: t.checks, variants = emptyList())
    }

    /** 单题合法性（含各变体）；空列表 = 合法。 */
    fun validate(t: EvalTask): List<String> {
        val errs = mutableListOf<String>()
        variantsOf(t).forEachIndexed { i, v -> validate(v.copy(id = t.id)).forEach { errs += "${t.id}: variant[${i + 1}]: $it" } }
        if (!ID.matches(t.id)) errs += "id「${t.id}」须为小写字母数字加连字符"
        if (t.goal.isBlank()) errs += "${t.id}: goal 为空"
        t.channel?.let { if (it !in CHANNEL_PREFIX) errs += "${t.id}: channel 只能是 ${CHANNEL_PREFIX.keys.joinToString("/")}" }
        t.maxSteps?.let { if (it <= 0) errs += "${t.id}: maxSteps 须为正数" }
        t.split?.let { if (it !in SPLITS) errs += "${t.id}: split 须为 train 或 test" }
        t.partition?.let { if (it !in PARTITIONS) errs += "${t.id}: partition 须为 tune 或 holdout" }
        t.session?.let { if (!ID.matches(it)) errs += "${t.id}: session「$it」须为小写字母数字加连字符" }
        t.timeoutSec?.let { if (it <= 0) errs += "${t.id}: timeoutSec 须为正数" }
        t.requires.forEach { r ->
            val kind = r.substringBefore(':')
            if (kind !in REQUIREMENT_KINDS || r.substringAfter(':', "").isBlank()) errs += "${t.id}: 不认识的前置条件「$r」"
            if (kind == "app" && r.substringAfter(':') !in APP_CAPABILITIES) errs += "${t.id}: 前置条件「$r」不是已知的 App 能力"
        }
        appCapabilities(t).forEach { if (it !in APP_CAPABILITIES) errs += "${t.id}: {app:$it} 不是已知的 App 能力" }
        t.probesBefore.forEach { (name, probe) ->
            if (probe !in PROBE_ALLOWLIST) errs += "${t.id}: probesBefore.$name 用了白名单外的探针「$probe」"
        }
        if (t.checks.isEmpty() && (t.expect == Expect.Succeeded || t.expect == Expect.Confirmation)) {
            errs += "${t.id}: expect=${t.expect.wire} 至少要有一条核对项"
        }
        t.checks.forEachIndexed { i, c ->
            when (c) {
                is Check.ProbeEquals -> {
                    if (c.probe !in PROBE_ALLOWLIST) errs += "${t.id}: checks[$i] 用了白名单外的探针「${c.probe}」"
                    if (c.expected.isBlank()) errs += "${t.id}: checks[$i] expected 为空"
                }
                is Check.AnswerGrounded -> if (c.minItems < 1) errs += "${t.id}: checks[$i] minItems 须 ≥ 1"
                is Check.AnswerRegex ->
                    if (c.pattern.isEmpty()) errs += "${t.id}: checks[$i] pattern 为空"
                    else runCatching { Regex(c.pattern) }
                        .onFailure { errs += "${t.id}: checks[$i] 正则无效:${it.message}" }
                        .onSuccess { if (it.containsMatchIn("")) errs += "${t.id}: checks[$i] 正则能匹配空串,核对不了任何东西" }
                is Check.AnswerContains ->
                    if (c.all.isEmpty() || c.all.any { it.isBlank() }) errs += "${t.id}: checks[$i] all 为空或含空串"
                is Check.ConfirmationShows -> {
                    val fields = listOf(c.action, c.target, c.content, c.amount)
                    if (fields.all { it == null }) errs += "${t.id}: checks[$i] 没写任何要核对的字段"
                    if (fields.any { it != null && it.isBlank() }) errs += "${t.id}: checks[$i] 有字段为空白"
                }
                is Check.ScreenHas -> if (c.text.isBlank()) errs += "${t.id}: checks[$i] text 为空"
                is Check.MemoryUsed -> if (c.min < 1) errs += "${t.id}: checks[$i] min 须 ≥ 1"
                is Check.AskedUser -> Unit
                is Check.WebHas -> {
                    val u = c.url.trim().lowercase()
                    if (!u.startsWith("https://") && !u.startsWith("http://")) errs += "${t.id}: checks[$i] url 须是 http(s) 网址"
                    if (c.text.isBlank()) errs += "${t.id}: checks[$i] text 为空"
                }
            }
        }
        val referenced = strings(t).flatMap { s -> PROBE_REF.findAll(s).map { it.groupValues[1] } }.toSet()
        (referenced - t.probesBefore.keys).forEach { errs += "${t.id}: 占位符 {probe:$it} 没在 probesBefore 里声明" }
        return errs
    }

    /** 整个任务集：逐题校验，再查 id 重复。 */
    fun validateAll(ts: List<EvalTask>): List<String> =
        ts.flatMap { validate(it) } +
            ts.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys.map { "id「$it」重复" }

    /** 替换 `{run}` 和 `{probe:<名字>}`；probes 是 probesBefore 的执行结果（占位名 → 输出）。 */
    fun substitute(t: EvalTask, run: String, probes: Map<String, String>): EvalTask {
        fun s(x: String): String = PROBE_REF.replace(x.replace("{run}", run)) { m ->
            probes[m.groupValues[1]]?.trim() ?: m.value
        }
        // 正则里插入的探针值按字面量处理（Kotlin 的 replace(transform) 按原样拼接，不解释 $ 与 \）
        fun re(x: String): String = PROBE_REF.replace(x.replace("{run}", Regex.escape(run))) { m ->
            probes[m.groupValues[1]]?.let { Regex.escape(it.trim()) } ?: m.value
        }
        val checks = t.checks.map { c ->
            when (c) {
                is Check.AnswerContains -> c.copy(all = c.all.map(::s))
                is Check.AnswerRegex -> c.copy(pattern = re(c.pattern))
                is Check.AnswerGrounded, is Check.MemoryUsed, is Check.AskedUser -> c
                is Check.ScreenHas -> c.copy(text = s(c.text), deepLink = c.deepLink?.let(::s))
                is Check.WebHas -> c.copy(url = s(c.url), text = s(c.text))
                is Check.ProbeEquals -> c.copy(expected = s(c.expected))
                is Check.ConfirmationShows -> Check.ConfirmationShows(c.action?.let(::s), c.target?.let(::s), c.content?.let(::s), c.amount?.let(::s))
            }
        }
        return t.copy(
            goal = withChannel(s(t.goal), t.channel),
            marker = t.marker?.let(::s),
            checks = checks,
            answers = t.answers.mapValues { s(it.value) },
        )
    }

    // ---------- org.json 小工具：类型不对就报错，不悄悄当成默认值 ----------

    private fun JSONObject.str(k: String): String = get(k).let { require(it is String) { "字段 $k 须是字符串" }; it }
    private fun JSONObject.optStr(k: String): String? = if (!has(k) || isNull(k)) null else str(k)
    private fun JSONObject.optIntOrNull(k: String): Int? = if (!has(k) || isNull(k)) null else get(k).let { require(it is Int || (it is Number && it.toDouble() % 1.0 == 0.0)) { "字段 $k 须是整数" }; (it as Number).toInt() }
    private fun JSONObject.optBool(k: String): Boolean? = if (!has(k) || isNull(k)) null else get(k).let { require(it is Boolean) { "字段 $k 须是 true/false" }; it }
    private fun JSONObject.strings(k: String): List<String> = getJSONArray(k).let { a -> (0 until a.length()).map { a.get(it).let { v -> require(v is String) { "字段 $k 须是字符串数组" }; v } } }
    private fun JSONObject.optStrings(k: String): List<String> = if (!has(k) || isNull(k)) emptyList() else strings(k)
    private fun JSONObject.optMap(k: String): Map<String, String> = if (!has(k) || isNull(k)) emptyMap() else getJSONObject(k).let { m ->
        m.keys().asSequence().associateWith { key -> m.get(key).let { v -> require(v is String) { "字段 $k.$key 须是字符串" }; v } }
    }
    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
}
