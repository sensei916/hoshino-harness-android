package app.hoshino.harness.ui.preview

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.system.measureNanoTime

fun main(args:Array<String>) {
    val bytes=File(args[0]).readBytes()
    val dir=File(args[1]).also { it.mkdirs() }
    lateinit var mesh:GlbMesh
    val glbNs=measureNanoTime { mesh=GlbLoader(bytes).parse() }
    lateinit var occ:FloatArray
    val aoNs=measureNanoTime { occ=VertexOcclusion.estimate(mesh) }
    require(occ.size==mesh.triangles*3 && occ.all { it in .1f..1f })
    fun encode(values: FloatArray,name:String) {
        val result=ByteBuffer.allocate(4*values.size).order(ByteOrder.LITTLE_ENDIAN)
        result.asFloatBuffer().put(values)
        File(dir,name).writeBytes(result.array())
    }
    encode(mesh.vertices,"vertices.f32")
    encode(occ,"ao.f32")
    val fields=mapOf("triangles" to mesh.triangles,"readMs" to glbNs/1e6,"aoMs" to aoNs/1e6,
        "occlusionMin" to occ.min(),"occlusionMax" to occ.max())
    val result=org.json.JSONObject(fields).toString()
    File(dir,"loader.json").writeText(result)
    println(result)
}
