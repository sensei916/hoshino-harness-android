package app.hoshino.harness.ui.workbench

import android.app.role.RoleManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.theme.HIcons

@Composable
internal fun ScreenAssistantSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val roles = remember(context) { context.getSystemService(RoleManager::class.java) }
    fun isDefault(): Boolean = roles?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
    var current by remember { mutableStateOf(isDefault()) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { current = isDefault() }
    PageScaffold("屏幕助手", onBack) {
        GroupCard {
            ListRow(
                if (current) "Hoshino 已设为默认助手" else "设为系统默认助手",
                subtitle = "用手机的助手手势呼出。可将系统提供的截图或圈选区域带入对话。",
                icon = HIcons.Eye,
                showChevron = true,
                onClick = {
                    val requestRole = roles?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true && !isDefault()
                    runCatching {
                        request.launch(if (requestRole) roles!!.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
                            else Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                    }.onFailure { toast(context, "请从系统设置打开「默认数字助手」") }
                },
            )
        }
    }
}
