package app.hoshino.harness.phone

import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import app.hoshino.harness.phone.ocr.OcrModels
import dev.hoshino.bridge.phone.shell.PhoneServices
import org.json.JSONArray
import org.json.JSONObject

internal fun PhoneLane.status(): JSONObject {
    val sdk = Build.VERSION.SDK_INT
    val a11y = PhoneAccessibilityService.instance.value != null
    val shell = services.shell.value
    return JSONObject().put("ok", true).put("sdk", sdk).put("supported", sdk >= PhoneServices.MIN_SDK)
        .put("own_focus", sdk >= 34).put("accessibility", a11y).put("helper", shell != null).put("channel", services.channel.value.name)
        .put("ocr", ocr?.ready == true)
        .put("ready", sdk >= PhoneServices.MIN_SDK && a11y && shell != null)
        .put("task", _state.value.status.name)
        .put("free_control", true)
        .put("preview_state", _display.value?.let { previewState(it).wire } ?: "no_display")
        .put("agent_display", _display.value?.let { d -> JSONObject().put("orientation", d.orientation.key).put("width", d.width).put("height", d.height).put("mode", _orientationMode.value.key).put("coordinates", "0..999 of the current orientation") } ?: JSONObject().put("mode", _orientationMode.value.key))
        .put("step_timing", telemetry.summary())
}

/** PH26: one report with helper, accessibility, display, focus and lock state. Package names only, no content. */
internal fun PhoneLane.diagnose(): JSONObject {
    val c = consent.state.value
    return status().put("locked", device.refresh()).put("display", agentDisplayId() ?: JSONObject.NULL)
        .put("main_screen_app", PhoneAccessibilityService.instance.value?.foreground?.value ?: JSONObject.NULL)
        .put("muted", JSONArray(PhoneLedger.mutedPackages(context)))
        .put("consent", JSONObject().put("confirmed", c.confirmed).put("accessibility", c.enableAccessibility).put("write_secure_settings", c.writeSecureSettings)
            .put("battery", c.batteryExemption).put("auto_wireless_debugging", c.autoWirelessDebugging).put("mute", c.muteAgentApps).put("allow_self", c.allowSelf))
        .put("ocr_models", OcrModels.state(context).name)
        .put("hint", if (Build.VERSION.SDK_INT == 33) "Android 13: the agent display has no own focus; typing may move focus away from the user's app" else JSONObject.NULL)
}

/** Main-screen read for "send what I see" (CU5); never acts on the main screen. */
internal suspend fun PhoneLane.readMainScreen(): Pair<ScreenSnapshot, Bitmap?> {
    val s = AndroidPhoneScreen(context, Display.DEFAULT_DISPLAY, { null }, null, { ocr })
    val snap = s.read()
    val frame = if (snap.secure) null else s.frame()
    return snap to frame
}
