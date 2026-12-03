package app.hoshino.harness.core

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.net.URI

internal object BrowserSession {
    private const val LOGIN_PROFILE = "hoshino-browser"

    fun supportsSeparation() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    fun setLoginProfile(view: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) WebViewCompat.setProfile(view, LOGIN_PROFILE)
    }

    fun cookies(view: WebView): CookieManager =
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) WebViewCompat.getProfile(view).cookieManager
        else CookieManager.getInstance()

    private fun prefs(context: Context) = context.getSharedPreferences("web-session", Context.MODE_PRIVATE)

    fun address(text: String): URI? {
        val raw = text.trim()
        if (raw.isEmpty() || raw.length > 8192) return null
        val supplied = if ("://" in raw) raw else "https://$raw"
        val uri = runCatching { URI(supplied) }.getOrNull() ?: return null
        return uri.takeIf { it.scheme.lowercase() in setOf("https", "http") && it.host != null && it.userInfo == null }
    }

    fun origin(uri: URI): String =
        "${uri.scheme.lowercase()}://${uri.host.lowercase()}" + if (uri.port == -1) "" else ":${uri.port}"

    fun last(context: Context): String = prefs(context).getString("last", "").orEmpty()

    fun remember(context: Context, uri: URI) {
        prefs(context).edit().putString("last", (origin(uri) + (uri.rawPath ?: "")).take(1400)).apply()
    }

    fun shares(context: Context, uri: URI): Boolean =
        prefs(context).getStringSet("shared", emptySet()).orEmpty().contains(origin(uri))

    fun setShared(context: Context, uri: URI, shared: Boolean) {
        require(uri.scheme.equals("https", true)) { "只支持为 HTTPS 站点共享登录状态" }
        val options = prefs(context).getStringSet("shared", emptySet()).orEmpty().toMutableSet()
        if (shared) options.add(origin(uri)) else options.remove(origin(uri))
        prefs(context).edit().putStringSet("shared", options).apply()
    }

    @Suppress("SetJavaScriptEnabled")
    fun configure(view: WebView, storage: Boolean) {
        view.settings.javaScriptEnabled = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.settings.domStorageEnabled = storage
        view.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        view.settings.setSupportMultipleWindows(false)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
    }

    fun permitsAgentPage(url: String): Boolean {
        if (address(url) == null) return false
        if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return false
        return supportsSeparation() || CookieManager.getInstance().getCookie(url).isNullOrBlank()
    }
}
