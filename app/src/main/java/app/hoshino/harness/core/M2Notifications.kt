package app.hoshino.harness.core

import android.app.*
import android.content.*
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.*

object M2Notifications {
    private const val CHANNEL = "hoshino-actions"
    private const val APPROVAL_REVIEW_COMPONENT = "app.hoshino.harness.core.ApprovalReviewActivity"
    private const val APPROVAL_ACTION = "app.hoshino.harness.PENDING_APPROVAL"
    internal val ledger = ApprovalSurfaceLedger()
    val approvalChanges = ledger.changes
    private fun manager(context: Context): NotificationManager = context.getSystemService(NotificationManager::class.java).also {
        it.createNotificationChannel(NotificationChannel(CHANNEL,"任务与审批",NotificationManager.IMPORTANCE_DEFAULT))
    }
    private fun open(context: Context) = PendingIntent.getActivity(context,0,Intent(context,app.hoshino.harness.MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    fun post(context: Context,title: String,text: String) { runCatching {
        manager(context).notify(title.hashCode(),Notification.Builder(context,CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title.take(100)).setContentText(text.take(300)).setContentIntent(open(context)).setAutoCancel(true).build())
    } }
    private fun uri(e: ApprovalSurfaceLedger.Entry, verb: String): Uri = Uri.Builder().scheme("hoshino-pending")
        .authority("approval").appendPath(e.token).appendPath(verb).build()
    internal fun parse(intent: Intent, part: String): String? {
        if (intent.action != APPROVAL_ACTION) return null
        val u = intent.data ?: return null
        val p = u.pathSegments
        return if (u.scheme == "hoshino-pending" && u.authority == "approval" && u.query == null && u.fragment == null &&
            p.size == 2 && p[1] == part && p[0].matches(Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"))) p[0] else null
    }
    private fun actions(context: Context,e: ApprovalSurfaceLedger.Entry): ApprovalSurfaceActions {
        fun broadcast(verb: String) = PendingIntent.getBroadcast(context,0,
            Intent(context,M2ActionReceiver::class.java).setAction(APPROVAL_ACTION).setData(uri(e,verb)),PendingIntent.FLAG_IMMUTABLE)
        val review = PendingIntent.getActivity(context,0,
            Intent().setClassName(context, APPROVAL_REVIEW_COMPONENT).setAction(APPROVAL_ACTION).setData(uri(e,"review")),PendingIntent.FLAG_IMMUTABLE)
        return ApprovalSurfaceActions(e.policy.label, review, if (e.policy == SurfacePolicy.PhoneStatus) broadcast("once") else null, broadcast("deny"))
    }
    fun pendingApprovalActions(context: Context): List<ApprovalSurfaceActions> = ledger.recent().map { actions(context,it) }
    internal fun postApproval(context: Context,e: ApprovalSurfaceLedger.Entry) {
        if (ledger.lookup(e.token) == null) return
        val a = actions(context,e)
        val icon = android.R.drawable.ic_dialog_alert
        val public = Notification.Builder(context,CHANNEL).setSmallIcon(icon).setContentTitle("Hoshino 有待处理请求").build()
        val b = Notification.Builder(context,CHANNEL).setSmallIcon(icon).setContentTitle("Hoshino 等待审批").setContentText(a.label)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(public).setContentIntent(a.review)
            .setOnlyAlertOnce(true).setLocalOnly(true).setTimeoutAfter(ApprovalSurfaceLedger.LIFETIME_MS)
        val primary = Notification.Action.Builder(null,if (a.allowOnce == null) "验证并查看" else "允许一次",a.allowOnce ?: a.review)
        val decline = Notification.Action.Builder(null,"拒绝",a.deny)
        if (Build.VERSION.SDK_INT >= 31) { primary.setAuthenticationRequired(true); decline.setAuthenticationRequired(true) }
        b.addAction(primary.build()).addAction(decline.build())
        runCatching { manager(context).notify("approval:"+e.id, 1, b.build()) }
        // A fast UI response between the initial check and posting must not leave an orphan notification.
        if (ledger.lookup(e.token) == null) dismissApproval(context,e)
    }
    internal fun dismissApproval(context: Context,e: ApprovalSurfaceLedger.Entry) {
        ledger.retire(e)
        runCatching { manager(context).cancel("approval:"+e.id,1) }
    }
    internal fun dispatchDecision(context: Context,intent: Intent): Boolean {
        val once = parse(intent,"once")
        val token = once ?: parse(intent,"deny") ?: return false
        return ledger.act(token,once != null) { unlockedForApproval(context) }
    }
    fun dismiss(context: Context,id: String) { manager(context).cancel(id.hashCode()) }
    fun question(context: Context,session: String,id: String,text: String) { val intent=Intent(context,M2ActionReceiver::class.java).setAction("question.$id").putExtra("session",session).putExtra("id",id)
        val reply=PendingIntent.getBroadcast(context,id.hashCode(),intent,PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val action=Notification.Action.Builder(null,"回复",reply).addRemoteInput(RemoteInput.Builder("answer").setLabel("输入回复").build()).build()
        runCatching{manager(context).notify(id.hashCode(),Notification.Builder(context,CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Hoshino 等待输入").setContentText(text.take(300)).setContentIntent(open(context)).addAction(action).build())}
    }
}
class M2ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context,intent: Intent) {
        val id = intent.getStringExtra("id")
        if (id == null || intent.action != "question.$id") { M2Notifications.dispatchDecision(context,intent); return }
        // A mutable remote-input PendingIntent is for answering a question only. It can never approve a tool.
        val session = intent.getStringExtra("session") ?: return
        val reply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence("answer")?.toString() ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch { try { Hoshino.client.answerQuestion(session,id,reply) } finally { pending.finish() } }
    }
}

object M2SafeMode {
    var processStartedAt:Long=android.os.SystemClock.elapsedRealtime();private set
    fun initialize(context:Context){
        processStartedAt=android.os.SystemClock.elapsedRealtime()
        val p=context.getSharedPreferences("hoshino-startup",Context.MODE_PRIVATE)
        if(p.getBoolean("starting",false))p.edit().putInt("failures",p.getInt("failures",0)+1).commit()
        if(p.getInt("failures",0)>=3)p.edit().putBoolean("safe",true).commit()
        p.edit().putBoolean("starting",true).commit()
        val previous=Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler{t,e->p.edit().putBoolean("starting",false).putInt("failures",p.getInt("failures",0)+1).commit();previous?.uncaughtException(t,e)}
    }
    fun ready(context:Context){android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({context.getSharedPreferences("hoshino-startup",Context.MODE_PRIVATE).edit().putBoolean("starting",false).putInt("failures",0).apply()},30000)}
    fun enabled(context:Context)=context.getSharedPreferences("hoshino-startup",Context.MODE_PRIVATE).getBoolean("safe",false)
    fun set(context:Context,enabled:Boolean){context.getSharedPreferences("hoshino-startup",Context.MODE_PRIVATE).edit().putBoolean("safe",enabled).commit()}
    fun recordRunningMemory(context:Context){runCatching{val info=android.os.Debug.MemoryInfo().also{android.os.Debug.getMemoryInfo(it)};val record=org.json.JSONObject().put("at",System.currentTimeMillis()).put("appPssKiB",info.totalPss);val pidFile=java.io.File(context.filesDir,"hoshino/runtime-process.json");if(pidFile.isFile){val pid=org.json.JSONObject(pidFile.readText()).getInt("pid");val status=java.io.File("/proc/$pid/status").readText();record.put("nodeRssKiB",Regex("VmRSS:\\s+(\\d+)").find(status)?.groupValues?.get(1)?.toLongOrNull()?:org.json.JSONObject.NULL)};java.io.File(context.filesDir,"m2-running-memory.json").writeText(record.toString())}}
}
