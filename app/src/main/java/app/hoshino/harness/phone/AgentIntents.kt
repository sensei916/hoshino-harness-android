package app.hoshino.harness.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** m2.28 AI 通用「系统动作」工具（内核插件 android-tweaks → androidBridge 'intents' → phone_intent）：打开链接/拨号/短信草稿/邮件草稿/地图/导航/闹钟/计时器/日历事件/分享/设置页/应用详情/相机/复制到剪贴板/任意 intent。 */
object AgentIntents {
    private fun toIntent(sp: IntentSpec.Spec): Intent {
        val i = Intent(sp.action)
        if (sp.data != null || sp.type != null) {
            when {
                sp.data != null && sp.type != null -> i.setDataAndType(Uri.parse(sp.data), sp.type)
                sp.data != null -> i.data = Uri.parse(sp.data)
                else -> i.type = sp.type
            }
        }
        sp.pkg?.let { i.setPackage(it) }
        sp.extras.forEach { (k, v) ->
            when (v) { is Int -> i.putExtra(k, v); is Long -> i.putExtra(k, v); is Boolean -> i.putExtra(k, v)
                is Double -> i.putExtra(k, v); else -> i.putExtra(k, v.toString()) }
        }
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    suspend fun handle(ctx: Context, body: JSONObject): JSONObject = withContext(Dispatchers.Main) {
        val op = body.optString("op")
        if (op == "list_settings") return@withContext JSONObject().put("pages", JSONArray(IntentSpec.SETTINGS.keys.sorted()))
        val sp = IntentSpec.build(op, body).getOrElse { return@withContext JSONObject().put("error", it.message ?: "参数错误") }
        if (sp.clipText != null) {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Hoshino", sp.clipText))
            PhoneConsent.of(ctx).audit("intent copy ${sp.clipText.length} chars")
            return@withContext JSONObject().put("ok", true).put("copied_chars", sp.clipText.length)
        }
        val intent = toIntent(sp)
        val launch = if (sp.chooser) Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else intent
        if (!sp.chooser && intent.resolveActivity(ctx.packageManager) == null)
            return@withContext JSONObject().put("error", "手机上没有能处理这个动作的应用（${sp.action}）")
        runCatching { ctx.startActivity(launch) }
            .map { PhoneConsent.of(ctx).audit("intent $op ${sp.action}"); JSONObject().put("ok", true).put("op", op).put("note", "已在用户屏幕上打开；闹钟/计时器是静默设置，没有界面。") }
            .getOrElse { JSONObject().put("error", "启动失败：" + (it.message ?: it.javaClass.simpleName) + "（后台弹出界面可能被系统拦，让用户开「后台弹出界面」）") }
    }
}
