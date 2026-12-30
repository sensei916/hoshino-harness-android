package dev.hoshino.bridge

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Binary loopback transport. No listening TCP port or external clipboard data. */
internal class UdsBridgeServer(
    private val scope: CoroutineScope,
    private val token: String,
    private val redact: (String) -> String,
    private val handler: suspend (String, JSONObject) -> Any
) : Closeable {
    val name = "hoshino-" + UUID.randomUUID()
    private val server = LocalServerSocket(name)
    private val clients = ConcurrentHashMap.newKeySet<LocalSocket>()
    private val listener = scope.launch(Dispatchers.IO) {
        while (isActive) {
            val socket = try { server.accept() } catch (_: Exception) { break }
            if (socket.peerCredentials.uid != Process.myUid() || clients.size >= 8) {
                socket.close()
                continue
            }
            clients.add(socket)
            launch { try { socket.use { serve(it) } } catch (_: Exception) { } finally { clients.remove(socket) } }
        }
    }
    private suspend fun serve(socket: LocalSocket) = supervisorScope {
        socket.soTimeout = 3000
        val input = DataInputStream(socket.inputStream.buffered())
        val output = DataOutputStream(socket.outputStream.buffered())
        val jobs = ConcurrentHashMap<Int, Job>()
        fun write(id: Int, value: JSONObject) {
            val bytes = value.toString().toByteArray()
            require(bytes.size in 1..MAX)
            synchronized(output) {
                output.writeInt(MAGIC); output.writeInt(id); output.writeInt(bytes.size)
                output.write(bytes); output.flush()
            }
        }
        var ready = false
        try {
            while (isActive) {
                check(input.readInt() == MAGIC)
                val id = input.readInt()
                val size = input.readInt()
                require(size in 1..(if (ready) MAX else 512))
                val data = ByteArray(size)
                input.readFully(data)
                val payload = JSONObject(String(data, Charsets.UTF_8))
                if (!ready) {
                    check(id == 0 && MessageDigest.isEqual(payload.getString("auth").toByteArray(), token.toByteArray()))
                    socket.soTimeout = 0
                    ready = true
                    write(0, JSONObject().put("ok", true))
                    continue
                }
                if (id == 0) { jobs[payload.optInt("cancel")]?.cancel(); continue }
                require(id > 0 && !jobs.containsKey(id) && jobs.size < 64)
                val method = payload.getString("method")
                require(method in METHODS)
                val job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    try {
                        val result = handler(method, payload.getJSONObject("body"))
                        ensureActive()
                        write(id, JSONObject().put("ok", true).put("value", result))
                    } catch (error: Exception) {
                        if (isActive) runCatching {
                            write(id, JSONObject(AndroidCallbackServer.errorBody(error, redact)).put("ok", false))
                        }.onFailure { socket.close() }
                    } finally { jobs.remove(id) }
                }
                jobs[id] = job
                job.start()
            }
        } finally { jobs.values.forEach { it.cancel() } }
    }
    override fun close() {
        listener.cancel()
        runCatching { server.close() }
        clients.forEach { runCatching { it.close() } }
    }
    companion object {
        const val MAGIC = 0x484d3401
        const val MAX = 16 * 1024 * 1024
        val METHODS = setOf("phone", "device-info", "browser-cdp", "phone-macro", "screen-frame")
    }
}
