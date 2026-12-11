package app.hoshino.harness.ui.chat

import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.ApprovalSurfaceLedger
import app.hoshino.harness.core.M2Notifications
import app.hoshino.harness.core.unlockedForApproval

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HoshinoTheme

/** Exact original in-app approval card, never a background grant or a JSON/Intent describing an action to execute. */
class ApprovalReviewActivity : ComponentActivity() {
    private var entry: ApprovalSurfaceLedger.Entry? = null
    private var verifying: ApprovalSurfaceLedger.Entry? = null
    private var signal: CancellationSignal? = null
    private var message by mutableStateOf("")
    private val legacyCredential = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // A reinstantiated Activity after kill/rotation has no verification in flight. Never restore authorization.
        val e = verifying ?: return@registerForActivityResult
        if (it.resultCode == Activity.RESULT_OK) verified(e) else cancelled()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = true
        val token = M2Notifications.parse(intent,"review")
        val e = token?.let { M2Notifications.ledger.lookup(it) }
        if (e == null || !unlockedForApproval(this)) { finish(); return }
        entry = e
        setContent {
            val update by M2Notifications.approvalChanges.collectAsState()
            LaunchedEffect(update) { if (M2Notifications.ledger.lookup(e.token) !== e) finish() }
            HoshinoTheme {
                Surface(modifier=Modifier.fillMaxSize(),color=HoshinoTheme.colors.bg) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        Text("确认本次请求",style=MaterialTheme.typography.headlineSmall,color=HoshinoTheme.colors.text)
                        Text("仅限这一条请求。允许前需要验证本机身份。",color=HoshinoTheme.colors.text2)
                        ApprovalInline(e.card.copy(oneShot=true)) { id,decision ->
                            if (id == e.id && M2Notifications.ledger.lookup(e.token) === e && unlockedForApproval(this@ApprovalReviewActivity)) {
                                when(decision) {
                                    ApprovalDecision.Deny -> { M2Notifications.ledger.act(e.token,false) { unlockedForApproval(this@ApprovalReviewActivity) }; finish() }
                                    ApprovalDecision.AllowOnce -> verify(e)
                                    ApprovalDecision.AllowSession -> Unit
                                }
                            }
                        }
                        // Show the redacted review text without additional layout truncation.
                        if (e.card.detail.isNotBlank()) {
                            Text("请求详情",style=MaterialTheme.typography.titleSmall,color=HoshinoTheme.colors.text)
                            Text(e.card.detail,color=HoshinoTheme.colors.text2)
                            if (e.card.detail.length >= 12_000 || e.card.command.length >= 12_000)
                                Text("内容较长，部分信息可能已截断。请核对后再继续。",color=HoshinoTheme.colors.text2)
                        }
                        if (message.isNotEmpty()) Text(message,color=HoshinoTheme.colors.text)
                    }
                }
            }
        }
    }
    private fun verify(e: ApprovalSurfaceLedger.Entry) {
        if (verifying != null || !hasWindowFocus() || !unlockedForApproval(this) || M2Notifications.ledger.lookup(e.token) !== e) return
        val gate = getSystemService(KeyguardManager::class.java)
        if (gate?.isDeviceSecure != true) { message="本机未设置可用的锁屏凭据，本次请求未获批准。"; return }
        verifying = e
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val prompt = BiometricPrompt.Builder(this).setTitle("仅允许这一次")
                    .setSubtitle("验证身份以批准当前显示的 Hoshino 请求")
                    .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL).build()
                val cancel = CancellationSignal().also { signal=it }
                prompt.authenticate(cancel,mainExecutor,object: BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { verified(e) }
                    override fun onAuthenticationError(code: Int, error: CharSequence) { if (verifying === e) cancelled() }
                })
            } else {
                @Suppress("DEPRECATION")
                val prompt=gate.createConfirmDeviceCredentialIntent("仅允许这一次","批准当前显示的 Hoshino 请求")
                if (prompt == null) cancelled() else legacyCredential.launch(prompt)
            }
        } catch (_: RuntimeException) { cancelled() }
    }
    private fun verified(e: ApprovalSurfaceLedger.Entry) {
        if (verifying !== e || entry !== e || isFinishing || isDestroyed) return
        verifying=null; signal=null
        M2Notifications.ledger.verifiedOnce(e) { unlockedForApproval(this) }
        finish()
    }
    private fun cancelled() {
        verifying=null; signal=null
        message="未完成设备验证，本次请求没有获准。"
    }
    override fun onDestroy() {
        verifying=null; entry=null; signal?.cancel(); signal=null
        super.onDestroy()
    }
}
