package app.hoshino.harness.phone

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Only a crop selector. Never proof of an actionable target or of a successful input. */
internal class VisualDelta private constructor(
    private val width: Int, private val height: Int, private val tiles: IntArray
) {
    companion object {
        private const val COLS = 32
        private const val ROWS = 18
        fun sample(w: Int, h: Int, pixel: (Int,Int) -> Int): VisualDelta {
            require(w > 0 && h > 0)
            val tiles = IntArray(COLS*ROWS)
            for (i in tiles.indices) {
                var hash = 1
                for (dy in 0..7) for (dx in 0..7) {
                    val x = ((i%COLS*16+2*dx+1)*w)/(COLS*16)
                    val y = ((i/COLS*16+2*dy+1)*h)/(ROWS*16)
                    hash = 31*hash + pixel(x,y)
                }
                tiles[i] = hash
            }
            return VisualDelta(w,h,tiles)
        }
    }
    fun sameAs(previous: VisualDelta?): Boolean =
        previous != null && width == previous.width && height == previous.height && tiles.contentEquals(previous.tiles)

    fun dirty(previous: VisualDelta?, pad: Int = 0): PxRect? {
        if (previous == null || width != previous.width || height != previous.height) return null
        var x0 = COLS; var y0 = ROWS; var x1 = 0; var y1 = 0
        for (i in tiles.indices) if (tiles[i] != previous.tiles[i]) {
            x0 = min(x0,i%COLS); x1 = max(x1,i%COLS+1)
            y0 = min(y0,i/COLS); y1 = max(y1,i/COLS+1)
        }
        if (x1 <= x0 || y1 <= y0) return null
        val left = max(0,x0*width/COLS-pad)
        val top = max(0,y0*height/ROWS-pad)
        val right = min(width,(x1*width+COLS-1)/COLS+pad)
        val bottom = min(height,(y1*height+ROWS-1)/ROWS+pad)
        return PxRect(left,top,right-left,bottom-top)
    }

    fun crop(previous: VisualDelta?, elements: List<UiElement>): PxRect? {
        val rect = dirty(previous) ?: return null
        var left = rect.x
        var top = rect.y
        var right = rect.x + rect.w
        var bottom = rect.y + rect.h
        val node = elements.singleOrNull { it.enabled && it.interactive && !it.ocr &&
            it.px in left until right && it.py in top until bottom } ?: return null
        if (node.name.isBlank() || node.bounds.size != 4 || node.password) return null
        left = min(left,node.bounds[0]*width/999)
        top = min(top,node.bounds[1]*height/999)
        right = max(right,node.bounds[2]*width/999)
        bottom = max(bottom,node.bounds[3]*height/999)
        val dx = ceil((right-left)*0.12).toInt()
        val dy = ceil((bottom-top)*0.12).toInt()
        left = max(0,left-dx); top = max(0,top-dy)
        right = min(width,right+dx); bottom = min(height,bottom+dy)
        if ((right-left).toLong()*(bottom-top) > 0.35*width*height) return null
        return PxRect(left,top,right-left,bottom-top)
    }
}
