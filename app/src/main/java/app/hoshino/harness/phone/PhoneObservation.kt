package app.hoshino.harness.phone

import android.graphics.Bitmap
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import app.hoshino.harness.phone.PhoneTrace.Phase
import app.hoshino.harness.phone.PhoneLane.SentImage

// ---------- actions ----------

internal suspend fun PhoneLane.observe(sessionId: String, full: Boolean,delta:Boolean=false): JSONObject = lock.withLock {
    trace.mark(Phase.START)
    val s = screenFor(requireReady())
    claim(sessionId)
    touchIdle()
    val snap = s.read()
    trace.mark(Phase.TREE)
    val previous = shown[sessionId]
    if (previous?.packageName != snap.packageName) screenMisses = 0
    val prev = if (full) null else previous
    shown[sessionId] = snap
    _state.update { it.copy(sessionId = sessionId, app = snap.packageName) }
    screenJson(prev, snap).put("observation_id", snap.snapshotId).also {
        if(delta)it.put("tree_delta",DeltaTreeEngine.diff(prev,snap).json())
        attachAppNotes(sessionId, snap.packageName, it)
        trace.mark(Phase.RESULT)
    }
}

internal suspend fun PhoneLane.annotate(sessionId: String, body: JSONObject): JSONObject = lock.withLock {
    val s = screenFor(requireReady())
    val d = _display.value ?: return@withLock JSONObject().put("ok", false).put("error", "no agent display")
    claim(sessionId)
    touchIdle()
    val step = try {
        PhoneStep.parse(JSONObject(body.toString()).put("action", "tap"))
    } catch (_: IllegalArgumentException) {
        return@withLock JSONObject().put("ok", false).put("error", "annotation needs ref, target, resource_id or x/y")
    }
    val snap = shown[sessionId]?.takeIf { it.width == d.width && it.height == d.height &&
        (step.ref == null || it.byRef(step.ref) != null) } ?: if (TapGeometry.isPoint(step)) null else s.read()
    val target = snap?.let { (StepRunner.resolve(step, it) as? StepRunner.Companion.Resolved.Ok)?.element }
    val pt = TapGeometry.point(step, target, d.width, d.height)
    if (pt == null) return@withLock JSONObject().put("ok", false).put("error", "annotation target not found on current screen")
    pointAt(d, pt.first, pt.second, teaching = true, dispatch = false)
    JSONObject().put("ok", true)
}

internal fun PhoneLane.attachAppNotes(sessionId: String, pkg: String?, out: JSONObject) {
    if (pkg == null || pkg == context.packageName) return
    appNotes.pick(sessionId, pkg) { AppKnowledge.forPackage(context, it) }?.let { (app, notes) -> out.put("app_notes", AppNotesInjector.json(app, notes)) }
}

internal fun PhoneLane.screenJson(prev: ScreenSnapshot?, snap: ScreenSnapshot): JSONObject = JSONObject()
    .put("ok", true)
    .put("app", snap.packageName ?: JSONObject.NULL)
    .put("screen", ScreenDiff.render(prev, snap))
    .put("secure", snap.secure)
    .put("ocr", snap.ocrUsed)
    .put("actionable_nodes", snap.elements.count { it.clickable || it.editable }).put("unchanged_actions", screenMisses)
    .apply {
        SystemScreens.chooser(snap)?.let { c -> put("chooser", JSONObject().put("title", c.title).put("options", JSONArray(c.options.map { o -> JSONObject().put("ref", o.ref).put("label", o.label).put("clone", o.clone ?: JSONObject.NULL) }))) }
        SystemScreens.needsUser(snap)?.let { n -> put("needs_user", JSONObject().put("reason", n.reason)) }
        if (snap.secure) put("hint", "secure screen (FLAG_SECURE or black frame): no picture/text; use phone_handoff so the user handles it")
    }

internal suspend fun PhoneLane.screenshot(
    sessionId: String,
    marked: Boolean,
    regionProtocol: Boolean = false,
    observationId: String? = null,
    force: Boolean = false,
): JSONObject = lock.withLock {
    val s = screenFor(requireReady())
    val d = _display.value
    claim(sessionId)
    touchIdle()
    val stamp = d?.latestStamp()
    val prevSent = lastImage
    // 287: fast unchanged-frame skip by frame_seq BEFORE bitmap copy or a11y re-read.
    if (!force && marked && regionProtocol && d != null && stamp != null && stamp.seq > 0L &&
        prevSent != null && prevSent.sessionId == sessionId && prevSent.displayId == d.displayId &&
        prevSent.generation == d.generation && prevSent.seq == stamp.seq) {
        return@withLock JSONObject().put("ok", true).put("unchanged_image", true)
            .put("visual_evidence", JSONObject().put("kind", "unchanged")
                .put("frame_seq", stamp.seq).put("source_w", stamp.width).put("source_h", stamp.height))
    }
    // 287: reuse the just-captured observation snapshot inside phone_view instead of doing a duplicate s.read() + OCR.
    val reference = if (marked) {
        observationId?.let { id -> shown[sessionId]?.takeIf {
            it.snapshotId == id && it.width == d?.width && it.height == d.height
        } } ?: s.read()
    } else null
    val frame = s.frame() ?: error("no frame yet; open an app first")
    try {
        if (FrameMath.isBlack(frame.width, frame.height) { x, y -> frame.getPixel(x, y) }) {
            return@withLock JSONObject().put("ok", false).put("error", "secure: the app forbids screenshots (FLAG_SECURE); use phone_handoff")
        }
        val delta = if (marked && regionProtocol && reference != null && d != null && frame.width == reference.width && frame.height == reference.height) {
            VisualDelta.sample(frame.width, frame.height, frame::getPixel)
        } else null
        val prevDelta = if (delta != null && d != null) {
            prevSent?.takeIf { it.sessionId == sessionId && it.displayId == d.displayId && it.generation == d.generation }?.delta
        } else null
        // 287: pixel-level unchanged skip (same 32×18 tile hash as last sent image -> 0 JPEG bytes / 0 vision tokens).
        if (!force && delta != null && prevDelta != null && delta.sameAs(prevDelta)) {
            lastImage = SentImage(sessionId, d!!.displayId, d.generation, stamp?.seq ?: prevSent!!.seq, delta)
            return@withLock JSONObject().put("ok", true).put("unchanged_image", true)
                .put("visual_evidence", JSONObject().put("kind", "unchanged")
                    .put("frame_seq", stamp?.seq ?: 0L).put("source_w", frame.width).put("source_h", frame.height))
        }
        val region = if (!force && delta != null && reference != null) delta.crop(prevDelta, reference.elements) else null
        if (d != null) lastImage = SentImage(sessionId, d.displayId, d.generation, stamp?.seq ?: 0L, delta)
        val rect = region ?: PxRect(0, 0, frame.width, frame.height)
        val selection = if (region != null) Bitmap.createBitmap(frame, rect.x, rect.y, rect.w, rect.h) else frame
        try {
            // 287/288: single-pass resize (<=768 aux when rich native tree is already present, else <=1024 for
            // sparse/OCR/crop/standalone shots) + optional markers + JPEG 72 in memory.
            val richTree = marked && region == null && reference != null && !reference.ocrUsed &&
                reference.elements.count { it.clickable || it.editable } >= 3
            val (w, h) = ShotScale.targetFor(rect.w, rect.h, richTree)
            val scaled = if (w == selection.width && h == selection.height) selection else Bitmap.createScaledBitmap(selection, w, h, true)
            try {
                val image = if (marked && region == null && reference != null) ScreenMarkers.draw(scaled, reference) else scaled
                try {
                    val out = java.io.ByteArrayOutputStream()
                    check(image.compress(Bitmap.CompressFormat.JPEG, ShotScale.QUALITY, out))
                    app.hoshino.harness.core.AppMedia(context).jpegBlock(out.toByteArray(), "phone-screen.jpg")
                        .put("visual_evidence", JSONObject().put("kind", if (region == null) "full" else "crop")
                            .put("detail_tier", if (richTree) "aux" else "full")
                            .put("frame_seq", stamp?.seq ?: 0L).put("source_w", frame.width).put("source_h", frame.height)
                            .put("rect_px", JSONArray(listOf(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h)))
                            .apply { if (region != null) put("rect_999", JSONArray(TapGeometry.bounds(rect, frame.width, frame.height))) }
                            .put("encoded_w", w).put("encoded_h", h))
                } finally { if (image !== scaled) image.recycle() }
            } finally { if (scaled !== selection) scaled.recycle() }
        } finally { if (selection !== frame) selection.recycle() }
    } finally { frame.recycle() }
}
