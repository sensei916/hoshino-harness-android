package app.hoshino.harness.phone

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.hoshino.harness.R

/** m2.11: 下拉快捷开关「Hoshino 悬浮球」，点一下在 智能 → 常驻 → 关闭 之间切换，不用进 App。 */
class BallTileService : TileService() {
    override fun onStartListening() { refresh() }

    override fun onClick() {
        PhoneBallMode.of(this).cycle()
        refresh()
    }

    private fun refresh() {
        val t = qsTile ?: return
        val m = PhoneBallMode.of(this).mode.value
        t.label = "悬浮球"
        t.subtitle = m.label
        t.state = if (m == BallMode.Off) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        t.icon = Icon.createWithResource(this, R.drawable.ic_hoshino_mark_mono)
        t.contentDescription = "Hoshino 悬浮球：${m.label}，${m.hint}"
        t.updateTile()
    }
}
