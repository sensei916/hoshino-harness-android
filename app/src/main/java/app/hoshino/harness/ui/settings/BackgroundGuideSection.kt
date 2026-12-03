package app.hoshino.harness.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.hoshino.harness.phone.setup.BackgroundGuide
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.R

@Composable
internal fun BackgroundGuideSection() {
    val context = LocalContext.current
    val manufacturer = remember { BackgroundGuide.forDevice(Build.MANUFACTURER, Build.BRAND) }
    val tips = when (manufacturer) {
        BackgroundGuide.Android -> R.array.background_android
        BackgroundGuide.Xiaomi -> R.array.background_xiaomi
        BackgroundGuide.Oppo -> R.array.background_oppo
        BackgroundGuide.Vivo -> R.array.background_vivo
        BackgroundGuide.Huawei -> R.array.background_huawei
        BackgroundGuide.Honor -> R.array.background_honor
    }
    var exempt by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        exempt = context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
    }
    val unavailable = stringResource(R.string.background_settings_unavailable)
    fun open(intent: Intent) {
        runCatching { context.startActivity(intent) }.onFailure { toast(context, unavailable) }
    }
    SectionLabel(stringResource(R.string.background_guide))
    GroupCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            val t = HoshinoTheme.type
            val c = HoshinoTheme.colors
            Text(stringResource(R.string.background_guide_intro), style = t.body, color = c.text)
            context.resources.getStringArray(tips).forEachIndexed { index, line ->
                Text("${index + 1}. $line", Modifier.padding(top = 8.dp), style = t.caption, color = c.text2)
            }
        }
        Hairline()
        ListRow(
            stringResource(R.string.background_open_app_settings),
            showChevron = true,
            onClick = { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) },
        )
        Hairline()
        ListRow(
            stringResource(R.string.background_open_optimization),
            subtitle = stringResource(if (exempt) R.string.background_system_exempt else R.string.background_system_optimized),
            showChevron = true,
            onClick = { open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
        )
    }
}
