package app.hoshino.harness.core

import org.json.JSONObject

internal object MicroAppSchema {
    val types = setOf("text_block","headline","quote","inline_code","divider","pill_group","key_value","progress_bar",
        "sparkline","counter","switch","slider","rating","single_choice","multi_choice","text_input","accordion",
        "selection_tabs","copy_text","step_list","number_input")

    fun fields(type:String, item:JSONObject):String {
        fun number(key:String, default:Double) =
            (if(item.has(key)) (item.get(key) as Number).toDouble() else default).also {require(it.isFinite() && it in -1e9..1e9)}
        return when(type) {
            "progress_bar","slider","counter","number_input" -> {
                val lo=number("min",0.0)
                val hi=number("max",100.0)
                require(hi>lo && number("value",lo) in lo..hi)
                if(item.has("step"))require(number("step",1.0) in 1e-6..(hi-lo))
                if(item.has("unit"))require((item.get("unit") as String).length<=25)
                "min max step value unit"
            }
            "sparkline" -> { require(item.has("value"));number("value",0.0);"value" }
            "rating" -> { val n=number("value",0.0);require(n in 0.0..5.0 && n%1==0.0);"value" }
            "switch","single_choice","multi_choice","step_list" -> {
                if(item.has("value"))require(item.get("value") is Boolean)
                "value"
            }
            else -> {
                require(type in types)
                if(item.has("value"))require((item.get("value") as String).length<=1000)
                "value"
            }
        }
    }
}
