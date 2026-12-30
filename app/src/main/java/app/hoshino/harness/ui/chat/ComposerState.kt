// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
// (m2.10 T1 steer withdraw/edit: 0.1.27 · 9bd29de ChatViewModel.withdrawSteer/editSteer, MessageMenu; re-implemented over dsh session/updateQueue.)
package app.hoshino.harness.ui.chat

import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.core.ReasoningEffort

/** 输入框草稿与本轮选项 */
data class ComposerState(
    val workspaceId: String = "ws-default",
    val presetId: String = "standard",
    val tier: PermissionTier = PermissionTier.WorkspaceWrite,
    val model: ModelRef? = null,
    val effort: ReasoningEffort = ReasoningEffort.Medium,
    val planMode: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
)

/** 撤回结果给用户的一句话；撤回成功不打扰（气泡消失本身就是反馈）。 */
fun steerWithdrawalMessage(result: app.hoshino.harness.core.SteerWithdrawal): String? = when (result) {
    app.hoshino.harness.core.SteerWithdrawal.Withdrawn -> null
    app.hoshino.harness.core.SteerWithdrawal.AlreadyTaken -> "这句已经交给模型了，撤回不了"
    app.hoshino.harness.core.SteerWithdrawal.NotWithdrawable -> "这句插话现在不能撤回"
    is app.hoshino.harness.core.SteerWithdrawal.Failed -> "撤回没有成功：" + result.reason
}

/** 「编辑」是否可用：输入框没有草稿和待发附件，且这句插话只有文字。 */
fun steerEditable(draft: String, composerHasAttachments: Boolean, item: app.hoshino.harness.core.ChatItem.User): Boolean =
    item.steer && draft.isBlank() && !composerHasAttachments && item.attachments.isEmpty() && item.text.isNotBlank()
