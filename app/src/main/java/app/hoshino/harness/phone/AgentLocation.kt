package app.hoshino.harness.phone

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.coroutines.resume

/** m3.3 AI「位置与传感器」工具 phone_location：当前位置（新鲜定位，超时退回最近一次）、地址↔坐标、两点距离方位、环境传感器单次读取（光线/气压/距离/步数/温湿度/加速度/陀螺仪/磁场/指南针）。
 *  缺权限经无线调试 pm grant 自动补。地理编码用系统 Geocoder（国行 ROM 可能没有后端，如实报错）。 */
object AgentLocation {
    private fun granted(ctx: Context) = LocationSpec.ALL_PERMS.filter { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.toSet()
    private fun fail(m: String) = JSONObject().put("error", m)

    private suspend fun ensure(ctx: Context, op: String, sensor: String): String? {
        var miss = LocationSpec.missing(op, granted(ctx), sensor)
        if (miss.isEmpty()) return null
        TweaksRunner.run(ctx, miss.joinToString(" ; ") { "pm grant ${ctx.packageName} $it 2>/dev/null" } + " ; echo done")
        miss = LocationSpec.missing(op, granted(ctx), sensor)
        return if (miss.isEmpty()) null else "缺权限：" + miss.joinToString { it.substringAfterLast('.') } +
            "。自动授权失败（无线调试未配对？）；让用户在 系统设置 → 应用 → Hoshino → 权限 里允许，或先完成手机操控配对后再试。"
    }

    private fun locJson(l: Location, fresh: Boolean) = JSONObject().put("lat", l.latitude).put("lon", l.longitude)
        .put("accuracy_m", if (l.hasAccuracy()) l.accuracy.toDouble() else JSONObject.NULL).put("provider", l.provider ?: "")
        .put("age_s", ((System.currentTimeMillis() - l.time) / 1000).coerceAtLeast(0)).put("fresh", fresh)
        .apply { if (l.hasAltitude()) put("altitude_m", l.altitude); if (l.hasSpeed()) put("speed_ms", l.speed.toDouble()) }

    private fun addr(a: Address) = JSONObject().put("text", (0..a.maxAddressLineIndex).joinToString(" ") { a.getAddressLine(it) })
        .put("country", a.countryName ?: "").put("admin", a.adminArea ?: "").put("city", a.locality ?: a.subAdminArea ?: "")
        .put("district", a.subLocality ?: "").put("road", a.thoroughfare ?: "")

    @Suppress("DEPRECATION")
    private suspend fun geocode(ctx: Context, q: String): List<Address>? {
        if (!Geocoder.isPresent()) return null
        val g = Geocoder(ctx, Locale.getDefault())
        return if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine { c ->
            g.getFromLocationName(q, 5, object : Geocoder.GeocodeListener {
                override fun onGeocode(l: MutableList<Address>) { if (c.isActive) c.resume(l) }
                override fun onError(m: String?) { if (c.isActive) c.resume(null) }
            })
        } else runCatching { g.getFromLocationName(q, 5) }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private suspend fun reverse(ctx: Context, lat: Double, lon: Double): List<Address>? {
        if (!Geocoder.isPresent()) return null
        val g = Geocoder(ctx, Locale.getDefault())
        return if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine { c ->
            g.getFromLocation(lat, lon, 3, object : Geocoder.GeocodeListener {
                override fun onGeocode(l: MutableList<Address>) { if (c.isActive) c.resume(l) }
                override fun onError(m: String?) { if (c.isActive) c.resume(null) }
            })
        } else runCatching { g.getFromLocation(lat, lon, 3) }.getOrNull()
    }

    private suspend fun fix(ctx: Context, timeout: Long): Pair<Location, Boolean>? {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val fine = ctx.checkSelfPermission(LocationSpec.FINE) == PackageManager.PERMISSION_GRANTED
        val providers = lm.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER && (fine || it != LocationManager.GPS_PROVIDER) }
        if (Build.VERSION.SDK_INT >= 30) {
            for (p in providers.sortedBy { if (it == LocationManager.GPS_PROVIDER) 0 else 1 }) {
                val l = withTimeoutOrNull(timeout / providers.size.coerceAtLeast(1)) {
                    suspendCancellableCoroutine<Location?> { c ->
                        val sig = CancellationSignal(); c.invokeOnCancellation { sig.cancel() }
                        lm.getCurrentLocation(p, sig, ctx.mainExecutor) { r -> if (c.isActive) c.resume(r) }
                    }
                }
                if (l != null) return l to true
            }
        }
        val last = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        return last?.let { it to false }
    }

    private suspend fun readSensor(ctx: Context, name: String, timeout: Long): JSONObject {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        fun s(t: Int) = sm.getDefaultSensor(t)
        if (name == "heading") {
            val acc = s(Sensor.TYPE_ACCELEROMETER); val mag = s(Sensor.TYPE_MAGNETIC_FIELD)
            if (acc == null || mag == null) return fail("这台手机没有指南针所需的加速度/磁场传感器")
            val g = FloatArray(3); val m = FloatArray(3); var gOk = false; var mOk = false
            val r = withTimeoutOrNull(timeout) {
                suspendCancellableCoroutine<Boolean> { c ->
                    val l = object : SensorEventListener {
                        override fun onSensorChanged(e: SensorEvent) {
                            if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) { System.arraycopy(e.values, 0, g, 0, 3); gOk = true } else { System.arraycopy(e.values, 0, m, 0, 3); mOk = true }
                            if (gOk && mOk && c.isActive) { sm.unregisterListener(this); c.resume(true) }
                        }
                        override fun onAccuracyChanged(x: Sensor?, a: Int) {}
                    }
                    sm.registerListener(l, acc, SensorManager.SENSOR_DELAY_GAME); sm.registerListener(l, mag, SensorManager.SENSOR_DELAY_GAME)
                    c.invokeOnCancellation { sm.unregisterListener(l) }
                }
            }
            if (r != true) return fail("指南针读取超时")
            val h = LocationSpec.headingFrom(g, m) ?: return fail("读数无效（手机靠近磁铁或自由落体？）")
            return JSONObject().put("sensor", "heading").put("degrees", Math.round(h * 10) / 10.0).put("direction", LocationSpec.compass(h)).put("note", "磁北，非真北；手机请尽量平放")
        }
        val type = when (name) {
            "light" -> Sensor.TYPE_LIGHT; "pressure" -> Sensor.TYPE_PRESSURE; "proximity" -> Sensor.TYPE_PROXIMITY
            "step_counter" -> Sensor.TYPE_STEP_COUNTER; "temperature" -> Sensor.TYPE_AMBIENT_TEMPERATURE; "humidity" -> Sensor.TYPE_RELATIVE_HUMIDITY
            "accelerometer" -> Sensor.TYPE_ACCELEROMETER; "gyroscope" -> Sensor.TYPE_GYROSCOPE; "magnetic" -> Sensor.TYPE_MAGNETIC_FIELD
            else -> return fail("sensor 可选：light/pressure/proximity/steps/temperature/humidity/accelerometer/gyroscope/magnetic/heading")
        }
        val sensor = s(type) ?: return fail("这台手机没有 $name 传感器")
        val v = withTimeoutOrNull(timeout) {
            suspendCancellableCoroutine<FloatArray> { c ->
                val l = object : SensorEventListener {
                    override fun onSensorChanged(e: SensorEvent) { sm.unregisterListener(this); if (c.isActive) c.resume(e.values.clone()) }
                    override fun onAccuracyChanged(x: Sensor?, a: Int) {}
                }
                sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                c.invokeOnCancellation { sm.unregisterListener(l) }
            }
        } ?: return fail("$name 读取超时（该传感器仅在数值变化时上报，可稍后再试）")
        val unit = when (name) { "light" -> "lx"; "pressure" -> "hPa"; "proximity" -> "cm"; "step_counter" -> "步（开机以来累计）"; "temperature" -> "°C"; "humidity" -> "%"
            "accelerometer" -> "m/s²"; "gyroscope" -> "rad/s"; else -> "µT" }
        return JSONObject().put("sensor", name).put("values", JSONArray(v.map { it.toDouble() })).put("unit", unit)
            .apply { if (name == "proximity") put("near", v[0] < sensor.maximumRange) }
    }

    suspend fun handle(ctx: Context, body: JSONObject): JSONObject = withContext(Dispatchers.Main) {
        val op = LocationSpec.op(body.optString("op")).getOrElse { return@withContext fail(it.message ?: "参数错误") }
        val sensorArg = body.optString("sensor")
        val timeout = LocationSpec.timeoutMs(if (body.has("timeout_ms")) body.getLong("timeout_ms") else null)
        when (op) {
            "status" -> {
                val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
                JSONObject().put("location_enabled", lm.isLocationEnabled).put("providers", JSONArray(lm.getProviders(true)))
                    .put("granted", JSONArray(granted(ctx).map { it.substringAfterLast('.') }))
                    .put("sensors", JSONArray(sm.getSensorList(Sensor.TYPE_ALL).map { it.name }.distinct().take(60)))
                    .put("geocoder", Geocoder.isPresent())
            }
            "grant" -> {
                ensure(ctx, "grant", "")?.let { return@withContext fail(it) }
                PhoneConsent.of(ctx).audit("location grant")
                JSONObject().put("ok", true)
            }
            "sensors" -> {
                val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
                JSONObject().put("sensors", JSONArray(sm.getSensorList(Sensor.TYPE_ALL).take(80).map { JSONObject().put("name", it.name).put("vendor", it.vendor).put("type", it.stringType) }))
            }
            "sensor" -> {
                val n = LocationSpec.canonicalSensor(sensorArg)
                if (n.isEmpty()) return@withContext fail("sensor 可选：light/pressure/proximity/steps/temperature/humidity/accelerometer/gyroscope/magnetic/heading")
                ensure(ctx, "sensor", n)?.let { return@withContext fail(it) }
                PhoneConsent.of(ctx).audit("sensor $n")
                readSensor(ctx, n, timeout)
            }
            "locate" -> {
                val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                if (!lm.isLocationEnabled) return@withContext fail("系统「位置信息」开关是关的；可用 phone_intent settings 打开 location 设置页，或让用户打开")
                ensure(ctx, "locate", "")?.let { return@withContext fail(it) }
                PhoneConsent.of(ctx).audit("location locate")
                val (l, fresh) = fix(ctx, timeout) ?: return@withContext fail("没有拿到位置（室内/无信号？）；可调大 timeout_ms 重试")
                val out = locJson(l, fresh)
                if (body.optBoolean("address", true)) reverse(ctx, l.latitude, l.longitude)?.firstOrNull()?.let { out.put("address", addr(it)) }
                    ?: out.put("address_note", "系统地理编码不可用（国行 ROM 常无后端），只有坐标")
                out
            }
            "geocode" -> {
                val q = body.optString("address").trim()
                if (q.isEmpty()) return@withContext fail("需要 address")
                val l = geocode(ctx, q) ?: return@withContext fail("系统地理编码不可用（国行 ROM 常无后端）；可改用联网搜索或地图 App 的 phone_intent maps")
                JSONObject().put("count", l.size).put("results", JSONArray(l.map { addr(it).put("lat", it.latitude).put("lon", it.longitude) }))
            }
            "reverse" -> {
                val p = LocationSpec.point(if (body.has("lat")) body.getDouble("lat") else null, if (body.has("lon")) body.getDouble("lon") else null).getOrElse { return@withContext fail(it.message ?: "参数错误") }
                val l = reverse(ctx, p.first, p.second) ?: return@withContext fail("系统地理编码不可用（国行 ROM 常无后端）")
                JSONObject().put("count", l.size).put("results", JSONArray(l.map { addr(it) }))
            }
            else -> { // distance：from（默认当前位置）→ to
                val to = LocationSpec.point(if (body.has("to_lat")) body.getDouble("to_lat") else null, if (body.has("to_lon")) body.getDouble("to_lon") else null).getOrElse { return@withContext fail("distance 需要 to_lat/to_lon：" + it.message) }
                val from = if (body.has("lat") && body.has("lon")) LocationSpec.point(body.getDouble("lat"), body.getDouble("lon")).getOrElse { return@withContext fail(it.message ?: "参数错误") }
                else {
                    ensure(ctx, "locate", "")?.let { return@withContext fail(it) }
                    val (l, _) = fix(ctx, timeout) ?: return@withContext fail("没有拿到当前位置；可显式传 lat/lon")
                    l.latitude to l.longitude
                }
                val d = LocationSpec.distanceM(from, to); val b = LocationSpec.bearing(from, to)
                JSONObject().put("meters", Math.round(d)).put("text", LocationSpec.prettyDistance(d)).put("bearing", Math.round(b)).put("direction", LocationSpec.compass(b))
                    .put("from", JSONObject().put("lat", from.first).put("lon", from.second)).put("note", "直线距离，非路线")
            }
        }
    }
}
