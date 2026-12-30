package app.hoshino.harness.phone

import java.nio.ByteBuffer
import kotlin.math.*

/** Coarse directional edges, not a screenshot. Searches only inside the current virtual display. */
internal class EdgeField(val width: Int, val height: Int, pixels: IntArray) {
    init { require(width in 2..1024 && height in 2..1024 && width*height == pixels.size) }
    private val lum = IntArray(pixels.size) { i ->
        val c = pixels[i]
        ((c ushr 16 and 255)*77 + (c ushr 8 and 255)*150 + (c and 255)*29) ushr 8
    }

    class Template(val w: Int, val h: Int, val x: Int, val y: Int, val mask: ByteArray) {
        init {
            require(w in 12..220 && h in 12..220 && x in 0..1024 && y in 0..1024)
            require(mask.size == SIZE*SIZE && mask.all { it in 0..8 } && mask.count { it > 0 } >= 16)
        }
        fun encode(): ByteArray = ByteBuffer.allocate(16+mask.size).putInt(w).putInt(h).putInt(x).putInt(y).put(mask).array()
    }

    data class Match(val rect: PxRect, val confidence: Double)

    // Point samples are taken just inside each cell. The sign of a gradient matters.
    private fun direction(x: Int, y: Int, r: Int): Byte {
        val here = y*width+x
        if (x < r || x+r >= width || y < r || y+r >= height) return 0
        val dx = lum[here+r] - lum[here-r]
        val dy = lum[here+width*r] - lum[here-width*r]
        val a = abs(dx)
        val b = abs(dy)
        return when {
            a+b < 32 -> 0
            a > 2*b -> if (dx > 0) 1 else 5
            b > 2*a -> if (dy > 0) 3 else 7
            dx > 0 -> if (dy > 0) 2 else 8
            else -> if (dy > 0) 4 else 6
        }
    }

    fun learn(rect: PxRect): Template? {
        val (x,y,w,h) = rect
        if (x < 0 || y < 0 || w !in 12..220 || h !in 12..220 || x+w > width || y+h > height) return null
        val r = radius(w,h)
        val mask = ByteArray(SIZE*SIZE) { i ->
            direction(x+offset(i%SIZE,w),y+offset(i/SIZE,h),r)
        }
        if (mask.count { it > 0 } < 16 || mask.filter { it > 0 }.distinct().size < 2) return null
        return Template(w,h,x,y,mask)
    }

    /** Coarse candidates must pass a full oriented-edge check and beat all disjoint runners up. */
    fun search(template: Template, scope: PxRect = PxRect(0,0,width,height)): Match? {
        val w = template.w
        val h = template.h
        val originX = scope.x.coerceAtLeast(0)
        val originY = scope.y.coerceAtLeast(0)
        val maxX = min(width,scope.x+scope.w)-w
        val maxY = min(height,scope.y+scope.h)-h
        if (maxX < originX || maxY < originY) return null
        val xs = IntArray(SIZE) { offset(it,w) }
        val ys = IntArray(SIZE) { offset(it,h) }
        val positives = template.mask.indices.filter { template.mask[it] > 0 }.toIntArray()
        val focus = IntArray(12) { positives[it*positives.size/12] }
        val r = radius(w,h)
        val step = (min(w,h)/24).coerceIn(1,4)
        var best = 0.0
        var next = 0.0
        var bx = -1
        var by = -1
        fun scan(x:Int,y:Int,coarse:Boolean) {
            if (x !in originX..maxX || y !in originY..maxY) return
            if (coarse) {
                var hits = 0
                for (j in focus) {
                    val angle = direction(x+xs[j%SIZE],y+ys[j/SIZE],r)
                    if (angle != 0.toByte() && similar(template.mask[j],angle)) hits++
                }
                if (hits < 6) return
            }
            var miss = 0
            var falseEdge = 0
            var weak = 0
            for (j in template.mask.indices) {
                val v = template.mask[j]
                val u = direction(x+xs[j%SIZE],y+ys[j/SIZE],r)
                if (u == v) continue
                if (v == 0.toByte()) falseEdge++
                else if (u > 0 && similar(u,v)) weak++ else miss++
                if (miss*3 > positives.size || falseEdge > positives.size) return
            }
            val score = 1.0 - (miss + .3*weak + .55*falseEdge)/positives.size
            val far = bx >= 0 && (abs(x-bx) > w/2 || abs(y-by) > h/2)
            if (score > best) {
                if (far) next = max(next,best)
                best=score; bx=x; by=y
            } else if (far && score > next) next=score
        }
        scan(template.x,template.y,false)
        for (y in originY..maxY step step) for (x in originX..maxX step step) scan(x,y,true)
        if (step > 1 && best > .59) {
            val x0=bx
            val y0=by
            for (ty in y0-step..y0+step) for (tx in x0-step..x0+step) scan(tx,ty,false)
        }
        if (best < .83 || best-next < .105) return null
        return Match(PxRect(bx,by,w,h),best)
    }

    companion object {
        private const val SIZE = 14
        private fun offset(i:Int,len:Int) = ((i*2+1)*len)/(SIZE*2)
        private fun radius(w:Int,h:Int) = (min(w,h)/20).coerceIn(1,5)
        private fun similar(a:Byte,b:Byte) = abs(a-b).let { it <= 1 || it == 7 }
        fun decode(bytes:ByteArray):Template? = runCatching {
            require(bytes.size == 16+SIZE*SIZE)
            val b=ByteBuffer.wrap(bytes)
            Template(b.int,b.int,b.int,b.int,ByteArray(SIZE*SIZE).also { b.get(it) })
        }.getOrNull()
    }
}
