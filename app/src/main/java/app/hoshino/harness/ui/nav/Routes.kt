package app.hoshino.harness.ui.nav

object Routes {
    const val CHAT = "chat"
    const val SETTINGS = "settings"
    const val M2 = "settings/m2"
    const val APPEARANCE = "settings/appearance"
    const val MODELS = "settings/models"
    /** 设置 › 模型 › 语音转文字（按住说话用的转写模型，单独一种用途）。 */
    const val SPEECH = "settings/speech"
    const val PROVIDER = "settings/provider/{id}"
    fun provider(id: String) = "settings/provider/$id"
    const val PRESETS = "settings/presets"
    const val PRESET = "settings/preset/{id}"
    fun preset(id: String) = "settings/preset/$id"
    const val SECURITY = "settings/security"
    const val SHIZUKU = "settings/shizuku"
    const val PHONE = "settings/phone"
    const val PHONE_SETUP = "settings/phone-setup"
    /** m2.9.3: the agent display inside the app (zoom, free operation, takeover). */
    const val VIRTUAL_SCREEN = "phone/screen"
    const val TWEAKS = "tools/tweaks"
    /** m2.21：App 经验库（m2.20 自学习的查看 / 删除界面）。 */
    const val APP_KNOWLEDGE = "settings/app-knowledge"
    const val KERNEL = "settings/kernel"
    const val DATA = "settings/data"
    const val CREDENTIALS = "settings/credentials"
    const val ABOUT = "settings/about"
    const val FEEDBACK = "feedback"
    const val PLUGINS = "plugins"
    const val SKILLS = "skills"
    const val MCP = "mcp"
    /** m2.31：MCP 服务器详情。 */
    const val MCP_SERVER = "mcp/server/{name}"
    fun mcpServer(name: String) = "mcp/server/$name"
    const val HOOKS = "hooks"
    const val SCHEDULES = "schedules"
    const val LOCAL_TRIGGERS = "local-triggers"
    const val WORKBENCH = "workbench"
    const val DEMONSTRATION = "demonstration"
    const val PREFERENCES = "preference-memory"
    const val ASSISTANT = "screen-assistant"
    const val TOKEN_USAGE = "token-usage"
    const val DEVICE_USAGE = "device-usage"
    const val GOALS = "goals"
    const val TERMINAL = "terminal"
    const val FILES = "files"
    const val SCREENSHOT = "screenshot"
    const val TRAJECTORY = "trajectory"
    const val INSPECTOR = "inspector"
    const val WEB = "web"
    const val DESKTOP = "desktop-sessions"
    const val TASK_EXCHANGE = "paired-files"
    const val LSP = "lsp"

    /** 新建供应商时的占位 id：new:<catalogId> */
    fun newProvider(catalogId: String) = provider("new:$catalogId")
    const val NEW_PRESET = "new"
}
