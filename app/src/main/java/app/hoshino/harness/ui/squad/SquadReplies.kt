package app.hoshino.harness.ui.squad

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlin.math.sin

internal enum class MemberReply(val label:String) {
    Connecting("正在连接"), Awaiting("等待首字"), Streaming("正在回复")
}
internal data class ReplyBadge(val id:String,val name:String,val state:MemberReply)

/** Queued / blocked / finished members never animate. Partial historical messages aren't live. */
internal fun respondingMembers(room:SquadRoom):List<ReplyBadge>{
    if(!room.busy || room.paused) return emptyList()
    val writing=room.posts.filter{it.author==SquadAuthor.MEMBER && it.streaming && !it.interrupted && it.text.isNotBlank()}.mapNotNullTo(hashSetOf()){it.memberId}
    val tasks=room.tasks.filter{it.stage==SquadStage.ACTIVE}
    return room.members.mapNotNull { member ->
        val running=tasks.firstOrNull{it.ownerId==member.spec.id}
        val state=when {
            member.spec.id in writing -> MemberReply.Streaming
            running?.note=="正在回复" -> MemberReply.Awaiting // exact TurnStarted receipt
            running!=null -> MemberReply.Connecting
            else -> null
        }
        state?.let{ReplyBadge(member.spec.id,member.spec.name,it)}
    }
}

/** A flat status rail above the keyboard, including before first public delta. Screen readers get
 * discrete status changes, not a second readout of the live transcript on every token. */
@Composable internal fun MemberReplyRail(badges:List<ReplyBadge>) {
    if(badges.isEmpty())return
    val c=HoshinoTheme.colors
    LazyRow(Modifier.fillMaxWidth().testTag("squad.responses").semantics { liveRegion=LiveRegionMode.Polite },
        contentPadding=PaddingValues(horizontal=15.dp,vertical=4.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        items(badges,key={it.id}) { badge->
            val active=badge.state!=MemberReply.Connecting
            val ink=if(active)c.accent else c.text2
            Row(Modifier.testTag("squad.responding.${badge.id}").background(if(active)c.accentSoft else c.fill,RoundedCornerShape(20.dp))
                .padding(horizontal=10.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                ReplyPulse(badge.state)
                Text("${badge.name} · ${badge.state.label}",style=HoshinoTheme.type.footnote,color=ink,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable internal fun ReplyPulse(state:MemberReply) {
    val c=HoshinoTheme.colors
    val tint=if(state==MemberReply.Connecting)c.text2 else c.accent
    val beat=if(HoshinoTheme.motion.enabled && state!=MemberReply.Connecting)
        rememberInfiniteTransition(label="squad-reply").animateFloat(0f,1f,
            infiniteRepeatable(tween(if(state==MemberReply.Streaming)1050 else 1650,easing=LinearEasing)),label="pulse")
        else null
    Canvas(Modifier.size(13.dp,11.dp)){
        val mid=size.height/2f;val phase=(beat?.value?:.20f)*6.283185f
        for(k in 0..2) {
            val amplitude=if(state==MemberReply.Connecting) .13f else .15f+.25f*(.5f+.5f*sin(phase-k*1.7f))
            val x=size.width*(.2f+.3f*k)
            drawLine(tint,Offset(x,mid-size.height*amplitude),Offset(x,mid+size.height*amplitude),
                strokeWidth=1.7.dp.toPx(),cap=StrokeCap.Round)
        }
    }
}
