package app.hoshino.harness.core

import android.content.Context
import android.widget.Toast
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.PersistableBundle
import dev.hoshino.bridge.ProviderStore

/** 复制到剪贴板（使用平台 API，避免 Compose 剪贴板 API 在各版本间的差异）。 */
internal fun copyRedactedPlatformText(context: Context, text: String, toast: String = "已复制") {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val safe=ProviderStore(context).redact(text)
    val clip=ClipData.newPlainText("Hoshino",safe)
    if(android.os.Build.VERSION.SDK_INT>=33)clip.description.extras=PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE,true) }
    cm.setPrimaryClip(clip)
    Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
}

internal fun shareRedactedPlatformText(context: Context,text: String) {
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,ProviderStore(context).redact(text)),"分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
