package app.hoshino.harness.ui.squad

import app.hoshino.harness.squad.SquadFile
import app.hoshino.harness.squad.SQUAD_MAX_FILES
import app.hoshino.harness.squad.squadStorage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.HoshinoMotion
import app.hoshino.harness.ui.theme.clearLiquidEdge
import app.hoshino.harness.appearance.LiquidSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun SquadComposer(room:SquadRoom,models:Map<String,SquadModelChoice>,dispatch:SquadDispatch,pending:List<String>,
                                       compact:Boolean,onMode:()->Unit,onRoster:()->Unit,quote:Pair<String,String>?,consumeQuote:()->Unit) {
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    val motion=HoshinoTheme.motion
    val glass=HoshinoTheme.allowsLiquid(LiquidSurface.SquadControls)
    val context=LocalContext.current
    val storage=remember(context){squadStorage(context)}
    val scope=rememberCoroutineScope()
    var files by remember(room.id){mutableStateOf<List<SquadFile>>(emptyList())}
    var importing by remember(room.id){mutableStateOf(false)}
    var fileError by rememberSaveable(room.id){mutableStateOf<String?>(null)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty())scope.launch{
            importing=true
            fileError=null
            try {
                val available=SQUAD_MAX_FILES-files.size
                val rejected=mutableListOf<String>()
                if(uris.size>available)rejected+="每次最多 3 个附件"
                uris.distinct().take(available).forEach{uri->
                    try{files=files+storage.reference(uri)}
                    catch(e:CancellationException){throw e}
                    catch(e:IllegalArgumentException){rejected+=(e.message ?: "附件无法导入")}
                    catch(e:IllegalStateException){rejected+=(e.message ?: "群聊无法保存附件")}
                    catch(_:Exception){rejected+="无法读取所选文件"}
                }
                fileError=rejected.distinct().joinToString("；").ifBlank{null}
            }finally{importing=false}
        }
    }
    var value by rememberSaveable(room.id,stateSaver=TextFieldValue.Saver){mutableStateOf(TextFieldValue(""))}
    LaunchedEffect(quote?.first){
        quote?.let{(_,text)->
            val addition=(if(text.trimStart().startsWith("@")) "" else "引用： ")+text.trim().replace(Regex("\\s+")," ").take(440)
            val join=if(value.text.isBlank())"" else "\n\n"
            val complete=(value.text+join+addition).take(MAX_SQUAD_TEXT)
            value=TextFieldValue(complete,TextRange(complete.length))
            consumeQuote()
        }
    }
    var listOpen by rememberSaveable(room.id){mutableStateOf(false)}
    var dismissedFor by remember(room.id){mutableStateOf<IntRange?>(null)}
    val members=remember(room.members){room.members.map{it.spec}}
    val range=if(value.selection.collapsed)mentionRange(value.text,value.selection.end) else null
    val term=range?.let{value.text.substring(it.first+1,it.last+1)}.orEmpty()
    val mentions=remember(value.text,members){mentionedMembers(value.text,members)}
    val show=listOpen || (range!=null && dismissedFor!=range)
    val candidates=if(listOpen)members else members.filter{it.name.contains(term,true)||roleLabel(it.role).contains(term,true)}
    val waiting="send:${room.id}" in pending
    val recipients=if(mentions.isNotEmpty())members.filter{it.id in mentions} else members
    val missing=recipients.isEmpty() || recipients.all{it.modelId !in models}
    val canInterrupt=!room.busy || (mentions.isNotEmpty() && mentions.all{id->room.members.any{it.spec.id==id && (it.phase==SquadPhase.WORKING || it.phase==SquadPhase.CHECKING)}})
    val localOnly=value.text.isBlank() && files.isNotEmpty() && files.none{it.info.readable}
    val ok= canInterrupt && !waiting && !room.paused && room.blockedReason.isNullOrBlank() && (!missing || localOnly) &&
        !importing && (!room.busy || files.isEmpty()) && (value.text.isNotBlank() || files.isNotEmpty()) && value.text.length<=MAX_SQUAD_TEXT && (localOnly || room.mode!=SquadMode.MENTION || mentions.isNotEmpty())
    fun post(){
        if(!ok)return
        val sent=value.text
        val included=files
        dispatch(SquadAction.Send(room.id,sent.trim(),mentions,included)){
            if(value.text==sent)value=TextFieldValue("")
            files=files.filterNot{it in included}
            listOpen=false;dismissedFor=null;fileError=null
        }
    }
    fun choose(m:SquadMemberSpec){
        if(listOpen && m.id in mentions){
            val new=removeMemberMention(value.text,m.name);value=TextFieldValue(new,TextRange(new.length))
        }else{
            val old=value.text
            val start=range?.first ?: value.selection.min
            var end=range?.let{it.last+1} ?: value.selection.max
            if(range!=null) { // Replacing a partially edited existing handle must not leave a suffix.
                while(end<old.length && !old[end].isWhitespace() && (old[end].isLetterOrDigit() || old[end]=='_' || old[end]=='-'))end++
            }
            val prefix=if(start>0 && !old[start-1].isWhitespace() && range==null)" " else ""
            val add=prefix+"@"+m.name+" "
            val next=old.replaceRange(start,end,add)
            if(next.length<=MAX_SQUAD_TEXT)value=TextFieldValue(next,TextRange(start+add.length))
        }
        dismissedFor=null
    }
    Column(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=4.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            HButton(room.mode.title+(if(room.mode==SquadMode.DISCUSS)" · ${room.rounds} 轮" else ""),onMode,
                Modifier.testTag("squad.routing"),style=BtnStyle.Ghost,icon=HIcons.Fork,compact=true)
            if(compact) IconBtn(HIcons.Agents,"群成员与配置",onRoster)
            Spacer(Modifier.weight(1f))
            if(room.busy && !canInterrupt && !show) Text("请 @ 正在发言的成员",style=t.footnote,color=c.text2,maxLines=1)
            else if(value.text.length>=MAX_SQUAD_TEXT-60) Text("${value.text.length} / $MAX_SQUAD_TEXT",style=t.footnote,color=c.text2,maxLines=1)
            else if(room.mode==SquadMode.MENTION && mentions.isEmpty() && !show)
                Text("先 @ 一位成员",style=t.footnote,color=c.text2,maxLines=1)
            else if(mentions.isNotEmpty())Text("已点名 ${mentions.size} 位",style=t.footnote,color=c.text2,maxLines=1)
        }
        AnimatedVisibility(show,enter=fadeIn(HoshinoMotion.tween(motion,150))+slideInVertically(HoshinoMotion.pageSpring(motion)){it/4},
            exit=fadeOut(HoshinoMotion.tween(motion,100))+slideOutVertically(HoshinoMotion.pageSpring(motion)){it/5}){
            Column(Modifier.fillMaxWidth().background(c.fill,RoundedCornerShape(12.dp)).padding(start=8.dp,end=3.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text(if(listOpen)"选择成员，可多选" else "点名成员",style=t.footnote,color=c.text2,modifier=Modifier.weight(1f))
                    IconBtn(HIcons.Close,"关闭点名列表",{listOpen=false;dismissedFor=range})
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    if(candidates.isEmpty())Text("没有匹配的成员",style=t.caption,color=c.text2,modifier=Modifier.padding(bottom=7.dp))
                    candidates.forEach{m->StudioChoice((if(m.id in mentions)"✓ " else "@")+m.name,m.id in mentions){choose(m)}}
                }
            }
        }
        val source=remember{MutableInteractionSource()};val shape=RoundedCornerShape(26.dp)
        val focused by source.collectIsFocusedAsState()
        val shell=if(glass) Modifier.clearLiquidEdge(shape,focused=focused)
            else Modifier.background(c.fill,shape)
        Column(Modifier.fillMaxWidth().then(shell).padding(horizontal=3.dp,vertical=2.dp)){
            AnimatedVisibility(files.isNotEmpty(),enter=fadeIn(HoshinoMotion.tween(motion,150)),exit=fadeOut(HoshinoMotion.tween(motion,100))){
                Column(Modifier.fillMaxWidth().padding(start=8.dp,end=5.dp,top=4.dp)){
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        files.forEach{file->
                            Row(Modifier.background(c.fill,RoundedCornerShape(12.dp)).padding(start=8.dp),verticalAlignment=Alignment.CenterVertically){
                                HIcon(HIcons.File,size=14.dp,tint=c.text2)
                                Text(file.info.name,style=t.caption,color=c.text,maxLines=1,overflow=TextOverflow.Ellipsis,
                                    modifier=Modifier.widthIn(max=134.dp).padding(start=4.dp))
                                IconBtn(HIcons.Close,"移除 ${file.info.name}",{files=files.filterNot{it.info.id==file.info.id};fileError=null;scope.launch{storage.discard(file)}},enabled=!waiting)
                            }
                        }
                    }
                    Text(if(room.busy)"附件等本轮结束后发送" else "引用原件，不上传完整文件；随消息仅提供可读片段",style=t.footnote,color=c.text2)
                }
            }
            if(importing)Text("正在记录原文件引用…",style=t.footnote,color=c.text2,modifier=Modifier.padding(start=8.dp,top=4.dp))
            fileError?.let{Text(it,style=t.footnote,color=c.danger,modifier=Modifier.padding(start=8.dp,top=4.dp))}
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                SquadControl(HIcons.Paperclip,"引用本地文件",{picker.launch(arrayOf("*/*"))},Modifier.testTag("squad.attach"),
                    enabled=!importing && !waiting && files.size<SQUAD_MAX_FILES)
                IconBtn(HIcons.At,"点名成员",{listOpen=!listOpen;dismissedFor=if(listOpen)null else range},Modifier.testTag("squad.mention"))
                BasicTextField(value=value,onValueChange={v->if(v.text.length<=MAX_SQUAD_TEXT){value=v;dismissedFor=null}},
                    modifier=Modifier.weight(1f).testTag("squad.input").semantics{contentDescription="群聊消息"},
                    textStyle=t.body.copy(color=c.text),interactionSource=source,maxLines=if(compact)2 else 4,cursorBrush=SolidColor(c.accent),
                    keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),keyboardActions=KeyboardActions(onSend={post()}),
                    decorationBox={inner->Box(Modifier.fillMaxWidth().padding(vertical=8.dp)){
                        SquadInputHint(value.text.isEmpty(),room.paused)
                        inner()
                    }})
                SquadControl(HIcons.ArrowUp,if(waiting)"正在发送" else "发送消息",::post,
                    Modifier.testTag("squad.send"),enabled=ok,tint=c.accent,primary=true)
            }
        }
    }
}

@Composable internal fun SquadControl(icon:ImageVector,label:String,onClick:()->Unit,modifier:Modifier=Modifier,
                                     enabled:Boolean=true,tint:Color=HoshinoTheme.colors.text,primary:Boolean=false) {
    val c=HoshinoTheme.colors
    if(!HoshinoTheme.allowsLiquid(LiquidSurface.SquadControls)){
        IconBtn(icon,label,onClick,modifier,tint=tint,enabled=enabled)
        return
    }
    val touch=remember{MutableInteractionSource()}
    val focus by touch.collectIsFocusedAsState()
    Box(modifier.size(46.dp).semantics{contentDescription=label}
        .clickable(touch,null,enabled=enabled,role=Role.Button,onClick=onClick),contentAlignment=Alignment.Center){
        val lens=if(enabled) Modifier.liquidControlSurface(CircleShape,touch,c.fill,emphasized=primary,pull=true,scoped=true)
            else Modifier.clearLiquidEdge(CircleShape,strength=.44f)
        Box(Modifier.size(35.dp).then(lens).then(if(focus)Modifier.border(1.dp,c.accent,CircleShape) else Modifier))
        HIcon(icon,size=18.dp,tint=tint.copy(alpha=if(enabled)1f else .42f))
    }
}

@Composable private fun SquadInputHint(visible:Boolean,paused:Boolean){
    val motion=HoshinoTheme.motion
    AnimatedVisibility(visible,enter=fadeIn(HoshinoMotion.tween(motion,130)),exit=fadeOut(HoshinoMotion.tween(motion,90))){
        Text(if(paused)"群聊已暂停，可先写草稿" else "发消息或 @ 成员…",style=HoshinoTheme.type.body,
            color=HoshinoTheme.colors.text2,maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}
