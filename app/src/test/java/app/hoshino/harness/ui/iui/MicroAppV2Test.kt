package app.hoshino.harness.ui.iui

import app.hoshino.harness.core.IntelligentUiModels
import app.hoshino.harness.core.MicroAppSchema
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*

class MicroAppV2Test {
    @Test fun allThirtyTwoControlsAreNative() {
        assertEquals(32,IntelligentUiModels.types.size)
        for (type in MicroAppSchema.types) {
            val row=JSONObject().put("id","field").put("label","样例")
            if(type=="sparkline")row.put("value",5)
            val w=JSONObject().put("id","demo").put("title","组件").put("type",type).put("items",JSONArray().put(row))
            val s=JSONObject().put("title","本地工具").put("v",1).put("engine","native").put("widgets",JSONArray().put(w))
            assertTrue(type, IntelligentUiModels.validate(s))
            row.put("onClick","open_url")
            assertFalse(type, IntelligentUiModels.validate(s))
        }
    }
}
