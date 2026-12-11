package app.hoshino.harness.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SquadTurnFailureTest {
    @Test fun onlyActualHttpEvidenceIsLabeledAsProviderStatus() {
        val reported=JSONObject().put("status",429).put("message","SENSITIVE_MARKER")
        assertEquals("模型服务返回 HTTP 429：服务商现在访问太挤，触发了限流",squadTurnFailure("error",reported))
        assertFalse(squadTurnFailure("error",reported).orEmpty().contains("SENSITIVE_MARKER"))
        assertTrue(squadTurnFailure("error",null).orEmpty().contains("没有返回可确认的服务商错误"))
        assertFalse(squadTurnFailure("error",null).orEmpty().contains("HTTP"))
        assertNull(squadTurnFailure("completed",null))
    }
    @Test fun interruptedGroupAndAmbiguousLegacyOwnerNeverSendAgain(){
        assertFalse(automaticRecoveryAllowed(group=true,ownershipVerified=true,pending=true,running=false))
        assertFalse(automaticRecoveryAllowed(group=false,ownershipVerified=false,pending=true,running=false))
        assertFalse(automaticRecoveryAllowed(group=false,ownershipVerified=true,pending=true,running=true))
        assertTrue(automaticRecoveryAllowed(group=false,ownershipVerified=true,pending=true,running=false))
    }

}
