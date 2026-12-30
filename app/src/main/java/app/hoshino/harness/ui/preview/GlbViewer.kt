package app.hoshino.harness.ui.preview

import android.app.ActivityManager
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.LinearProgressIndicator
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.workbench.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

internal data class Orientation(val yaw: Float = .58f, val pitch: Float = -.34f, val zoom: Float = 1f)

private class GlRenderer(model: GlbMesh, private val failure: () -> Unit) : GLSurfaceView.Renderer {
    private val vertices = ByteBuffer.allocateDirect(model.vertices.size*4).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(model.vertices);position(0) }
    private val count = model.triangles*3
    @Volatile var angle = Orientation()
    @Volatile var mode = SurfaceMode.Shaded
    @Volatile var accessibility: java.nio.FloatBuffer?=null
    private val group=65535 // GLES 2.0 only guarantees unsigned short indices.
    private val edges by lazy {
        ByteBuffer.allocateDirect(group*4).order(ByteOrder.nativeOrder()).asShortBuffer().apply {
            for(i in 0 until group step 3) {
                put(i.toShort()); put((i+1).toShort())
                put((i+1).toShort()); put((i+2).toShort())
                put((i+2).toShort()); put(i.toShort())
            }
            position(0)
        }
    }
    private var pass=-1
    private var program = 0
    private var orientation = -1
    private var aspect = -1
    private var ratio = 1f
    private val vertex = """
        attribute vec3 coord;
        attribute vec3 norm;
        attribute vec3 tint;
        attribute float occlusion;
        uniform int channel;
        uniform vec3 angles;
        uniform vec2 aspect;
        varying lowp vec3 color;
        vec3 rotatePoint(vec3 v) {
            vec2 c=cos(angles.xy), s=sin(angles.xy);
            vec3 a=vec3(c.x*v.x+s.x*v.z, v.y, c.x*v.z-s.x*v.x);
            return vec3(a.x, a.y*c.y-a.z*s.y, a.y*s.y+a.z*c.y);
        }
        void main() {
            vec3 n=rotatePoint(norm);
            vec3 p=rotatePoint(coord);
            float key=.36+.76*max(0.,dot(n,vec3(-.39,.68,.62)));
            float rim=.21*pow(max(0.,1.-abs(n.z)),2.);
            float spec=.5*pow(max(0.,dot(n,vec3(-.23,.36,.904))),27.);
            if(channel==1) color=vec3(.47,.88,.765);
            else if(channel==2) color=n*.5+.5;
            else if(channel==3) color=vec3(occlusion);
            else if(channel==4) color=vec3(.063,.13,.20);
            else color=tint*key+vec3(rim+spec);
            gl_Position=vec4(p.xy*aspect*.88*angles.z,-p.z*.9,1.);
        }
    """.trimIndent()
    private val fragment = """
        precision mediump float;
        varying lowp vec3 color;
        void main() { gl_FragColor=vec4(color,1.); }
    """.trimIndent()
    private fun checkStatus(handle:Int, type:Int) {
        val status=IntArray(1)
        if (type==GLES20.GL_COMPILE_STATUS) GLES20.glGetShaderiv(handle,type,status,0)
        else GLES20.glGetProgramiv(handle,type,status,0)
        check(status[0]==GLES20.GL_TRUE)
    }
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        runCatching {
            program=GLES20.glCreateProgram()
            for ((type,source) in listOf(GLES20.GL_VERTEX_SHADER to vertex,GLES20.GL_FRAGMENT_SHADER to fragment)) {
                val s=GLES20.glCreateShader(type)
                GLES20.glShaderSource(s,source)
                GLES20.glCompileShader(s)
                checkStatus(s,GLES20.GL_COMPILE_STATUS)
                GLES20.glAttachShader(program,s)
                GLES20.glDeleteShader(s)
            }
            listOf("coord","norm","tint","occlusion").forEachIndexed { i,name -> GLES20.glBindAttribLocation(program,i,name) }
            GLES20.glLinkProgram(program)
            checkStatus(program,GLES20.GL_LINK_STATUS)
            orientation=GLES20.glGetUniformLocation(program,"angles")
            aspect=GLES20.glGetUniformLocation(program,"aspect")
            pass=GLES20.glGetUniformLocation(program,"channel")
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthFunc(GLES20.GL_LEQUAL)
            GLES20.glClearColor(.043f,.082f,.13f,1f)
        }.onFailure { program=0;failure() }
    }
    override fun onSurfaceChanged(gl:GL10?,width:Int,height:Int) {
        GLES20.glViewport(0,0,width,height)
        ratio=width.coerceAtLeast(1).toFloat()/height.coerceAtLeast(1)
    }
    override fun onDrawFrame(gl:GL10?) {
        if (program==0) return
        val value=angle
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)
        GLES20.glUniform3f(orientation,value.yaw,value.pitch,value.zoom)
        GLES20.glUniform2f(aspect,min(1f,1f/ratio),min(1f,ratio))
        val layer=mode
        val ao=accessibility
        fun bind(base:Int) {
            for (i in 0..2) {
                vertices.position(base*9+i*3)
                GLES20.glEnableVertexAttribArray(i)
                GLES20.glVertexAttribPointer(i,3,GLES20.GL_FLOAT,false,36,vertices)
            }
        }
        bind(0)
        if (layer==SurfaceMode.VertexAO && ao!=null) {
            GLES20.glEnableVertexAttribArray(3)
            GLES20.glVertexAttribPointer(3,1,GLES20.GL_FLOAT,false,4,ao)
        } else {
            GLES20.glDisableVertexAttribArray(3)
            GLES20.glVertexAttrib1f(3,1f)
        }
        if(layer==SurfaceMode.Wireframe) {
            GLES20.glUniform1i(pass,4)
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(1f,1f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,count)
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glUniform1i(pass,1)
            for(offset in 0 until count step group) {
                bind(offset)
                GLES20.glDrawElements(GLES20.GL_LINES,2*min(group,count-offset),GLES20.GL_UNSIGNED_SHORT,edges)
            }
        } else {
            GLES20.glUniform1i(pass,when(layer){SurfaceMode.Normals->2;SurfaceMode.VertexAO->3;else->0})
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,count)
        }
        if(GLES20.glGetError()!=GLES20.GL_NO_ERROR) { program=0; failure() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GlbViewer(model: GlbMesh, useGL: Boolean = true) {
    val context = LocalContext.current
    var angle by remember(model) { mutableStateOf(Orientation()) }
    var mode by remember(model) { mutableStateOf(SurfaceMode.Shaded) }
    var software by remember(model,useGL) { mutableStateOf(!useGL ||
        (context.getSystemService(ActivityManager::class.java)?.deviceConfigurationInfo?.reqGlEsVersion ?: 0)<0x20000) }
    var occ by remember(model) { mutableStateOf<FloatArray?>(null) }
    LaunchedEffect(model,mode) {
        if(mode==SurfaceMode.VertexAO && occ==null) occ=withContext(Dispatchers.Default) {
            val job=currentCoroutineContext()
            VertexOcclusion.estimate(model) { job.ensureActive() }
        }
    }
    val pending=mode==SurfaceMode.VertexAO && occ==null
    val sheet=mode==SurfaceMode.Sheet
    M4Heading("三维检视",HIcons.Layers,"${model.triangles} 个三角面")
    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        for(item in SurfaceMode.entries) M4Action(item.label,Modifier.testTag("glb-"+item.name),active=mode==item) { mode=item }
    }
    val interaction=if(sheet) Modifier else Modifier.pointerInput(model) {
        detectTransformGestures { _,pan,scale,_ ->
            angle=Orientation(angle.yaw+pan.x*.012f, angle.pitch+pan.y*.012f, (angle.zoom*scale).coerceIn(.35f,3.2f))
        }
    }
    Box(Modifier.fillMaxWidth().heightIn(max=440.dp).aspectRatio(1f).clip(ModuleShape)
        .background(Brush.radialGradient(listOf(Color(0xFF163644),Color(0xFF08111D))))
        .testTag("glb-scene").then(interaction),contentAlignment=Alignment.Center) {
        if(pending) LinearProgressIndicator(Modifier.fillMaxWidth(.68f),color=M4Mint)
        else if (software || sheet) key(model,mode) {
            val poster by produceState<android.graphics.Bitmap?>(null,angle) {
                val a=angle
                val data=occ
                value=withContext(Dispatchers.Default) {
                    val job=currentCoroutineContext()
                    glbPoster(model,a.yaw,a.pitch,a.zoom,if(sheet) 768 else 512,mode,data) { job.ensureActive() }
                }
            }
            poster?.let { Image(it.asImageBitmap(),if(mode==SurfaceMode.Shaded) "三维模型" else mode.label+"预览",
                Modifier.fillMaxSize()) } ?: LinearProgressIndicator(Modifier.fillMaxWidth(.6f),color=M4Mint)
        } else key(model) {
            val handler=remember { android.os.Handler(android.os.Looper.getMainLooper()) }
            val renderer=remember { GlRenderer(model) { handler.post { software=true } } }
            val access=remember(occ) {
                occ?.let { data -> ByteBuffer.allocateDirect(data.size*4).order(ByteOrder.nativeOrder())
                    .asFloatBuffer().apply { put(data);position(0) } }
            }
            AndroidView(factory={ ctx -> GLSurfaceView(ctx).apply {
                setEGLContextClientVersion(2)
                setEGLConfigChooser(8,8,8,0,16,0)
                setRenderer(renderer)
                renderMode=GLSurfaceView.RENDERMODE_WHEN_DIRTY
            }},modifier=Modifier.fillMaxSize(),update={
                renderer.angle=angle
                renderer.accessibility=access
                renderer.mode=mode
                it.requestRender()
            })
        }
        if(sheet) {
            Box(Modifier.width(1.dp).fillMaxHeight().background(Color.White.copy(.13f)))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(.13f)))
        }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        val note=when(mode) {
            SurfaceMode.Sheet -> "上排为正视和右视，下排为俯视和斜视。"
            SurfaceMode.VertexAO -> "顶点环境遮蔽估算，浅色表示遮挡较少。"
            SurfaceMode.Normals -> "红绿蓝分别对应视图法线的 X、Y、Z。"
            SurfaceMode.Wireframe -> "按遮挡关系显示可见的三角形边。"
            else -> "拖动旋转，双指缩放"
        }
        M4Note(note,Modifier.weight(1f))
        if(!sheet) M4Action("复位") { angle=Orientation() }
    }
}
