package dev.hoshino.bridge

import java.net.URI

/** Allow an unauthenticated Ollama selected by the user on the phone or a private LAN.
 * Host names other than localhost are intentionally not resolved by the credential path.
 */
internal fun localOllama(p: Provider): Boolean {
    if (p.type != "openai-compatible") return false
    val uri = runCatching { URI(p.baseURL) }.getOrNull() ?: return false
    if (uri.scheme !in listOf("http", "https") || uri.userInfo != null || uri.query != null || uri.fragment != null) return false
    if (uri.port != 11434 && p.id != "ollama" && p.metadata.optString("catalogId") != "ollama") return false
    val host = uri.host?.lowercase() ?: return false
    if (host in setOf("localhost", "[::1]", "::1")) return true
    if (!host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))) return false
    val parts = host.split('.')
    if (parts.any { it.length > 1 && it.startsWith('0') }) return false
    val ip = parts.map(String::toInt)
    if (ip.any { it !in 0..255 }) return false
    return ip[0] == 127 || ip[0] == 10 || ip[0] == 192 && ip[1] == 168 ||
        ip[0] == 172 && ip[1] in 16..31
}
