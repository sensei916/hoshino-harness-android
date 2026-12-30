package app.hoshino.harness.browser

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.WebView
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject

internal object WebTouch {
    suspend fun eval(web: WebView, code: String) = suspendCancellableCoroutine<String> { c ->
        web.evaluateJavascript(code) { if (c.isActive) c.resume(it ?: "null") }
    }

    private suspend fun locate(web: WebView, a: JSONObject): JSONObject {
        val query = a.optString("selector")
        val target = if (query.isNotBlank()) {
            require(query.length <= 512)
            "document.querySelector(" + JSONObject.quote(query) + ")"
        } else "document.elementFromPoint(${a.getDouble("x")},${a.getDouble("y")})"
        val mode = a.getString("kind")
        val text = JSONObject.quote(a.optString("value").also { require(it.length <= 8192) })
        val code = """
          (()=>{const el=$target;if(!el)return null;
          el.scrollIntoView({block:"nearest",inline:"nearest",behavior:"instant"});
          const r=el.getBoundingClientRect(),x=r.x+r.width/2,y=r.y+r.height/2;
          const top=document.elementFromPoint(x,y);
          if(!r.width||!r.height||!top||!el.contains(top))return null;
          if(${mode=="focus" || mode=="fill"})el.focus();
          if(${mode=="fill"}){
            if(!el.select||el.type==="password"||el.readOnly)return null;
            el.select();document.execCommand("insertText",false,$text);
          }
          return {x,y}})()
        """.trimIndent()
        val result = eval(web, code)
        check(result.startsWith("{")) { "页面元素不存在或已被遮挡" }
        return JSONObject(result)
    }

    suspend fun run(web: WebView, a: JSONObject) {
        val kind = a.getString("kind")
        when (kind) {
            "wait" -> delay(a.optLong("ms", 100).coerceIn(0, 3000))
            "focus", "fill" -> locate(web, a)
            "scroll" -> eval(web, "window.scrollBy(${a.optInt("x", 0)},${a.optInt("y", 300)})")
            "press" -> {
                val key = when (a.getString("value")) {
                    "Enter" -> KeyEvent.KEYCODE_ENTER
                    "Escape" -> KeyEvent.KEYCODE_ESCAPE
                    "Tab" -> KeyEvent.KEYCODE_TAB
                    "Backspace" -> KeyEvent.KEYCODE_DEL
                    else -> error("不支持该按键")
                }
                web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            }
            "tap", "swipe" -> {
                val pos = if (a.has("selector")) locate(web, a) else a
                val x = pos.getDouble("x").toFloat()
                val y = pos.getDouble("y").toFloat()
                require(x in 0f..web.width.toFloat() && y in 0f..web.height.toFloat())
                val start = SystemClock.uptimeMillis()
                fun touch(action: Int, px: Float, py: Float) {
                    val ev = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, px, py, 0)
                    ev.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { web.dispatchTouchEvent(ev) } finally { ev.recycle() }
                }
                touch(MotionEvent.ACTION_DOWN, x, y)
                val dx = if (kind == "swipe") a.optDouble("x2", x.toDouble()).toFloat() - x else 0f
                val dy = if (kind == "swipe") a.optDouble("y2", 0.0).toFloat() - y else 0f
                try {
                    if (kind == "swipe") for (i in 1..8) {
                        delay(a.optLong("ms", 150).coerceIn(16, 2000) / 8)
                        touch(MotionEvent.ACTION_MOVE, x + dx * i / 8, y + dy * i / 8)
                    }
                    touch(MotionEvent.ACTION_UP, x + dx, y + dy)
                } catch (e: Exception) {
                    touch(MotionEvent.ACTION_CANCEL, x, y)
                    throw e
                }
            }
            else -> error("不支持该手势")
        }
    }
}
