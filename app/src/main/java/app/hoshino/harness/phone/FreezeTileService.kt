package app.hoshino.harness.phone

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import app.hoshino.harness.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** m2.14 下拉快捷开关「一键冻结」：把玩机工具箱里「自动冻结」列表的应用全部冻结。 */
class FreezeTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartListening() { refresh() }

    override fun onClick() {
        val auto = AutoFreeze.of(this)
        if (auto.list.value.isEmpty()) { toast("自动冻结列表是空的：在 Hoshino → 玩机 里添加"); return }
        qsTile?.let { it.state = Tile.STATE_ACTIVE; it.subtitle = "冻结中…"; it.updateTile() }
        scope.launch {
            val (ok, bad) = withContext(Dispatchers.IO) { auto.freezeAll() }
            toast("已冻结 $ok 个" + if (bad > 0) "，失败 $bad 个（检查系统通道）" else "")
            refresh()
        }
    }

    private fun refresh() {
        val t = qsTile ?: return
        t.label = "一键冻结"
        t.subtitle = "${AutoFreeze.of(this).list.value.size} 个应用"
        t.state = Tile.STATE_INACTIVE
        t.icon = Icon.createWithResource(this, R.drawable.ic_hoshino_mark_mono)
        t.updateTile()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel(); super.onDestroy() }
}
