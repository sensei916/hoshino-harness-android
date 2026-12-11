package dev.hoshino.bridge

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SquadSubscriptionTest {
    @Test fun readyWaitsForActualSnapshotAndReusesConfirmedSocket() = runBlocking {
        val server=MockWebServer()
        val opened=CompletableDeferred<WebSocket>()
        val opens=AtomicInteger()
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Set-Cookie","local_test=a; Path=/"))
        server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String){webSocket.close(code,reason)}
            override fun onMessage(webSocket: WebSocket, text:String){
                val msg=JSONObject(text)
                if(msg.optString("type")=="open" && msg.optString("streamId")=="session:room-a"){
                    opens.incrementAndGet()
                    opened.complete(webSocket)
                }
            }
        }))
        server.start()
        val mapped=CompletableDeferred<Unit>()
        val client=SessionClient({}, {}, { _, value -> if(value.optString("type")=="snapshot")mapped.complete(Unit) })
        try {
            client.connect(server.port,"fixture")
            val ready=async{client.followReady("room-a",3000)}
            val socket=withTimeout(3000){opened.await()}
            assertFalse(ready.isCompleted)
            assertFalse(mapped.isCompleted)
            assertTrue(socket.send("""{"type":"item","streamId":"session:room-a","value":{"type":"snapshot","records":[]}}"""))
            withTimeout(3000){ready.await()}
            assertTrue(mapped.isCompleted)
            client.followReady("room-a",200)
            assertEquals(1,opens.get())
        } finally { client.close(); server.close() }
    }

    @Test fun confirmationFromAnotherMemberCannotReleaseThisMember() = runBlocking {
        val server=MockWebServer()
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Set-Cookie","local_test=a; Path=/"))
        server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String){webSocket.close(code,reason)}
            override fun onMessage(webSocket: WebSocket, text:String){
                if(JSONObject(text).optString("type")=="open")webSocket.send(
                    """{"type":"item","streamId":"session:other","value":{"type":"snapshot","records":[]}}""")
            }
        }))
        server.start()
        val client=SessionClient({}, {})
        try {
            client.connect(server.port,"fixture")
            val error=runCatching{client.followReady("room-b",180)}.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertTrue(error?.message.orEmpty().contains("未发送"))
        } finally { client.close(); server.close() }
    }
    @Test fun reconnectDoesNotReuseThePreviousSocketsSnapshot() = runBlocking {
        val server=MockWebServer()
        val first=CompletableDeferred<WebSocket>()
        val second=CompletableDeferred<WebSocket>()
        val restored=CompletableDeferred<Unit>()
        fun peer(open:CompletableDeferred<WebSocket>)=MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
            override fun onClosing(socket:WebSocket,code:Int,reason:String){socket.close(code,reason)}
            override fun onMessage(socket:WebSocket,text:String){
                if(JSONObject(text).optString("type")=="open")open.complete(socket)
            }
        })
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Set-Cookie","local_test=a; Path=/"))
        server.enqueue(peer(first))
        server.enqueue(peer(second))
        server.start()
        val client=SessionClient({}, { if(it=="restored")restored.complete(Unit) })
        val snapshot="""{"type":"item","streamId":"session:room-reconnect","value":{"type":"snapshot","records":[]}}"""
        try{
            client.connect(server.port,"fixture")
            val initial=async{client.followReady("room-reconnect",3000)}
            val peer1=withTimeout(3000){first.await()}
            peer1.send(snapshot)
            withTimeout(3000){initial.await()}
            peer1.close(1000,"fixture reconnect")
            withTimeout(3000){restored.await()}
            val peer2=withTimeout(3000){second.await()}
            val ready=async(start=CoroutineStart.UNDISPATCHED){client.followReady("room-reconnect",3000)}
            assertFalse(ready.isCompleted)
            assertTrue(peer2.send(snapshot))
            withTimeout(3000){ready.await()}
        }finally{client.close();server.close()}
    }

    @Test fun cancelledLocalRpcDoesNotBlockTheNextMemberRequest() = runBlocking {
        val server=MockWebServer()
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Set-Cookie","local_test=a; Path=/"))
        server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
            override fun onClosing(socket:WebSocket,code:Int,reason:String){socket.close(code,reason)}
        }))
        server.enqueue(MockResponse().setHeadersDelay(800,TimeUnit.MILLISECONDS).setBody("""{"result":{"ok":true,"value":{"stale":true}}}"""))
        server.enqueue(MockResponse().setBody("""{"result":{"ok":true,"value":{"ack":true}}}"""))
        server.start()
        val client=SessionClient({}, {})
        try{
            client.connect(server.port,"fixture")
            assertNotNull(server.takeRequest(2,TimeUnit.SECONDS))
            assertNotNull(server.takeRequest(2,TimeUnit.SECONDS))
            val stalled=async{client.rpc("session/list",JSONObject(),timeoutSeconds=8)}
            val recorded=withContext(Dispatchers.IO){server.takeRequest(2,TimeUnit.SECONDS)}
            assertEquals("/api/session/list",recorded?.path)
            withTimeout(1500){stalled.cancelAndJoin()}
            assertTrue(stalled.isCancelled)
            val followup=withTimeout(2500){client.rpc("session/list",JSONObject(),timeoutSeconds=2)}
            assertTrue(followup.getBoolean("ack"))
        }finally{client.close();server.close()}
    }

}
