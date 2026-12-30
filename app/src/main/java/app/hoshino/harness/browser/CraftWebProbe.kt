package app.hoshino.harness.browser

import org.json.JSONArray
import org.json.JSONObject

/** Only the two packaged expressions are executable. The bridge supplies numbers and part names. */
internal object CraftWebProbe {
    private val name = Regex("""[\p{L}\p{N}_.:-]{1,64}""")
    fun seek(request: JSONObject): String {
        val time = if (request.has("at")) request.get("at") as? Number ?: error("无效的时间") else 0
        require(time.toDouble() == time.toInt().toDouble() && time.toInt() in 0..10_000)
        return WEB_CRAFT_SEEK + "(" + time.toInt() + ")"
    }

    fun inspect(request: JSONObject): String {
        val links = if (request.has("links")) request.getJSONArray("links") else JSONArray()
        require(links.length() <= 56)
        val data = JSONArray()
        for (i in 0 until links.length()) {
            val pair = links.getJSONArray(i)
            require(pair.length() == 2)
            val a = pair.get(0) as? String ?: error("需要部件名")
            val b = pair.get(1) as? String ?: error("需要部件名")
            require(name.matches(a) && name.matches(b) && a != b)
            data.put(JSONArray().put(a).put(b))
        }
        return WEB_CRAFT_PROBE + "(" + data + ")"
    }
}
