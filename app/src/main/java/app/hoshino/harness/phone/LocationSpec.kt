package app.hoshino.harness.phone

import kotlin.math.*

/** m3.3 纯函数：phone_location 的参数校验、距离/方位计算、传感器别名，便于单测；真正执行在 AgentLocation。 */
object LocationSpec {
    val OPS = setOf("status", "locate", "geocode", "reverse", "distance", "sensors", "sensor", "grant")
    const val FINE = "android.permission.ACCESS_FINE_LOCATION"
    const val COARSE = "android.permission.ACCESS_COARSE_LOCATION"
    const val ACTIVITY = "android.permission.ACTIVITY_RECOGNITION"
    val ALL_PERMS = listOf(FINE, COARSE, ACTIVITY)

    fun op(raw: String): Result<String> {
        val o = raw.trim().lowercase()
        return if (o in OPS) Result.success(o) else Result.failure(IllegalArgumentException("op 可选：" + OPS.sorted().joinToString("、")))
    }

    /** 每个 op 需要哪些权限（缺什么补什么）。 */
    fun needs(op: String, sensor: String = ""): List<String> = when (op) {
        "locate", "reverse" -> if (op == "reverse") emptyList() else listOf(FINE, COARSE)
        "sensor" -> if (canonicalSensor(sensor) == "step_counter") listOf(ACTIVITY) else emptyList()
        "grant" -> ALL_PERMS
        else -> emptyList()
    }

    fun missing(op: String, granted: Set<String>, sensor: String = ""): List<String> {
        val n = needs(op, sensor)
        // 定位：精确或粗略任一即可
        if (op == "locate") return if (FINE in granted || COARSE in granted) emptyList() else n
        return n.filter { it !in granted }
    }

    fun validLat(v: Double) = v in -90.0..90.0 && !v.isNaN()
    fun validLon(v: Double) = v in -180.0..180.0 && !v.isNaN()

    fun point(lat: Double?, lon: Double?): Result<Pair<Double, Double>> = when {
        lat == null || lon == null -> Result.failure(IllegalArgumentException("需要 lat 与 lon"))
        !validLat(lat) || !validLon(lon) -> Result.failure(IllegalArgumentException("经纬度超出范围"))
        else -> Result.success(lat to lon)
    }

    /** 球面距离（米，haversine）。 */
    fun distanceM(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val r = 6_371_008.8
        val p1 = Math.toRadians(a.first); val p2 = Math.toRadians(b.first)
        val dp = p2 - p1; val dl = Math.toRadians(b.second - a.second)
        val h = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * r * asin(min(1.0, sqrt(h)))
    }

    /** 初始方位角 0–360（北=0，顺时针）。 */
    fun bearing(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val p1 = Math.toRadians(a.first); val p2 = Math.toRadians(b.first); val dl = Math.toRadians(b.second - a.second)
        val y = sin(dl) * cos(p2); val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    fun compass(deg: Double): String {
        val names = listOf("北", "东北", "东", "东南", "南", "西南", "西", "西北")
        return names[(((deg % 360 + 360) % 360 + 22.5) / 45).toInt() % 8]
    }

    fun prettyDistance(m: Double): String = if (m < 1000) "${m.roundToInt()} 米" else "%.1f 公里".format(m / 1000)

    /** 传感器别名 → 规范名。 */
    fun canonicalSensor(raw: String): String = when (raw.trim().lowercase()) {
        "light", "lux", "光线", "光照" -> "light"
        "pressure", "barometer", "气压" -> "pressure"
        "proximity", "距离", "接近" -> "proximity"
        "steps", "step", "step_counter", "步数" -> "step_counter"
        "temperature", "temp", "ambient_temperature", "温度" -> "temperature"
        "humidity", "湿度" -> "humidity"
        "accelerometer", "accel", "加速度" -> "accelerometer"
        "gyroscope", "gyro", "陀螺仪" -> "gyroscope"
        "magnetic", "magnetometer", "磁场" -> "magnetic"
        "heading", "compass", "指南针", "方向" -> "heading"
        else -> ""
    }

    /** 由重力 + 磁场向量算方位角（0–360，北=0）；失败返回 null。 */
    fun headingFrom(g: FloatArray, m: FloatArray): Double? {
        if (g.size < 3 || m.size < 3) return null
        // east = m × g, north = g × east（设备坐标系），方位 = atan2(east.y, north.y)
        val ex = m[1] * g[2] - m[2] * g[1]; val ey = m[2] * g[0] - m[0] * g[2]; val ez = m[0] * g[1] - m[1] * g[0]
        val en = sqrt(ex * ex + ey * ey + ez * ez); if (en < 0.1f) return null
        val gn = sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2]); if (gn < 0.1f) return null
        val hx = ex / en; val hy = ey / en; val hz = ez / en
        val gx = g[0] / gn; val gz = g[2] / gn
        val my = gz * hx - gx * hz // (g × H).y，与 SensorManager.getRotationMatrix 一致
        return (Math.toDegrees(atan2(hy.toDouble(), my.toDouble())) + 360) % 360
    }

    fun timeoutMs(raw: Long?): Long = (raw ?: 15_000).coerceIn(2_000, 60_000)
}
