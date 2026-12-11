package app.hoshino.harness.core

import kotlin.math.*

/** Tiny finite arithmetic grammar. No reflective access, dynamic compilation or external input source. */
object SafeFormulaEval {
    private val token = Regex("""\s*(\d+(?:\.\d+)?|\.\d+|[A-Za-z][A-Za-z0-9_]{0,47}|<=|>=|==|!=|[+*/^%(),<>-])""")
    private val rank = mapOf("<" to 1, ">" to 1, "<=" to 1, ">=" to 1, "==" to 1, "!=" to 1,
        "+" to 2, "-" to 2, "*" to 3, "/" to 3, "%" to 3, "^" to 5)
    fun eval(expression: String, vars: Map<String, Double> = emptyMap()): Double? = runCatching {
        require(expression.length <= 256)
        val tokens = mutableListOf<String>(); val s = expression.trim()
        var offset = 0
        while (offset < s.length) {
            val t = token.matchAt(s,offset) ?: error("表达式含不支持的字符")
            require(tokens.size < 100); tokens.add(t.groupValues[1]); offset = t.range.last + 1
        }
        var i = 0
        fun finite(v: Double) = v.also { require(it.isFinite() && abs(it) <= 1e15) }
        fun parse(level: Int, depth: Int, active: Boolean): Double {
            require(depth <= 22)
            val t=tokens.getOrNull(i++) ?: error("表达式不完整")
            var n = when {
                t == "-" || t == "+" -> (if (t=="-") -1.0 else 1.0)*parse(4,depth+1,active)
                t=="(" -> parse(0,depth+1,active).also { require(tokens.getOrNull(i++)==")") }
                t.first().isDigit() || t.first()=='.' -> if(active) finite(t.toDouble()) else 0.0
                t.first().isLetter() && tokens.getOrNull(i)=="(" -> {
                    val arity=when(t){"sqrt","abs","round","ceil","floor","sin","cos","tan"->1;"min","max","pow"->2;"if","clamp"->3;else->error("未知函数")}
                    i++; val args=mutableListOf<Double>()
                    while(true){
                        val live=active&&(t!="if"||args.isEmpty()||if(args.size==1)args[0]!=0.0 else args[0]==0.0)
                        args+=parse(0,depth+1,live)
                        if(tokens.getOrNull(i)!=",")break
                        i++;require(args.size<arity)
                    }
                    require(tokens.getOrNull(i++)==")"&&args.size==arity)
                    if (!active) 0.0 else finite(when(t){
                        "sqrt"->sqrt(args[0]);"abs"->abs(args[0]);"round"->floor(args[0]+0.5);"ceil"->ceil(args[0]);"floor"->floor(args[0]);"sin"->sin(args[0]);"cos"->cos(args[0]);"tan"->tan(args[0]);"min"->min(args[0],args[1]);"max"->max(args[0],args[1]);"pow"->args[0].pow(args[1]);"clamp"->min(max(args[1],args[0]),args[2]);else->if(args[0]!=0.0)args[1] else args[2]
                    })
                }
                t=="pi" -> Math.PI
                else -> (vars[t] ?: error("未知变量")).let { if(active)finite(it) else 0.0 }
            }
            while(true){
                val op=tokens.getOrNull(i)?:break
                val p=rank[op]?:break
                if(p<level)break
                i++;val b=parse(p+(if(op=="^")0 else 1),depth+1,active);if(!active)continue
                val comparison=when(op){"<"->n<b;">"->n>b;"<="->n<=b;">="->n>=b;"=="->n==b;"!="->n!=b;else->null}
                n=finite(if(comparison!=null){if(comparison)1.0 else 0.0}else when(op){
                    "+"->n+b;"-"->n-b;"*"->n*b;"/"->n/b;"%"->n%b;"^"->n.pow(b);else->error("未知运算")
                })
            }
            return n
        }
        finite(parse(0,0,true)).also{require(i==tokens.size)}
    }.getOrNull()
}
