package app.hoshino.harness.ui.preview

import kotlin.math.*

internal enum class SurfaceMode(val label: String) {
    Shaded("着色"), Wireframe("线框"), Normals("法线"), VertexAO("顶点 AO"), Sheet("四视图")
}

/** Inverse-transpose for a glTF node. Translations have no effect on normals. */
internal fun normalMatrix(m: FloatArray): FloatArray? {
    val cross=FloatArray(9)
    for(i in 0..2) {
        val j=(i+1)%3*4; val k=(i+2)%3*4
        for(c in 0..2) {
            val a=(c+1)%3; val b=(c+2)%3
            cross[3*i+c]=m[j+a]*m[k+b]-m[j+b]*m[k+a]
        }
    }
    val det=m[0]*cross[0]+m[1]*cross[1]+m[2]*cross[2]
    if(!det.isFinite() || abs(det)<1e-15f) return null
    if(det<0) for(i in cross.indices) cross[i]*=-1f
    return cross
}
internal fun writeNormal(matrix: FloatArray, v: FloatArray, i: Int, x: Float, y: Float, z: Float) {
    var len=0f
    for(c in 0..2) {
        val n=matrix[c]*x+matrix[c+3]*y+matrix[c+6]*z
        len+=n*n
        v[i+c]=n
    }
    if(len<1e-20f||!len.isFinite()) { for(c in 0..2) v[i+c]=0f; return }
    val inv=1f/sqrt(len)
    for(c in 0..2) v[i+c]*=inv
}

/**
 * Occlusion in object space. Splat small triangle lattices into a cropped voxel grid, then
 * integrate the occupied solid angle above each normal. A near voxel weighs more than a distant
 * one. The grid and sample budget are bounded even for the largest accepted GLB.
 */
internal object VertexOcclusion {
    private const val width=56
    private const val plane=width*width
    private const val half=23f
    private fun index(x: Float,y: Float,z: Float): Int =
        (x*half+28f).toInt() + width*(y*half+28f).toInt() + plane*(z*half+28f).toInt()
    fun estimate(model: GlbMesh, check: ()->Unit={}): FloatArray {
        val v=model.vertices
        val occupied=BooleanArray(width*plane)
        var extra=2_000_000
        for(base in v.indices step 27) {
            if(base%27648==0) check()
            val x=v[base];val y=v[base+1];val z=v[base+2]
            val ax=v[base+9]-x;val ay=v[base+10]-y;val az=v[base+11]-z
            val bx=v[base+18]-x;val by=v[base+19]-y;val bz=v[base+20]-z
            for(k in 0..2) {
                val i=base+9*k
                occupied[index(v[i],v[i+1],v[i+2])]=true
            }
            val n=ceil(half*1.45f*sqrt(max(ax*ax+ay*ay+az*az,bx*bx+by*by+bz*bz))).toInt()
            if(n<2 || extra<=0) continue
            for(i in 0..n) {
                val a=i.toFloat()/n
                for(j in 0..(n-i)) {
                    val b=j.toFloat()/n
                    occupied[index(x+ax*a+bx*b,y+ay*a+by*b,z+az*a+bz*b)]=true
                    extra--
                }
            }
        }
        val directions=ArrayList<FloatArray>()
        for(dz in -1..1) for(dy in -1..1) for(dx in -1..1) {
            val distance=sqrt((dx*dx+dy*dy+dz*dz).toFloat())
            if(distance==0f) continue
            directions+=floatArrayOf(dx/distance,dy/distance,dz/distance,(dx+width*dy+plane*dz).toFloat(),1/distance)
        }
        val result=FloatArray(v.size/9)
        for(i in result.indices) {
            if(i%4096==0) check()
            val base=i*9
            val pos=index(v[base],v[base+1],v[base+2])
            val x=v[base+3];val y=v[base+4];val z=v[base+5]
            var sum=0f; var occ=0f
            for(ray in directions) {
                val weight=x*ray[0]+y*ray[1]+z*ray[2]
                if(weight<.16f) continue
                sum+=weight
                val delta=ray[3].toInt()
                val factor=when {
                    occupied[pos+2*delta] -> .91f
                    occupied[pos+3*delta] -> .68f
                    occupied[pos+4*delta] -> .46f
                    else -> 0f
                }
                occ+=weight*factor*ray[4]
            }
            result[i]=(1f-1.8f*occ/sum.coerceAtLeast(.001f)).coerceIn(.1f,1f)
        }
        return result
    }
}
