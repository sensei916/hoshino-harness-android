package app.hoshino.harness.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class FirewallRule(val packageName: String, val wifi: Boolean, val mobile: Boolean, val dark: Boolean)
internal enum class ActiveTransport { Wifi, Mobile, Other, Unknown }

internal fun FirewallRule.blocks(transport: ActiveTransport, quiet: Boolean): Boolean =
    quiet && dark || when (transport) {
        ActiveTransport.Wifi -> wifi
        ActiveTransport.Mobile -> mobile
        ActiveTransport.Other, ActiveTransport.Unknown -> wifi || mobile
    }

internal object LocalFirewall {
    data class State(val enabled: Boolean = false, val blocked: Set<String> = emptySet(), val problem: String? = null)
    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()

    internal fun report(state: State) { mutable.value = state }
    internal fun prefs(context: Context) = context.getSharedPreferences("hoshino-firewall", Context.MODE_PRIVATE)

    @Synchronized fun rules(context: Context): List<FirewallRule> {
        val data = JSONArray(prefs(context).getString("rules", "[]"))
        return (0 until data.length()).map { index ->
            val row = data.getJSONObject(index)
            FirewallRule(row.getString("package"), row.optBoolean("wifi"), row.optBoolean("mobile"), row.optBoolean("dark"))
        }
    }

    @Synchronized fun save(context: Context, rule: FirewallRule) {
        val pkg = rule.packageName
        require(AppTweaks.validPackage(pkg) && pkg != context.packageName && pkg !in AppTweaks.CRITICAL) { "系统关键应用不能加入拦截名单" }
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getApplicationInfo(pkg, 0)
        val uidPackages = pm.getPackagesForUid(info.uid).orEmpty()
        require(uidPackages.size == 1 && info.uid != android.os.Process.myUid()) { "共享系统身份的应用不能单独拦截" }
        val next = rules(context).filterNot { it.packageName == pkg }.toMutableList()
        if (rule.wifi || rule.mobile || rule.dark) next.add(rule)
        require(next.size <= 100) { "最多可保存 100 条拦截规则" }
        val data = JSONArray(next.map { JSONObject().put("package", it.packageName).put("wifi", it.wifi).put("mobile", it.mobile).put("dark", it.dark) })
        check(prefs(context).edit().putString("rules", data.toString()).commit()) { "拦截规则没有保存" }
    }

    fun start(context: Context) {
        check(VpnService.prepare(context) == null) { "请先在手机上授权本地防火墙" }
        ContextCompat.startForegroundService(context, Intent(context, LocalFirewallService::class.java))
    }

    fun stop(context: Context) { context.stopService(Intent(context, LocalFirewallService::class.java)) }

    fun review(context: Context, body: JSONObject): JSONObject {
        return try {
            val action = body.optString("action", "list")
            if (action == "save") {
                val rule = FirewallRule(body.getString("package"), body.optBoolean("wifi"), body.optBoolean("mobile"), body.optBoolean("dark"))
                save(context, rule)
            } else require(action == "list")
            JSONObject().put("ok", true).put("active", state.value.enabled)
                .put("blocked", JSONArray(state.value.blocked.toList()))
                .put("rules", JSONArray(rules(context).map { JSONObject().put("package", it.packageName).put("wifi", it.wifi).put("mobile", it.mobile).put("dark", it.dark) }))
        } catch (_: Exception) { JSONObject().put("ok", false).put("error", "规则未能应用。请核对应用包名和本地 VPN 权限。") }
    }
}

/** Only blocked apps enter this VPN. The tunnel has no upstream socket or forwarding path. */
class LocalFirewallService : VpnService() {
    private val main = Handler(Looper.getMainLooper())
    private var tunnel: ParcelFileDescriptor? = null
    private var reader: Thread? = null
    private var current = emptySet<String>()
    private var manager: ConnectivityManager? = null
    private var started = false
    private val rulesChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "rules") refreshSoon()
    }
    private val refresh = Runnable { if (started) updateTunnel() }

    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshSoon()
        override fun onLost(network: Network) = refreshSoon()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = refreshSoon()
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshSoon()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (!started) {
            val notices = getSystemService(NotificationManager::class.java)
            notices.createNotificationChannel(NotificationChannel("local-firewall", "本地应用防火墙", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 96, Intent(this, LocalFirewallService::class.java).setAction("stop"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startForeground(4520, Notification.Builder(this, "local-firewall")
                .setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle("本地防火墙已开启")
                .setContentText("拦截选定应用的网络流量").setOngoing(true)
                .addAction(Notification.Action.Builder(null, "停止", stop).build()).build())
            val cm = getSystemService(ConnectivityManager::class.java)
            cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), networks)
            manager = cm
            ContextCompat.registerReceiver(this, screen, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            LocalFirewall.prefs(this).registerOnSharedPreferenceChangeListener(rulesChanged)
            started = true
        }
        updateTunnel()
        return START_NOT_STICKY
    }

    private fun refreshSoon() {
        main.removeCallbacks(refresh)
        main.post(refresh)
    }

    private fun updateTunnel() {
        val cm = manager ?: return
        val capabilities = cm.getNetworkCapabilities(cm.activeNetwork)?.takeUnless { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
            ?: cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
                .filter { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
                .singleOrNull()
        val transport = when {
            capabilities == null -> ActiveTransport.Unknown
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> ActiveTransport.Wifi
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> ActiveTransport.Mobile
            else -> ActiveTransport.Other
        }
        val off = !getSystemService(PowerManager::class.java).isInteractive
        val selected = LocalFirewall.rules(this).filter { it.blocks(transport, off) }.map { it.packageName }.toSet()
        if (current == selected) {
            LocalFirewall.report(LocalFirewall.State(enabled = true, blocked = current))
            return
        }
        if (selected.isEmpty()) {
            closeTunnel()
            LocalFirewall.report(LocalFirewall.State(enabled = true))
            return
        }
        val builder = Builder().setSession("Hoshino 本地防火墙").setMtu(1280)
            .addAddress("192.0.2.1", 32).addRoute("0.0.0.0", 0)
            .addAddress("2001:db8::1", 128).addRoute("::", 0).setBlocking(false)
        val installed = selected.filterTo(mutableSetOf()) { name ->
            runCatching {
                @Suppress("DEPRECATION")
                val app = packageManager.getApplicationInfo(name, 0)
                require(packageManager.getPackagesForUid(app.uid).orEmpty().contentEquals(arrayOf(name)))
                builder.addAllowedApplication(name)
            }.isSuccess
        }
        if (installed.isEmpty()) {
            closeTunnel()
            LocalFirewall.report(LocalFirewall.State(enabled = true, problem = "规则中的应用已卸载或不能单独拦截。"))
            return
        }
        val newTunnel = runCatching { builder.establish() }.getOrNull()
        if (newTunnel == null) {
            LocalFirewall.report(LocalFirewall.State(enabled = true, blocked = current, problem = "系统未接受这次 VPN 配置。"))
            return
        }
        closeTunnel()
        tunnel = newTunnel
        current = installed
        reader = Thread {
            val buffer = ByteArray(16 * 1024)
            try {
                val fd = newTunnel.fileDescriptor
                val readiness = android.system.StructPollfd().apply { this.fd = fd; events = android.system.OsConstants.POLLIN.toShort() }
                val indicators = arrayOf(readiness)
                while (!Thread.currentThread().isInterrupted) {
                    if (android.system.Os.poll(indicators, 1000) <= 0) continue
                    if (readiness.revents.toInt() and android.system.OsConstants.POLLIN == 0) break
                    try {
                        if (android.system.Os.read(fd, buffer, 0, buffer.size) <= 0) break
                    } catch (error: android.system.ErrnoException) {
                        if (error.errno != android.system.OsConstants.EAGAIN) break
                    }
                }
            } catch (_: android.system.ErrnoException) { }
            finally { buffer.fill(0) }
        }.apply { name = "Hoshino-local-firewall"; isDaemon = true; start() }
        PhoneConsent.of(this).audit("local firewall blocked=${current.size}")
        LocalFirewall.report(LocalFirewall.State(enabled = true, blocked = current))
    }

    private fun closeTunnel() {
        reader?.interrupt()
        reader = null
        runCatching { tunnel?.close() }
        tunnel = null
        current = emptySet()
    }

    override fun onRevoke() { stopSelf() }

    override fun onDestroy() {
        started = false
        main.removeCallbacks(refresh)
        LocalFirewall.prefs(this).unregisterOnSharedPreferenceChangeListener(rulesChanged)
        runCatching { unregisterReceiver(screen) }
        runCatching { manager?.unregisterNetworkCallback(networks) }
        closeTunnel()
        LocalFirewall.report(LocalFirewall.State())
        super.onDestroy()
    }
}
