package app.hoshino.harness.ui.squad

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun RoleAvatar(seed:String,name:String,modifier:Modifier=Modifier,avatar:String="") {
    // The nearby visible name labels already provide accessibility semantics.
    val bitmap=remember(avatar) { if(SquadAvatars.isPhoto(avatar)) SquadAvatars.bitmap(avatar)?.asImageBitmap() else null }
    val frame=modifier.size(35.dp).clip(CircleShape).border(.75.dp,HoshinoTheme.colors.text.copy(alpha=.18f),CircleShape)
    if(bitmap!=null) Image(bitmap,null,frame,contentScale=ContentScale.Crop)
    else Image(painterResource(SquadAvatars.portrait(avatar,seed).resource),null,frame,contentScale=ContentScale.Crop)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun MemberPortraitPicker(seed:String,name:String,value:String,onImporting:(Boolean)->Unit={},change:(String)->Unit) {
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type;val context=LocalContext.current
    val scope=rememberCoroutineScope();val onChange by rememberUpdatedState(change)
    var importing by remember { mutableStateOf(false) };var issue by remember { mutableStateOf<String?>(null) }
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picked->
        if(picked!=null)scope.launch{
            importing=true;onImporting(true);issue=null
            try { val thumbnail=withContext(Dispatchers.IO){SquadAvatars.importPhoto(context.contentResolver,picked)};onChange(thumbnail) }
            catch(c:CancellationException){throw c}
            catch(e:Exception){issue=(e as? IllegalArgumentException)?.message?.takeIf{it in setOf("请选择一张静态照片","原图太大，请选 16 MB 以内的图片","请选择 16 MB 以内的图片","图片尺寸过大或过长，请先裁剪")} ?: "无法读取这张图片，原头像已保留。"}
            finally{importing=false;onImporting(false)}
        }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        RoleAvatar(seed,name,Modifier.size(47.dp),value)
        Column(Modifier.weight(1f)){
            Text("成员头像",style=t.bodyMedium,color=c.text)
            Text(when{importing->"正在读取图片…";SquadAvatars.isPhoto(value)->"自选照片 · 只在本机使用";value.isEmpty()->"默认 · "+SquadAvatars.portrait("",seed).title;else->"绒感伙伴 · "+SquadAvatars.portrait(value,seed).title},style=t.caption,color=c.text2)
        }
        HButton("相册",{issue=null;launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))},Modifier.testTag("squad.avatar.gallery"),style=BtnStyle.Ghost,compact=true,enabled=!importing)
    }
    FlowRow(Modifier.fillMaxWidth().selectableGroup(),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
        SquadAvatars.portraits.forEach {p->
            val selected=p.id==value
            Column(Modifier.width(48.dp).heightIn(min=60.dp).testTag("squad.avatar."+p.id)
                .selectable(selected,enabled=!importing,role=Role.RadioButton){issue=null;change(p.id)}.padding(vertical=2.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)){
                Box(Modifier.size(36.dp).border(if(selected)2.dp else 0.dp,if(selected)c.accent else Color.Transparent,CircleShape),contentAlignment=Alignment.Center) {
                    RoleAvatar(seed,p.title,Modifier.size(30.dp),p.id)
                }
                Text(p.title,style=t.footnote,color=if(selected)c.accent else c.text2)
            }
        }
    }
    if(value.isNotEmpty()) HButton("恢复默认头像",{issue=null;change("")},Modifier.testTag("squad.avatar.reset"),style=BtnStyle.Ghost,compact=true,enabled=!importing)
    issue?.let{ Text(it,color=c.danger,style=t.caption) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun MemberEffortPicker(value:String,model:SquadModelChoice?,change:(String)->Unit){
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    val available=model?.efforts.orEmpty().filter { it.isNotBlank() && it!="auto" }.distinct()
    StudioHeader("推理等级")
    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
        StudioChoice("自动",value.isBlank()){change("")}
        available.forEach{v-> StudioChoice(effortLabel(v),value==v){change(v)} }
    }
    Text(when {
        model==null -> "此模型当前未连接。仍可修改资料或切回自动。"
        value.isNotBlank() && value !in available -> "原设置："+effortLabel(value)+"。模型现未列出此档，建议切回自动。"
        available.isEmpty() -> "此模型未声明可调档位，自动模式下不强加推理参数。"
        value.isBlank() -> "按任务在模型支持的档位里自动选择，不需要额外调用模型。"
        else -> "只请求这个模型声明支持的档位。"
    },style=t.caption,color=c.text2)
}

@Composable internal fun SquadMemberProfileSheet(room:SquadRoom,member:SquadMember,model:SquadModelChoice?,
    pending:Boolean,error:String?,close:()->Unit,save:(String,String,String)->Unit){
    val spec=member.spec;val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    var name by rememberSaveable(room.id,spec.id){mutableStateOf(spec.name)}
    var avatar by rememberSaveable(room.id,spec.id){mutableStateOf(spec.avatar)}
    var effort by rememberSaveable(room.id,spec.id){mutableStateOf(spec.effort)}
    var cropping by remember { mutableStateOf(false) }
    val clean=name.trim()
    val problem=when{
        clean.length !in 1..24 || clean.any{!it.isLetterOrDigit() && it!='-' && it!='_'} -> "称呼需为 1–24 个字符，可用中英文、数字、下划线或短横线。"
        room.members.any{it.spec.id!=spec.id && it.spec.name.equals(clean,true)} -> "此群已有同名成员，换个称呼才能准确点名。"
        else -> null
    }
    HSheet(close,title="成员设置"){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=18.dp,vertical=9.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            HTextField(name,{name=it.take(24)},Modifier.testTag("squad.profile.name"),label="群内称呼",placeholder="用于 @ 点名")
            MemberPortraitPicker(spec.id,name,avatar,onImporting={cropping=it}){avatar=it}
            Hairline()
            MemberEffortPicker(effort,model){effort=it}
            Text(if(room.busy)"当前回复不会中断。称呼和头像保存后刷新，新档位从下一次尚未开始的回复生效。" else "资料只影响这位群成员；不会重置它的消息或会话。",style=t.footnote,color=c.text2)
            problem?.let{Text(it,color=c.danger,style=t.caption)}
            error?.let{StudioNotice(it,true)}
            HButton(if(pending)"正在保存…" else "保存成员设置",{save(clean,avatar,effort)},
                Modifier.fillMaxWidth().testTag("squad.profile.save"),style=BtnStyle.Primary,
                enabled=!pending && !cropping && problem==null && (clean!=spec.name || avatar!=spec.avatar || effort!=spec.effort))
            Spacer(Modifier.height(8.dp))
        }
    }
}
