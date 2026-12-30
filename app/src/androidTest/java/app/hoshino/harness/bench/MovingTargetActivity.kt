package app.hoshino.harness.bench

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/** Test APK only. Render-commit proxy, never a physical display timestamp.
 * No broadcast, polling API, agent-side test hooks or remote logging. */
class MovingTargetActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        val target = Button(this).apply { text = "目标" }
        val size = (48 * resources.displayMetrics.density).toInt()
        val seed = if (intent.getBooleanExtra("fixed", false)) 284 else java.security.SecureRandom().nextInt()
        val random = Random(seed)
        val frames = JSONArray()
        val samples = JSONArray()
        var misses = 0
        var early = 0
        var start = 0L
        var presented = 0L
        var generation = 0
        var ended = false
        var previous: Pair<Int, Int>? = null
        val clock = SystemClock::elapsedRealtimeNanos
        fun finishRound() {
            if (ended || isDestroyed) return
            ended = true
            val report = JSONObject().put("source","frame_commit_proxy").put("seed", seed).put("frames", frames)
                .put("window_ms",60_000).put("hit",samples.length()).put("miss",misses)
                .put("early",early).put("unfinished", if (presented > 0L && presented - start < 60_000_000_000L) 1 else 0).put("reaction_ns",samples)
            val file = java.io.File(filesDir,"moving-${clock()}.json")
            file.writeText(report.toString())
            root.removeAllViews()
            root.addView(TextView(this).apply { text = "60 秒结束 · 命中 ${samples.length()} · 误点 $misses · 提前 $early" })
        }
        fun move() {
            if (ended || root.width < size*4 || root.height < size*4) return
            presented = 0L
            val n = ++generation
            val old = previous
            var next: Pair<Int,Int>
            do {
                next = random.nextInt(size,root.width-2*size+1) to random.nextInt(size,root.height-2*size+1)
            } while (old != null && abs(next.first-old.first)<size && abs(next.second-old.second)<size)
            previous = next
            target.layoutParams = FrameLayout.LayoutParams(size,size).apply { leftMargin=next.first; topMargin=next.second }
            root.viewTreeObserver.registerFrameCommitCallback {
                if (generation == n && !ended) {
                    presented = clock()
                    frames.put(JSONObject().put("generation", n).put("commit_ns", presented))
                    if (start == 0L) {
                        start = presented
                        root.postDelayed({ finishRound() },60_000)
                    }
                }
            }
            root.invalidate()
        }
        root.setOnClickListener { if (!ended && start > 0L) misses++ }
        target.setOnClickListener {
            val t = clock()
            when {
                ended -> Unit
                presented == 0L -> early++
                t-start >= 60_000_000_000L -> finishRound()
                else -> {
                    frames.getJSONObject(frames.length()-1).put("accepted_ns", t)
                    samples.put(t-presented)
                    move()
                }
            }
        }
        root.addView(target,FrameLayout.LayoutParams(size,size))
        setContentView(root)
        root.post { move() }
    }
}
