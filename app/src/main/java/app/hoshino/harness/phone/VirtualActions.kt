package app.hoshino.harness.phone

import org.json.JSONObject

internal suspend fun PhoneController.poolRequest(body:JSONObject):JSONObject {
    val session=body.getString("sessionId")
    val op=body.getString("operation")
    if(op=="list")return pool.list(session)
    when(op) {
        "acquire" -> openViewer()?.let { return JSONObject().put("ok",false).put("error",it) }
        "release" -> { stop(session,"虚拟屏已释放");release(session) }
        else -> error("未知虚拟屏操作")
    }
    return pool.list(session)
}

internal suspend fun PhoneController.liveRequest(body:JSONObject):JSONObject {
    val session=body.getString("sessionId")
    val op=body.getString("operation")
    val stream=liveStream
    if(op!="start")stream.check(session)
    when(op){
        "start" -> {
            openViewer()?.let { return JSONObject().put("ok",false).put("error",it) }
            stream.start(session)
        }
        "stop" -> stream.clear()
        "annotate" -> stream.annotate(session,body.getJSONArray("points"))
        "next" -> {
            val d=display.value ?: error("虚拟屏已释放")
            val after=body.optLong("after",-1)
            val frame=if(after>=0) d.awaitAfter(after,165) else d.latestStamp()
            stream.check(session)
            val report=handle(JSONObject().put("sessionId",session).put("action","observe")
                .put("full",after<0).put("tree_delta",true).put("lane",laneId))
            return report.put("frame_seq",frame?.seq ?: d.latestStamp()?.seq ?: -1)
                .put("new_frame",frame!=null && frame.seq>after).put("lane",laneId)
        }
        else -> error("未知画面订阅操作")
    }
    return JSONObject().put("ok",true).put("active",stream.active).put("lane",laneId)
        .put("strokes",stream.strokes.value.size)
}
