package dev.hoshino.bridge.oauth

/** Only ports opened by this app's OAuth callback listeners. */
object OwnListeningPorts {
    private val ports = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    fun add(port: Int) { ports += port }
    fun remove(port: Int) { ports -= port }
    fun snapshot(): Set<Int> = ports.toSet()
}
