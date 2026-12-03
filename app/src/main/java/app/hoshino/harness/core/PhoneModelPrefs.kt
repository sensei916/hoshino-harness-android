package app.hoshino.harness.core

import android.content.Context

internal enum class PhoneModelMode(val key: String, val title: String, val description: String) {
    Auto("auto", "自动", "按界面内容和模型能力选择文字或图片。"),
    Semantic("semantic", "纯文字", "仅发送控件和 OCR 文本。"),
    Visual("visual", "视觉", "支持视觉的模型可同时查看缩小的截图。"),
    Structured("structured", "兼容小模型", "手机操作改用简单文字指令。此模式的发言不声明其他工具。"),
    Dual("dual", "双模型", "当前模型负责规划，由你指定的执行模型生成具体步骤。"),
}

internal class PhoneModelPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("virtual-screen-model", Context.MODE_PRIVATE)
    fun mode(): PhoneModelMode = PhoneModelMode.entries.firstOrNull { it.key == prefs.getString("mode", null) } ?: PhoneModelMode.Auto
    fun setMode(mode: PhoneModelMode) { prefs.edit().putString("mode", mode.key).apply() }
    fun executor(): ModelRef? {
        val provider = prefs.getString("provider", null) ?: return null
        val model = prefs.getString("model", null) ?: return null
        return ModelRef(provider, model)
    }
    fun setExecutor(model: ModelRef) { prefs.edit().putString("provider", model.providerId).putString("model", model.modelId).apply() }
}
