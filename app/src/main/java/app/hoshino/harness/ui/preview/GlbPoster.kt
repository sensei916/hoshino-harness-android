package app.hoshino.harness.ui.preview

import android.graphics.Bitmap
import android.graphics.Canvas
import kotlin.math.*

/** Depth-tested CPU reference with the same normal, AO and edge channels as the ES renderer. */
internal fun glbPoster(mesh: GlbMesh, yaw: Float, pitch: Float, zoom: Float, side: Int = 480,
    mode: SurfaceMode = SurfaceMode.Shaded, ao: FloatArray?=null, check: ()->Unit={}): Bitmap {
    require(side in 96..1024)
    if(mode==SurfaceMode.Sheet) {
        val output=Bitmap.createBitmap(side,side,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(output)
        val angles=listOf(0f to 0f, -1.5707963f to 0f,0f to 1.5707963f,.60f to -.42f)
        for((i,a) in angles.withIndex()) {
            check()
            val panel=glbPoster(mesh,a.first,a.second,1f,(side/2).coerceAtLeast(96),check=check)
            val x=i%2*side/2;val y=i/2*side/2
            canvas.drawBitmap(panel,null,android.graphics.Rect(x,y,x+side/2,y+side/2),null)
            panel.recycle()
        }
        return output
    }
    val occ=if(mode==SurfaceMode.VertexAO) ao ?: VertexOcclusion.estimate(mesh,check) else null
    val pixels=IntArray(side*side)
    val depth=FloatArray(pixels.size) { -Float.MAX_VALUE }
    val sy=sin(yaw); val cy=cos(yaw); val sx=sin(pitch); val cx=cos(pitch)
    val scale=side*.44f*zoom
    val v=mesh.vertices
    val px=FloatArray(3); val py=FloatArray(3); val pz=FloatArray(3)
    val colors=FloatArray(9)
    for(base in v.indices step 27) {
        if(base%13824==0) check()
        for(j in 0..2) {
            val i=base+j*9
            val z=v[i+2]*cy-v[i]*sy
            px[j]=side*.5f+scale*(cy*v[i]+sy*v[i+2])
            py[j]=side*.5f-scale*(cx*v[i+1]-sx*z)
            pz[j]=sx*v[i+1]+cx*z
            val nx=cy*v[i+3]+sy*v[i+5]
            val zn=cy*v[i+5]-sy*v[i+3]
            val ny=cx*v[i+4]-sx*zn; val nz=cx*zn+sx*v[i+4]
            val light=.36f+.76f*max(0f,-.39f*nx+.68f*ny+.62f*nz)
            val rim=.21f*(1f-abs(nz)).pow(2)
            val spec=.50f*max(0f,-.23f*nx+.36f*ny+.904f*nz).pow(27)
            for(c in 0..2) {
                val channel=when {
                    occ!=null -> occ[i/9]
                    mode==SurfaceMode.Normals -> .5f+.5f*when(c){0->nx;1->ny;else->nz}
                    else -> v[i+c+6]*light+rim+spec
                }
                colors[3*j+c]=channel.coerceIn(0f,1f)*255f
            }
        }
        val det=(py[1]-py[2])*(px[0]-px[2])+(px[2]-px[1])*(py[0]-py[2])
        if(abs(det)<1e-6f) continue
        val x0=max(0,px.min().toInt());val x1=min(side-1,px.max().toInt())
        val y0=max(0,py.min().toInt());val y1=min(side-1,py.max().toInt())
        fun edge(j:Int,k:Int)=.78f*hypot(px[j]-px[k],py[j]-py[k])/abs(det)
        val ea=edge(1,2); val eb=edge(0,2); val ec=edge(0,1)
        for(y in y0..y1) for(x in x0..x1) {
            val dx=x+.5f-px[2]; val dy=y+.5f-py[2]
            val a=((py[1]-py[2])*dx+(px[2]-px[1])*dy)/det
            val b=((py[2]-py[0])*dx+(px[0]-px[2])*dy)/det
            val c=1-a-b
            if(a<0f||b<0f||c<0f)continue
            val h=a*pz[0]+b*pz[1]+c*pz[2]
            val i=y*side+x
            if(h<=depth[i]) continue
            depth[i]=h
            if(mode==SurfaceMode.Wireframe) pixels[i]=if(a<ea || b<eb || c<ec) 0xFF78E1C3.toInt() else 0xFF102132.toInt()
            else {
                var color=0xff000000.toInt()
                for (j in 0..2) {
                    val k=a*colors[j]+b*colors[3+j]+c*colors[6+j]
                    color=color or (k.roundToInt().coerceIn(0,255) shl (16-j*8))
                }
                pixels[i]=color
            }
        }
    }
    return Bitmap.createBitmap(pixels,side,side,Bitmap.Config.ARGB_8888)
}
