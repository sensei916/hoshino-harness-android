package app.hoshino.harness.ui.preview

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Validated, self-contained GLB 2.0 triangle primitives. Coordinates and normals are in world space. */
internal class GlbMesh(val vertices: FloatArray) {
    val triangles = vertices.size / 27
    val center = FloatArray(3)
    var radius = 0f
        private set
    init {
        require(triangles > 0)
        val lo = FloatArray(3) { Float.POSITIVE_INFINITY }
        val hi = FloatArray(3) { Float.NEGATIVE_INFINITY }
        for (i in vertices.indices step 9) for (j in 0..2) {
            val value = vertices[i+j]
            require(value.isFinite() && abs(value) <= 1e12f)
            lo[j] = min(lo[j], value)
            hi[j] = max(hi[j], value)
        }
        for (i in 0..2) center[i] = (lo[i]+hi[i])*.5f
        for (i in vertices.indices step 9) {
            var r = 0f
            for (j in 0..2) {
                val d = vertices[i+j]-center[j]
                r += d*d
            }
            radius = max(radius, sqrt(r))
        }
        require(radius > 1e-10f)
        for (i in vertices.indices step 9) for (j in 0..2) vertices[i+j] = (vertices[i+j]-center[j])/radius
    }
}

internal class GlbLoader(private val bytes: ByteArray) {
    private val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val json: JSONObject
    private val base: Int
    private val binSize: Int
    private val parts = mutableListOf<FloatArray>()
    private var count = 0
    init {
        require(bytes.size in 36..(48*1024*1024) && buf.getInt(0)==0x46546c67 && buf.getInt(4)==2 && buf.getInt(8)==bytes.size)
        val size = buf.getInt(12)
        require(size in 2..min(8*1024*1024, bytes.size-28) && buf.getInt(16)==0x4e4f534a)
        json = JSONObject(String(bytes,20,size,Charsets.UTF_8))
        require(json.getJSONObject("asset").getString("version")=="2.0")
        require(json.getJSONArray("buffers").length()==1 && !json.getJSONArray("buffers").getJSONObject(0).has("uri"))
        base = size+28
        binSize = buf.getInt(base-8)
        require(buf.getInt(base-4)==0x004e4942 && binSize in 1..(bytes.size-base))
        require(json.getJSONArray("buffers").getJSONObject(0).getInt("byteLength") in 1..binSize)
    }
    private inner class Accessor(index: Int) {
        private val item = json.getJSONArray("accessors").getJSONObject(index)
        private val view = json.getJSONArray("bufferViews").getJSONObject(item.getInt("bufferView"))
        val length = item.getInt("count")
        val type = item.getInt("componentType")
        val dims = when (item.getString("type")) { "VEC4" -> 4; "VEC3" -> 3; "SCALAR" -> 1; else -> error("不支持该属性") }
        private val width = when (type) { 5121 -> 1; 5123 -> 2; 5125,5126 -> 4; else -> error("无效分量") }
        private val stride = view.optInt("byteStride", dims*width)
        private val offset = view.optInt("byteOffset",0)
        private val extra = item.optInt("byteOffset",0)
        private val start = base+offset+extra
        init {
            require(!item.has("sparse") && view.optInt("buffer",0)==0 && length in 1..900000)
            val limit = view.getInt("byteLength")
            require(offset>=0 && extra>=0 && limit>0 && offset.toLong()+limit<=binSize)
            require(stride in dims*width..252 && extra.toLong()+(length-1L)*stride+dims*width<=limit)
        }
        private fun address(i: Int, j: Int): Int {
            require(i in 0 until length && j in 0 until dims)
            return start+i*stride+j*width
        }
        fun int(i: Int, j: Int = 0): Int {
            val at = address(i,j)
            return when (type) {
                5121 -> buf.get(at).toInt() and 255
                5123 -> buf.getShort(at).toInt() and 65535
                5125 -> buf.getInt(at)
                else -> error("无效的索引类型")
            }
        }
        fun f(i: Int, j: Int) = when (type) {
            5126 -> buf.getFloat(address(i,j)).also { require(it.isFinite()) }
            5121 -> int(i,j)/255f
            5123 -> int(i,j)/65535f
            else -> error("无效数值")
        }
    }
    private fun JSONArray?.f(i: Int, otherwise: Float = 0f) = this?.getDouble(i)?.toFloat() ?: otherwise
    private fun identity() = FloatArray(16) { if (it%5==0) 1f else 0f }
    private fun multiply(a: FloatArray, b: FloatArray) = FloatArray(16) { index ->
        val col = index/4; val row = index%4
        a[row]*b[4*col]+a[row+4]*b[4*col+1]+a[row+8]*b[4*col+2]+a[row+12]*b[4*col+3]
    }
    private fun transform(n: JSONObject): FloatArray {
        n.optJSONArray("matrix")?.let { m -> return FloatArray(16) { m.f(it) } }
        val q=n.optJSONArray("rotation")
        val x=q.f(0);val y=q.f(1);val z=q.f(2);val w=q.f(3,1f)
        val m=floatArrayOf(
            1-2*(y*y+z*z),2*(x*y+w*z),2*(x*z-w*y),0f,
            2*(x*y-w*z),1-2*(x*x+z*z),2*(y*z+w*x),0f,
            2*(x*z+w*y),2*(y*z-w*x),1-2*(x*x+y*y),0f,
            0f,0f,0f,1f)
        val scale=n.optJSONArray("scale")
        for (j in 0..2) {
            m[12+j]=n.optJSONArray("translation").f(j)
            for (k in 0..2) m[j*4+k]*=scale.f(j,1f)
        }
        return m
    }
    private fun add(p: JSONObject, matrix: FloatArray) {
        require(p.optInt("mode",4)==4 && !p.has("targets"))
        val attr=p.getJSONObject("attributes")
        val pos=Accessor(attr.getInt("POSITION"))
        require(pos.type==5126 && pos.dims==3)
        val indices=if (p.has("indices")) Accessor(p.getInt("indices")) else null
        require(indices==null || indices.dims==1)
        val normals=if(attr.has("NORMAL")) Accessor(attr.getInt("NORMAL")).takeIf {
            it.dims==3 && it.type==5126 && it.length==pos.length
        } else null
        val matrixN=if(normals!=null) normalMatrix(matrix) else null
        val color=if (attr.has("COLOR_0")) Accessor(attr.getInt("COLOR_0")) else null
        require(color==null || color.dims>=3)
        val mat=json.optJSONArray("materials")?.optJSONObject(p.optInt("material",-1))
            ?.optJSONObject("pbrMetallicRoughness")?.optJSONArray("baseColorFactor")
        val n=indices?.length ?: pos.length
        count+=n
        require(n%3==0 && count<=600000) { "预览支持最多 20 万个三角面" }
        val v=FloatArray(n*9)
        val baseColor=FloatArray(3) { j -> mat.f(j, if (color==null) (0.37f+j*.21f) else 1f) }
        for (i in 0 until n) {
            val id=indices?.int(i) ?: i
            if(normals!=null && matrixN!=null)
                writeNormal(matrixN,v,i*9+3,normals.f(id,0),normals.f(id,1),normals.f(id,2))
            val x=pos.f(id,0);val y=pos.f(id,1);val z=pos.f(id,2)
            for (j in 0..2) {
                v[i*9+j]=matrix[j]*x+matrix[j+4]*y+matrix[j+8]*z+matrix[j+12]
                v[i*9+6+j]=(baseColor[j]*(color?.f(id,j) ?: 1f)).coerceIn(0f,1f)
            }
        }
        for (k in v.indices step 27) {
            val ax=v[k+9]-v[k];val ay=v[k+10]-v[k+1];val az=v[k+11]-v[k+2]
            val bx=v[k+18]-v[k];val by=v[k+19]-v[k+1];val bz=v[k+20]-v[k+2]
            val nx=ay*bz-az*by;val ny=az*bx-ax*bz;val nz=ax*by-ay*bx
            val norm=sqrt(nx*nx+ny*ny+nz*nz).coerceAtLeast(1e-16f)
            require(norm.isFinite())
            for (j in 0..2) {
                val a=k+9*j
                if (v[a+3]==0f && v[a+4]==0f && v[a+5]==0f) {
                    v[a+3]=nx/norm;v[a+4]=ny/norm;v[a+5]=nz/norm
                }
            }
        }
        parts.add(v)
    }
    fun parse(): GlbMesh {
        val nodes=json.getJSONArray("nodes")
        val roots=json.getJSONArray("scenes").getJSONObject(json.optInt("scene",0)).getJSONArray("nodes")
        val seen=mutableSetOf<Int>()
        fun visit(index: Int, parent: FloatArray, depth: Int) {
            require(depth<=48 && seen.add(index) && seen.size<=4096)
            val n=nodes.getJSONObject(index)
            val m=multiply(parent,transform(n))
            if (n.has("mesh")) {
                val arr=json.getJSONArray("meshes").getJSONObject(n.getInt("mesh")).getJSONArray("primitives")
                for (i in 0 until arr.length()) add(arr.getJSONObject(i),m)
            }
            n.optJSONArray("children")?.let { a -> for (i in 0 until a.length()) visit(a.getInt(i),m,depth+1) }
        }
        for (i in 0 until roots.length()) visit(roots.getInt(i),identity(),0)
        val flattened=if (parts.size==1) parts.single() else FloatArray(count*9).also {
            var off=0
            for (part in parts) { part.copyInto(it,off);off+=part.size }
        }
        return GlbMesh(flattened)
    }
}
