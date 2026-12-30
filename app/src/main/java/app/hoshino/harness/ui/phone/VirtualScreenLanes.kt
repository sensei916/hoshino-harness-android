package app.hoshino.harness.ui.phone

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.hoshino.harness.phone.PhoneController
import app.hoshino.harness.phone.PhoneTakeover

/** Lane selection follows the existing active displays. It does not create a display or steal a lease. */
@Composable
fun VirtualScreenPage(onBack: () -> Unit, onMcpView: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val first = remember(ctx) { PhoneController.of(ctx) }
    val active by first.pool.displays.collectAsState()
    val takeover by PhoneTakeover.of(ctx).pending.collectAsState()
    val current by first.pool.focused.collectAsState()
    val chosen = when {
        takeover != null -> first
        active.isEmpty() -> first
        else -> active[current] ?: active[1] ?: active.getValue(active.keys.min())
    }

    app.hoshino.harness.ui.workbench.DeskFocusKeys(screensOnly=true,run={ command ->
        val actions=app.hoshino.harness.ui.workbench.DeskCommand.entries
        val lane=actions.indexOf(command)-actions.indexOf(app.hoshino.harness.ui.workbench.DeskCommand.Display1)+1
        if(lane in 1..3 && takeover==null) first.pool.focus(lane)
        if(command==app.hoshino.harness.ui.workbench.DeskCommand.Abort)
            app.hoshino.harness.phone.HardwareKillSwitch.abort(ctx)
    }) {
    key(chosen) {
        VirtualLanePage(chosen, active.keys, { next ->
            if (takeover == null && first.pool.displays.value[next]?.display?.value != null) first.pool.focus(next)
        }, onBack, if (chosen === first) onMcpView else null)
    }
    }
}
