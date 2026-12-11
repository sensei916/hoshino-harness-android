package app.hoshino.harness.ui.iui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.util.Base64
import android.view.ViewGroup
import android.widget.FrameLayout
import android.view.View
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.hoshino.harness.R
import java.io.ByteArrayInputStream
import java.security.SecureRandom
import org.json.JSONObject

internal object MiniSandbox {
    const val ORIGIN="https://iui.hoshino.invalid"
    /** Only two bundled scripts are allowed. User HTML is encoded data, never a browser script. */
    fun csp(nonce:String):String {
        require(nonce.matches(Regex("[A-Za-z0-9+/=]{20,48}")))
        return "default-src 'none'; script-src 'nonce-"+nonce+"'; style-src 'unsafe-inline'; img-src 'none'; connect-src 'none'; font-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-src 'none'; child-src 'none'; worker-src 'none'; media-src 'none'; manifest-src 'none'"
    }
    private val scripts=mutableMapOf<Int,String>()
    @Synchronized private fun source(c:Context,id:Int)=scripts.getOrPut(id){c.resources.openRawResource(id).bufferedReader().use{it.readText()}}
    fun page(ctx:Context,input:String,state:String,dark:Boolean):String{
        val data=JSONObject().put("html",input).put("state",JSONObject(state))
        val encoded=Base64.encodeToString(data.toString().toByteArray(),Base64.NO_WRAP)
        val nonce=Base64.encodeToString(ByteArray(18).also(SecureRandom()::nextBytes),Base64.NO_WRAP)
        fun script(id:Int)="<script nonce=\""+nonce+"\">"+source(ctx,id).replace("</script","<\\/script",ignoreCase=true)+"</script>"
        return "<!doctype html><html><head><meta charset=utf-8><meta http-equiv=\"Content-Security-Policy\" content=\""+csp(nonce)+"\"><meta name=viewport content=\"width=device-width, initial-scale=1\"><style>:root{color-scheme:"+(if(dark)"dark" else "light")+"}*{box-sizing:border-box}body{margin:0;padding:8px;font:15px/1.45 sans-serif;background:transparent;color:"+(if(dark)"#efefef" else "#222")+"}canvas,svg{max-width:100%}button,input,select{font:inherit}button{padding:.45em .8em;border-radius:10px}p,h1,h2{margin:.45em 0}</style></head><body data-input=\""+encoded+"\"><main id=view></main>"+script(R.raw.hoshino_iui_acorn)+script(R.raw.hoshino_iui_mini)+"</body></html>"
    }
}
@SuppressLint("SetJavaScriptEnabled")
@Composable internal fun SandboxedMiniAppView(html:String,initialState:String,expanded:Boolean,onAction:(String,JSONObject)->Unit,onSaveState:(JSONObject)->Unit,fallback:String){
    val ctx=LocalContext.current
    val currentAction by rememberUpdatedState(onAction);val currentSave by rememberUpdatedState(onSaveState)
    val dark=app.hoshino.harness.ui.theme.HoshinoTheme.colors.isDark
    var h by remember(html){mutableIntStateOf(184)}
    var failed by remember(html){mutableStateOf(false)}
    val capable=remember{runCatching{WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)}.getOrDefault(false)}
    if(!capable||failed){Note(fallback);return}
    // A changing form/mini state must not reload the page; use it only on creation.
    val startState=remember(html){initialState}
    val body=remember(html,dark){MiniSandbox.page(ctx,html,startState,dark)}
    key(body){
        AndroidView(modifier=Modifier.fillMaxWidth().height(if(expanded)h.coerceIn(184,640).dp else h.coerceIn(108,360).dp),
            factory={context->
                val host=FrameLayout(context)
                var created:WebView?=null
                runCatching {
                    WebView(context).apply{
                    created=this
                    // Some providers only accept this before any other WebView operation.
                    if(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))WebViewCompat.setProfile(this,"hoshino-offline-surfaces")
                    settings.apply{
                        javaScriptEnabled=true;allowFileAccess=false;allowContentAccess=false;blockNetworkLoads=true
                        @Suppress("DEPRECATION") allowFileAccessFromFileURLs=false
                        @Suppress("DEPRECATION") allowUniversalAccessFromFileURLs=false
                        domStorageEnabled=false;databaseEnabled=false;setGeolocationEnabled(false)
                        javaScriptCanOpenWindowsAutomatically=false;setSupportMultipleWindows(false)
                        mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW;cacheMode=WebSettings.LOAD_NO_CACHE
                    }
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    isLongClickable=false;setOnLongClickListener{true};setDownloadListener{_,_,_,_,_->}
                    webViewClient=object:WebViewClient(){
                        override fun shouldOverrideUrlLoading(v:WebView,r:WebResourceRequest)=true
                        @Deprecated("legacy callback") override fun shouldOverrideUrlLoading(v:WebView,url:String)=true
                        override fun shouldInterceptRequest(v:WebView,r:WebResourceRequest)=WebResourceResponse("text/plain","utf-8",403,"Blocked",mapOf("Cache-Control" to "no-store"),ByteArrayInputStream(ByteArray(0)))
                        override fun onRenderProcessGone(v:WebView,d:RenderProcessGoneDetail):Boolean{
                            runCatching{(v.parent as? ViewGroup)?.removeView(v)}
                            runCatching{v.destroy()};failed=true;return true
                        }
                    }
                    webChromeClient=object:WebChromeClient(){
                        override fun onPermissionRequest(request:PermissionRequest){request.deny()}
                        override fun onGeolocationPermissionsShowPrompt(origin:String,callback:GeolocationPermissions.Callback){callback.invoke(origin,false,false)}
                        override fun onShowFileChooser(v:WebView?,c:ValueCallback<Array<Uri>>?,p:FileChooserParams?):Boolean{c?.onReceiveValue(null);return true}
                        override fun onCreateWindow(v:WebView?,dialog:Boolean,user:Boolean,resultMsg:Message?)=false
                        override fun onJsAlert(v:WebView?,url:String?,message:String?,result:JsResult?):Boolean{result?.cancel();return true}
                        override fun onJsConfirm(v:WebView?,url:String?,message:String?,result:JsResult?):Boolean{result?.cancel();return true}
                        override fun onJsPrompt(v:WebView?,url:String?,message:String?,defaultValue:String?,result:JsPromptResult?):Boolean{result?.cancel();return true}
                    }
                    WebViewCompat.addWebMessageListener(this,"hoshinoSurfaceHost",setOf(MiniSandbox.ORIGIN)){_,message,origin,main,_->
                        if(main&&origin.scheme=="https"&&origin.host=="iui.hoshino.invalid"){
                            val raw=runCatching{message.data}.getOrNull()
                            if(raw!=null&&raw.length<=8192)runCatching{
                                val o=JSONObject(raw);when(o.optString("type")){
                                    "height"->h=o.getInt("height").coerceIn(108,600)
                                    "fallback"->failed=true
                                    "action"->{val k=o.getString("key");val p=o.optJSONObject("payload")?:JSONObject().put("value",o.opt("payload"))
                                        if(app.hoshino.harness.core.IntelligentUiModels.id.matches(k)&&p.toString().toByteArray().size<=4096)currentAction(k,p)}
                                    "state"->o.optJSONObject("state")?.takeIf{it.length()<=40&&it.toString().toByteArray().size<=4096}?.let(currentSave)
                                }
                            }
                        }
                    }
                    loadDataWithBaseURL(MiniSandbox.ORIGIN+"/surface",body,"text/html","utf-8",null)
                    }
                }.onSuccess{v->host.addView(v,FrameLayout.LayoutParams(-1,-1))}.onFailure{
                    runCatching{created?.destroy()};failed=true
                }
                host
            },onRelease={host->
                val v=host.getChildAt(0) as? WebView
                host.removeAllViews()
                if(v!=null){
                    runCatching{WebViewCompat.removeWebMessageListener(v,"hoshinoSurfaceHost")};runCatching{v.stopLoading()};runCatching{v.destroy()}
                }
            },update={})
    }
}
