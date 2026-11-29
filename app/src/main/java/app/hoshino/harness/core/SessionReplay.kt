package app.hoshino.harness.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * m2.13 会话回放网页：把 dsh 原版会话日志（插件导出的 `hoshino-session-export` JSON，已去掉已知密钥）转成**一个离线 HTML 文件**。
 * 对方用任何浏览器打开就能逐条回放：问题、思考、每一步工具调用和结果、回答；可暂停、调速、拖进度、跳到结尾、搜索。
 * 不需要任何服务器或链接服务（DSH Go 的回放链接要走它的分享服务）；文件发微信 / 邮件 / 网盘都行，完全由你掌控。
 *
 * 纯函数，无 Android 依赖，单测见 SessionReplayTest。
 */
object SessionReplay {
    const val MAX_TOOL_OUTPUT = 6_000
    const val MAX_ARGS = 1_500

    data class Entry(val kind: String, val text: String, val at: Long, val name: String = "", val detail: String = "", val error: Boolean = false, val turn: Int? = null)

    /** 从导出 JSON（或原始事件数组）解析出回放条目，按时间顺序。 */
    fun entries(exportJson: String): Pair<String, List<Entry>> {
        val root = runCatching { JSONObject(exportJson) }.getOrNull()
        val events = root?.optJSONArray("events") ?: runCatching { JSONArray(exportJson) }.getOrNull() ?: JSONArray()
        var title = root?.optJSONObject("session")?.optString("title").orEmpty()
        val out = ArrayList<Entry>()
        val toolIndex = HashMap<String, Int>()
        for (i in 0 until events.length()) {
            val raw = events.optJSONObject(i) ?: continue
            val e = raw.optJSONObject("event") ?: raw
            val type = e.optString("type")
            val data = e.optJSONObject("data") ?: continue
            val at = time(e.opt("time"))
            val turn = if (data.has("turn")) data.optInt("turn") else null
            when (type) {
                "session/title" -> data.optString("title").takeIf { it.isNotBlank() }?.let { title = it }
                "user/message" -> {
                    val kind = data.optJSONObject("source")?.optString("kind")
                    if (kind == null || kind == "user" || kind == "steer") {
                        val t = text(data.optJSONArray("content")).trim()
                        val images = count(data.optJSONArray("content"), "image")
                        if (t.isNotEmpty() || images > 0) out += Entry(if (kind == "steer") "steer" else "user", t + if (images > 0) "\n\n（附 $images 张图片）" else "", at, turn = turn)
                    }
                }
                "assistant/message" -> {
                    val m = data.optJSONObject("message") ?: continue
                    val reasoning = text(m.optJSONArray("content"), "reasoning").trim()
                    if (reasoning.isNotEmpty()) out += Entry("think", reasoning, at, turn = turn)
                    val t = text(m.optJSONArray("content")).trim()
                    if (t.isNotEmpty()) out += Entry("ai", t, at, turn = turn)
                }
                "tool/call" -> {
                    val name = data.optString("name", "tool")
                    val args = data.opt("arguments")?.let { if (it is String) it else it.toString() }.orEmpty()
                    toolIndex[data.optString("callId")] = out.size
                    out += Entry("tool", "", at, name = name, detail = prettyArgs(args), turn = turn)
                }
                "tool/result" -> {
                    val m = data.optJSONObject("message") ?: continue
                    val id = m.optJSONObject("source")?.optString("callId")?.takeIf { it.isNotEmpty() } ?: m.optString("toolCallId")
                    val idx = toolIndex[id] ?: continue
                    val body = text(m.optJSONArray("content")).let { if (it.length > MAX_TOOL_OUTPUT) it.take(MAX_TOOL_OUTPUT) + "\n…（其余 ${it.length - MAX_TOOL_OUTPUT} 字省略）" else it }
                    out[idx] = out[idx].copy(text = body, error = m.optBoolean("isError"))
                }
                "turn/end" -> if (data.optJSONObject("reason")?.optString("kind") == "aborted") out += Entry("stop", "本轮已停止", at, turn = turn)
            }
        }
        return title.ifBlank { "未命名会话" } to out
    }

    fun html(exportJson: String, exportedAt: Long = System.currentTimeMillis()): String {
        val (title, list) = entries(exportJson)
        val arr = JSONArray()
        for (e in list) arr.put(JSONObject().put("k", e.kind).put("t", e.text).put("at", e.at).put("n", e.name).put("d", e.detail).put("err", e.error))
        val data = JSONObject().put("title", title).put("exportedAt", exportedAt).put("items", arr).toString()
            .replace("</", "<\\/").replace("<!--", "<\\!--").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        return TEMPLATE.replace("%%TITLE%%", escape(title)).replace("%%DATA%%", data)
    }

    fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun prettyArgs(args: String): String {
        val pretty = runCatching { JSONObject(args).toString(2) }.getOrNull() ?: args
        return if (pretty.length > MAX_ARGS) pretty.take(MAX_ARGS) + "\n…" else pretty
    }

    private fun text(content: JSONArray?, type: String = "text"): String {
        if (content == null) return ""
        val sb = StringBuilder()
        for (i in 0 until content.length()) {
            val b = content.optJSONObject(i) ?: continue
            if (b.optString("type") == type) sb.append(b.optString("text"))
        }
        return sb.toString()
    }

    private fun count(content: JSONArray?, type: String): Int {
        if (content == null) return 0
        var n = 0
        for (i in 0 until content.length()) if (content.optJSONObject(i)?.optString("type") == type) n++
        return n
    }

    private fun time(v: Any?): Long = when (v) {
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: runCatching { java.time.Instant.parse(v).toEpochMilli() }.getOrDefault(0L)
        else -> 0L
    }

    private val TEMPLATE = """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="generator" content="Hoshino Harness · 会话回放">
<title>%%TITLE%% · Hoshino 回放</title>
<style>
:root{--bg:#f6f6f8;--fg:#17171c;--mute:#6b6b78;--card:#fff;--line:#e4e4ea;--acc:#2f5bea;--user:#2f5bea;--ok:#2e7d32;--err:#c62828;--code:#f0f0f4}
@media(prefers-color-scheme:dark){:root{--bg:#121216;--fg:#ececf1;--mute:#9a9aa8;--card:#1c1c22;--line:#2c2c35;--code:#25252d;--acc:#7c9cff;--user:#3a5be0}}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--fg);font:15px/1.6 -apple-system,"PingFang SC","Noto Sans CJK SC","Microsoft YaHei",sans-serif}
header{position:sticky;top:0;z-index:5;background:var(--bg);border-bottom:1px solid var(--line);padding:10px 16px}
h1{font-size:16px;margin:0 0 6px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.bar{display:flex;gap:6px;align-items:center;flex-wrap:wrap}
button,select,input{font:inherit;font-size:13px;border:1px solid var(--line);background:var(--card);color:var(--fg);border-radius:8px;padding:4px 10px}
button.pri{background:var(--acc);color:#fff;border-color:var(--acc)}
input[type=range]{flex:1;min-width:120px;padding:0}input[type=search]{flex:1;min-width:100px}
.meta{font-size:12px;color:var(--mute)}
main{max-width:820px;margin:0 auto;padding:12px 14px 80px}
.it{margin:10px 0;animation:in .25s ease}@keyframes in{from{opacity:0;transform:translateY(6px)}to{opacity:1}}
.user{display:flex;justify-content:flex-end}.user .b{background:var(--user);color:#fff;border-radius:16px 16px 4px 16px;padding:8px 12px;max-width:85%;white-space:pre-wrap;word-break:break-word}
.steer .b{opacity:.85}.steer .b:before{content:"插话 · ";font-size:12px;opacity:.8}
.ai .b{background:var(--card);border:1px solid var(--line);border-radius:4px 16px 16px 16px;padding:8px 14px;word-break:break-word}
details{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:6px 10px;font-size:13px}
summary{cursor:pointer;color:var(--mute)}summary b{color:var(--fg);font-weight:600}
.tool.err summary b{color:var(--err)}.tool summary:before{content:"⚙ "}.think summary:before{content:"💭 "}
pre{background:var(--code);border-radius:8px;padding:8px;overflow:auto;font:12px/1.5 ui-monospace,Menlo,Consolas,monospace;white-space:pre-wrap;word-break:break-word;margin:6px 0}
code{background:var(--code);border-radius:4px;padding:0 4px;font:13px ui-monospace,Menlo,Consolas,monospace}pre code{background:none;padding:0}
.stop{text-align:center;color:var(--mute);font-size:12px}
.time{font-size:11px;color:var(--mute);margin:2px 4px}.user .time{text-align:right}
mark{background:#ffe08a;color:#000}
.hide{display:none}
.caret:after{content:"▍";animation:blink 1s steps(1) infinite}@keyframes blink{50%{opacity:0}}
footer{text-align:center;font-size:12px;color:var(--mute);padding:20px}
a{color:var(--acc)}table{border-collapse:collapse}td,th{border:1px solid var(--line);padding:2px 6px}
</style></head><body>
<header><h1 id="title"></h1>
<div class="bar"><button id="play" class="pri">▶ 回放</button><select id="speed"><option value="0.5">0.5×</option><option value="1" selected>1×</option><option value="2">2×</option><option value="4">4×</option><option value="99">瞬间</option></select>
<input id="pos" type="range" min="0" value="0"><span id="cnt" class="meta"></span><button id="all">全部</button></div>
<div class="bar" style="margin-top:6px"><input id="q" type="search" placeholder="搜索这段对话"><label class="meta"><input id="showProc" type="checkbox" checked> 显示过程</label></div>
</header>
<main id="m"></main>
<footer>由 Hoshino Harness 导出 · 离线回放，不联网 · <span id="exp"></span></footer>
<script id="data" type="application/json">%%DATA%%</script>
<script>
(function(){
var D=JSON.parse(document.getElementById('data').textContent),I=D.items,m=document.getElementById('m');
document.getElementById('title').textContent=D.title;document.getElementById('exp').textContent=new Date(D.exportedAt).toLocaleString();
function esc(s){return s.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;')}
function inline(s){return s.replace(/`([^`]+)`/g,'<code>$1</code>').replace(/\*\*([^*]+)\*\*/g,'<b>$1</b>').replace(/\[([^\]]+)\]\((https?:[^)\s]+)\)/g,'<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>')}
function md(src){var out=[],lines=src.split('\n'),i=0,list=null;function cl(){if(list){out.push('</'+list+'>');list=null}}
 while(i<lines.length){var l=lines[i];
  if(/^```/.test(l)){cl();var buf=[];i++;while(i<lines.length&&!/^```/.test(lines[i]))buf.push(lines[i++]);i++;out.push('<pre><code>'+esc(buf.join('\n'))+'</code></pre>');continue}
  var h=/^(#{1,4})\s+(.*)/.exec(l);if(h){cl();out.push('<h'+(h[1].length+2)+'>'+inline(esc(h[2]))+'</h'+(h[1].length+2)+'>');i++;continue}
  var u=/^\s*[-*]\s+(.*)/.exec(l),o=/^\s*\d+[.)]\s+(.*)/.exec(l);
  if(u||o){var t=u?'ul':'ol';if(list!==t){cl();out.push('<'+t+'>');list=t}out.push('<li>'+inline(esc((u||o)[1]))+'</li>');i++;continue}
  if(/^>\s?/.test(l)){cl();out.push('<blockquote class="meta">'+inline(esc(l.replace(/^>\s?/,'')))+'</blockquote>');i++;continue}
  if(!l.trim()){cl();i++;continue}
  cl();var p=[l];i++;while(i<lines.length&&lines[i].trim()&&!/^(```|#{1,4}\s|\s*[-*]\s|\s*\d+[.)]\s|>)/.test(lines[i]))p.push(lines[i++]);out.push('<p>'+inline(esc(p.join('\n'))).replace(/\n/g,'<br>')+'</p>')}
 cl();return out.join('')}
function tm(at){return at?new Date(at).toLocaleTimeString([], {hour:'2-digit',minute:'2-digit'}):''}
function node(e){var d=document.createElement('div');d.className='it '+e.k+(e.err?' err':'');
 if(e.k==='user'||e.k==='steer'){d.className+=' user';d.innerHTML='<div class="b"></div>';d.firstChild.textContent=e.t;d.insertAdjacentHTML('beforeend','')}
 else if(e.k==='ai'){d.innerHTML='<div class="b">'+md(e.t)+'</div>'}
 else if(e.k==='think'){d.innerHTML='<details><summary><b>思考</b> · '+e.t.length+' 字</summary><pre></pre></details>';d.querySelector('pre').textContent=e.t}
 else if(e.k==='tool'){d.innerHTML='<details><summary><b></b> <span class="meta"></span></summary><div class="meta">参数</div><pre class="a"></pre><div class="meta">结果</div><pre class="r"></pre></details>';
  d.querySelector('summary b').textContent=e.n;d.querySelector('summary span').textContent=(e.err?'失败 · ':'')+(e.d.split('\n').slice(0,3).join(' ').slice(0,80));
  d.querySelector('.a').textContent=e.d;d.querySelector('.r').textContent=e.t||'（无输出）'}
 else if(e.k==='stop'){d.textContent='—— '+e.t+' ——'}
 if(e.k!=='stop'&&e.at){var t=document.createElement('div');t.className='time';t.textContent=tm(e.at);if(e.k==='user'||e.k==='steer'){d.style.flexDirection='column';d.style.alignItems='flex-end'}d.appendChild(t)}
 d.dataset.proc=(e.k==='tool'||e.k==='think')?'1':'';return d}
var nodes=I.map(node),shown=0,timer=null,pos=document.getElementById('pos'),cnt=document.getElementById('cnt'),play=document.getElementById('play'),speed=document.getElementById('speed'),showProc=document.getElementById('showProc');
pos.max=I.length;
function render(n){shown=Math.max(0,Math.min(n,I.length));while(m.childNodes.length>shown)m.removeChild(m.lastChild);for(var i=m.childNodes.length;i<shown;i++)m.appendChild(nodes[i]);pos.value=shown;cnt.textContent=shown+' / '+I.length;applyProc()}
function applyProc(){nodes.forEach(function(n){n.classList.toggle('hide',!showProc.checked&&n.dataset.proc==='1')})}
function typeIn(n,done){var b=n.querySelector('.b');if(!b||speed.value==='99'){done();return}var html=b.innerHTML,txt=b.textContent,k=0,step=Math.max(2,Math.round(4*speed.value));b.textContent='';b.classList.add('caret');
 (function tick(){k+=step;if(k>=txt.length||!timer){b.classList.remove('caret');b.innerHTML=html;done();return}b.textContent=txt.slice(0,k);window.scrollTo(0,document.body.scrollHeight);setTimeout(tick,16)})()}
function next(){if(shown>=I.length){stop();return}render(shown+1);var n=nodes[shown-1];window.scrollTo(0,document.body.scrollHeight);
 var k=I[shown-1].k,skip=!showProc.checked&&(k==='tool'||k==='think');
 if(k==='ai')typeIn(n,function(){if(timer)timer=setTimeout(next,500/speed.value)});else timer=setTimeout(next,skip?0:(speed.value==='99'?0:(k==='user'?900:500)/speed.value))}
function start(){if(shown>=I.length)render(0);play.textContent='❚❚ 暂停';timer=1;next()}
function stop(){if(timer&&timer!==1)clearTimeout(timer);timer=null;play.textContent=shown>=I.length?'↺ 重播':'▶ 继续'}
play.onclick=function(){timer?stop():start()};
pos.oninput=function(){stop();render(+pos.value)};
document.getElementById('all').onclick=function(){stop();render(I.length)};
showProc.onchange=applyProc;
document.getElementById('q').oninput=function(){var q=this.value.trim().toLowerCase();stop();render(I.length);
 nodes.forEach(function(n,i){var hit=!q||(I[i].t+' '+I[i].n+' '+I[i].d).toLowerCase().indexOf(q)>=0;n.classList.toggle('hide',!hit||(!showProc.checked&&n.dataset.proc==='1'));if(q&&hit&&n.tagName)n.querySelectorAll('details').forEach(function(x){x.open=true})})};
render(location.hash==='#play'?0:I.length);if(location.hash==='#play')start();
})();
</script></body></html>
"""
}
