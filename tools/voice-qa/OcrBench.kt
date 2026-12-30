package app.hoshino.harness.phone.ocr

import java.io.File
import javax.imageio.ImageIO
import kotlin.math.ceil

/** Real app pipeline, desktop CPU. Uses fixed, documented regions on the 390×844 engine menu screenshot. */
fun main(args:Array<String>) {
    val img=ImageIO.read(File(args[2]))
    require(img.width==390 && img.height==844)
    val token=Regex("""\s+""")
    val load=System.nanoTime()
    OcrPipeline(args[0],args[1],args.getOrNull(3)?.toInt()?:2).use { api ->
        val init=(System.nanoTime()-load)/1e6
        println("loadMs\t"+init)
        fun run(name:String,x:Int,y:Int,w:Int,h:Int,n:Int,expected:String) {
            val times=mutableListOf<Double>()
            var ok=0
            repeat(n+1) { ix ->
                val start=System.nanoTime()
                val pixels=img.getRGB(x,y,w,h,null,0,w)
                val lines=api.run(pixels,w,h)
                val dt=(System.nanoTime()-start)/1e6
                val anchor=lines.singleOrNull { it.confidence>=.68f && token.replace(it.text,"")==expected }
                if(ix==0) println("first\t"+name+"\t"+dt+"\t"+lines.joinToString(" | ") { it.text+" @"+it.confidence })
                if(ix>0) {
                    times.add(dt)
                    if(anchor!=null) ok++
                }
            }
            val lat=times.sorted()
            fun rank(f:Double)=lat[ceil(n*f).toInt()-1]
            println(listOf("warm",name,x,y,w,h,n,expected,ok,rank(.5),rank(.95),lat.last()).joinToString("\t"))
        }
        run("viewport",0,0,390,844,10,"交付控制台")
        run("selector",160,47,172,264,30,"交付控制台")
        run("dirty-row",167,204,159,48,50,"交付控制台")
        run("core",182,103,120,54,40,"Codex")
    }
}
