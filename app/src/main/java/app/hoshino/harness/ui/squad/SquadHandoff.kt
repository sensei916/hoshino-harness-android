package app.hoshino.harness.ui.squad

internal fun squadHandoffDraft(room:SquadRoom, focusedPost:String?=null): String?{
    val referenced=room.posts.lastOrNull{it.id==focusedPost && !it.streaming && it.author!=SquadAuthor.SYSTEM}
    val history=room.posts.filter{!it.streaming && it.author!=SquadAuthor.SYSTEM}
    val chosen=if(referenced!=null)history.takeWhile{it.id!=referenced.id}.takeLast(2)+referenced else history.takeLast(5)
    if(chosen.isEmpty())return null
    val names=room.members.associate{it.spec.id to it.spec.name}
    return buildString{
        append("请接手群聊「");append(room.name.take(60));append("」中的任务。先根据下面的公开记录确认要做什么；不要把讨论中的说法当成已验证事实。\n\n")
        for(post in chosen){
            val name=if(post.author==SquadAuthor.USER)"我" else names[post.memberId] ?: "群成员"
            val text=if(post.author==SquadAuthor.USER)post.text else publicSquadText(post.text)
            append("[");append(name.take(40));if(post.interrupted)append(" · 未完成");append("] ")
            append(text.take(if(post==referenced)1400 else 650))
            if(post.files.isNotEmpty()){
                append("\n原群附件名（随此草稿不传文件内容）：")
                append(post.files.joinToString("、"){it.name.take(100)})
            }
            append("\n\n")
        }
    }.trim().take(4700)
}
