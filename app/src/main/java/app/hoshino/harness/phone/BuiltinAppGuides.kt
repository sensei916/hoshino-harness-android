package app.hoshino.harness.phone

/** Version-independent landmarks. Each hint starts with reading the current interface. */
internal object BuiltinAppGuides {
    data class Guide(val name: String, val packages: Set<String>, val hints: List<String>)

    val guides = listOf(
        Guide("系统设置", setOf("com.android.settings"), listOf(
            "优先使用设置首页的搜索框。点结果前核对路径与当前功能名称。只查看状态时不要改动开关。",
            "查某个应用的权限、电池或通知，从「应用」里的应用信息进入。不同系统版本可能把开关放在不同页面。",
        )),
        Guide("文件", setOf("com.google.android.documentsui", "com.android.documentsui", "com.google.android.apps.nbu.files", "com.mi.android.globalFileexplorer", "com.mi.android.fileexplorer"), listOf(
            "下载的文件优先在「下载」或「最近」查找。名称相同先看目录和修改时间，再选择一个文件。",
            "系统文件选择器可能同时列出本地和云盘。优先从「内部存储」或用户指定位置查找。",
        )),
        Guide("Chrome", setOf("com.android.chrome", "org.chromium.chrome", "com.chrome.beta"), listOf(
            "地址栏也可搜索。打开结果后核对域名、标题与页面时间，遇到登录或购买确认时交给用户。",
            "需要回看下载时用菜单里的「下载内容」，打开文档前核对文件名。",
        )),
        Guide("微信", setOf("com.tencent.mm"), listOf(
            "从首页搜索进入已知联系人或群。打开后核对完整名称，同名时请用户选择。",
            "整理对话时只读取明确指定的聊天。准备发送时先保留草稿，等用户核对收件人与文字。",
        )),
        Guide("Telegram", setOf("org.telegram.messenger", "org.telegram.messenger.web"), listOf(
            "顶部搜索可能同时出现联系人、群组和全局结果。打开前核对用户名和会话类型。",
            "文件常见于会话资料的共享媒体或文件页。编辑草稿和发送是不同操作，发送前确认。",
        )),
        Guide("GitHub", setOf("com.github.android"), listOf(
            "先在搜索结果确认 owner/repo，再打开 Issues 或 Pull requests。编号在不同仓库会重复。",
            "查看 PR 时核对目标分支、状态和检查结果。发表评论、关闭或合并前分别确认。",
        )),
        Guide("Gmail", setOf("com.google.android.gm"), listOf(
            "查找邮件可用发件人、主题和日期缩小范围。打开邮件线程后确认账号与具体邮件。",
            "撰写时检查收件人、主题与附件。提交前留在草稿，等用户确认。",
        )),
        Guide("高德地图", setOf("com.autonavi.minimap"), listOf(
            "搜索地址后核对城市和完整地址。仅查询路线时先看方案，开始导航前让用户确认目的地。",
        )),
        Guide("Google 地图", setOf("com.google.android.apps.maps"), listOf(
            "先核对地点的完整地址与城市。路线页可比较不同交通方式，开始导航前确认目的地。",
        )),
    )

    fun resolve(name: String): Guide? {
        val cleaned = AppNameMatch.key(AppNameMatch.clean(name))
        val alias = AppNameMatch.ALIASES[cleaned]
        return guides.firstOrNull { guide ->
            AppNameMatch.key(guide.name) == cleaned || name.trim() in guide.packages || (alias != null && alias in guide.packages)
        }
    }
}
