package app.hoshino.harness.ui.squad

import java.util.Locale

internal val SquadMode.title: String get() = when (this) {
    SquadMode.MANAGED -> "托管交付"; SquadMode.DISCUSS -> "轮流讨论"; SquadMode.MENTION -> "仅 @ 响应"
}
internal val SquadMode.description: String get() = when (this) {
    SquadMode.MANAGED -> "主持人安排任务，成员按分工交接。"
    SquadMode.DISCUSS -> "先听一位开场，后来的人接着聊。慢回复不会挡住所有人。"
    SquadMode.MENTION -> "只邀请被点名的成员，不会广播给全群。"
}
internal val SquadPhase.title: String get() = when (this) {
    SquadPhase.IDLE -> "空闲"; SquadPhase.QUEUED -> "排队"; SquadPhase.WORKING -> "处理中"
    SquadPhase.CHECKING -> "验证中"; SquadPhase.BLOCKED -> "受阻"; SquadPhase.PAUSED -> "已暂停"
    SquadPhase.WAITING_FOR_OPENING -> "等候开场"
}
internal val SquadStage.title: String get() = when (this) {
    SquadStage.TODO -> "待办"; SquadStage.ACTIVE -> "进行中"; SquadStage.REVIEW -> "待验收"
    SquadStage.PASS -> "已通过"; SquadStage.BLOCK -> "已打回"
}
internal fun roleLabel(role: String): String = when (role) {
    "lead" -> "主持人"; "frontend" -> "前端"; "backend" -> "后端"; "qa" -> "验收"
    "editor" -> "主编"; "research" -> "研究"; "analysis" -> "分析"; "critic" -> "质疑"
    "technician" -> "诊断"; "audit" -> "审计"; else -> role
}
internal val squadRoles = listOf("lead","frontend","backend","qa","editor","research","analysis","critic","technician","audit","custom")
internal fun effortLabel(value: String): String = when(value) {
    "", "auto" -> "自动"; "off", "none" -> "关闭"; "minimal" -> "极低"; "low" -> "低"
    "medium" -> "中"; "high" -> "高"; "xhigh" -> "超高"; "max" -> "最高"; else -> value
}
internal data class SquadTemplate(val label: String, val description: String, val seats: List<Triple<String,String,String>>)
internal val squadTemplates = listOf(
    SquadTemplate("全栈开发","架构拆解、界面和服务开发、独立验收。", listOf(
        Triple("lead","架构师","拆解目标、定接口、在收到验收证据后总结。"),
        Triple("frontend","前端","负责交互、视觉和客户端实现，交接变更与验证。"),
        Triple("backend","后端","负责服务契约、数据和异常分支，交接变更与验证。"),
        Triple("qa","验收员","核对验证记录，列出可复现问题。没有证据不要宣告通过。"))),
    SquadTemplate("深度研究","资料搜集、数据分析、独立质疑，由主编收束。",listOf(
        Triple("editor","主编","分配问题，区分事实与推断，整理结论。"),
        Triple("research","研究员","核实一手来源，列出证据和局限。"),
        Triple("analysis","分析师","检查数据口径，提出可验证的比较。"),
        Triple("critic","质疑者","指出反例、遗漏假设和无法支持的断言。"))),
    SquadTemplate("设备诊断","从本地可用信息分析问题，独立审查风险。",listOf(
        Triple("lead","协调员","梳理问题，规划由用户授权的本地检查。"),
        Triple("technician","诊断员","基于获准的信息定位问题，不假设已获取设备权限。"),
        Triple("audit","审计员","说明拟议操作的影响和需要人工确认的步骤。"))),
)
internal fun SquadTemplate.members(models:List<SquadModelChoice>) = seats.map { (role,name,brief) ->
    SquadMemberSpec(role,name,role,models.firstOrNull()?.id.orEmpty(),"",brief)
}
internal fun validateSquad(name:String,members:List<SquadMemberSpec>,models:List<SquadModelChoice>,allowedTools: List<String>):String? {
    if(name.trim().length !in 1..60) return "群聊名称需为 1–60 个字符。"
    if(members.size !in 2..5) return "请选择 2–5 位成员。"
    if(members.distinctBy{it.id}.size!=members.size || members.any{it.id.isBlank()}) return "成员标识重复或为空。"
    if(members.any{it.name.trim().length !in 1..24 || it.name.any { c -> !c.isLetterOrDigit() && c != '-' && c != '_' }})
        return "成员称呼需为 1–24 个字符，仅含中英文、数字、下划线或短横线，方便准确点名。"
    if(members.distinctBy{it.name.trim().lowercase(Locale.ROOT)}.size != members.size) return "成员称呼不能重复，否则无法准确点名。"
    if(members.any{it.role.isBlank()||it.role.length>40||it.brief.length>1000}) return "请填写角色；职责说明最多 1000 字。"
    if(models.isEmpty()) return "还没有已配置的模型。先到模型设置添加，再为成员选择。"
    members.forEach{m ->
        val model=models.firstOrNull{it.id==m.modelId} ?: return "为 ${m.name} 选择一个仍可用的模型。"
        if(m.effort.isNotEmpty()&&m.effort !in model.efforts) return "${m.name} 的推理档位不在当前模型的可选范围。"
        if(m.tools.any{it !in allowedTools}) return "${m.name} 的工具权限已变化，请移除失效项。"
    }
    return null
}
private fun boundary(c:Char) = c.isWhitespace() || c in "，。！？：；、（）【】《》,“”‘’.,:;()[]{}!?/@＠"
private fun isAt(c:Char) = c=='@' || c=='＠'
/** Cursor-local autocomplete, including full-width @. Does not match inside email addresses. */
internal fun mentionRange(text:String,cursor:Int):IntRange? {
    val end=cursor.coerceIn(0,text.length)
    var i=end-1
    while(i>=0 && !isAt(text[i]) && !boundary(text[i])) i--
    if(i<0 || !isAt(text[i])) return null
    if(i>0 && (text[i-1].isLetterOrDigit() && text[i-1].code<128 || text[i-1]=='_' || text[i-1]=='.')) return null
    return i until end
}
internal fun mentionedMembers(text:String,members:List<SquadMemberSpec>):List<String> {
    val seats=members.filter{it.name.isNotBlank()}.sortedByDescending{it.name.length}
    val result=linkedSetOf<String>()
    text.forEachIndexed { i,c -> if(isAt(c) && mentionRange(text,i+1)!=null){
        seats.firstOrNull{m ->
            val end=i+1+m.name.length
            end<=text.length && text.regionMatches(i+1,m.name,0,m.name.length,ignoreCase=true) &&
                (end==text.length || boundary(text[end]))
        }?.let { result+=it.id }
    }}
    return result.toList()
}
internal fun safeArtifactPath(path:String?):String? {
    if(path.isNullOrBlank() || path.length>400 || path.contains('\\') || path.any{it.isISOControl()} || path.contains(':') || path.contains('%') || path.startsWith('/') || path.startsWith('~')) return null
    return path.takeIf { p -> p.split('/').none{it.isBlank()||it=="."||it==".."} }
}
/** PASS without a receipt is never promoted to a verified green result by presentation. */
internal fun SquadTask.hasReceipt() = evidence.any { it.label.isNotBlank() && (it.detail.isNotBlank() || safeArtifactPath(it.file)!=null) }
/** Defense in depth for providers that mix tagged reasoning and a public answer in one text field. */
private val privateBlocks=Regex("""(?is)<(think|thinking|analysis|reasoning)\b[^>]*>.*?(?:</\1\s*>|$)""")
internal fun publicSquadText(value:String)=privateBlocks.replace(value,"").trim()
internal fun removeMemberMention(text:String,name:String):String {
    if(name.isBlank())return text
    val out=StringBuilder(text.length);var i=0
    while(i<text.length){
        val end=i+1+name.length
        if(isAt(text[i])&&mentionRange(text,i+1)!=null&&end<=text.length&&text.regionMatches(i+1,name,0,name.length,true)&&(end==text.length||boundary(text[end]))){
            i=end;if(i<text.length&&text[i]==' ')i++
        }else{out.append(text[i]);i++}
    }
    return out.toString()
}
internal const val MAX_SQUAD_TEXT=2500
