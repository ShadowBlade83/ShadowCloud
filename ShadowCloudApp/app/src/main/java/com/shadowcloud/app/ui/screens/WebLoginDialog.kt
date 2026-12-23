package com.shadowcloud.app.ui.screens

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Message
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.shadowcloud.app.network.SoundCloudClient

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebLoginDialog(
    proxyUrl: String?,
    deviceId: String,
    onAuthCodeCaptured: (code: String, codeVerifier: String) -> Unit,
    onTokenCaptured: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var loading by remember { mutableStateOf(true) }
    var progress by remember { mutableIntStateOf(0) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var captured by remember { mutableStateOf(false) }
    var popupWebView by remember { mutableStateOf<WebView?>(null) }

    val pkce = remember { SoundCloudClient.generatePkcePair() }
    val authUrl = remember(deviceId, pkce) {
        SoundCloudClient.buildPkceAuthUrl(
            codeChallenge = pkce.challenge,
            deviceId = deviceId.ifBlank { java.util.UUID.randomUUID().toString() }
        )
    }

    // Route SoundCloud traffic through our local DPI bypass proxy while letting Google OAuth go direct.
    DisposableEffect(proxyUrl) {
        if (!proxyUrl.isNullOrBlank() && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            val config = ProxyConfig.Builder()
                .addProxyRule(proxyUrl)
                .addBypassRule("<-loopback>")
                .addBypassRule("*.google.com")
                .addBypassRule("*.gstatic.com")
                .addBypassRule("*.googleapis.com")
                .addBypassRule("*.googleusercontent.com")
                .addDirect()
                .build()
            ProxyController.getInstance().setProxyOverride(config, { it.run() }, {})
        }
        onDispose {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().clearProxyOverride({ it.run() }, {})
            }
        }
    }

    fun configureWebView(wv: WebView) {
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Strip "; wv" so Google Sign-In doesn't reject the embedded WebView with a blank page.
            userAgentString = userAgentString.replace("; wv", "")
        }
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(wv, true)
    }

    fun handleRedirectUrl(url: String?): Boolean {
        if (captured || url.isNullOrBlank()) return false
        if (url.startsWith(SoundCloudClient.REDIRECT_URI)) {
            val code = Uri.parse(url).getQueryParameter("code")
            if (!code.isNullOrBlank()) {
                captured = true
                onAuthCodeCaptured(code, pkce.verifier)
                return true
            }
        }
        return false
    }

    fun checkCookies(url: String?) {
        if (captured) return
        val cookieManager = CookieManager.getInstance()
        val cookies = cookieManager.getCookie("https://soundcloud.com").orEmpty() +
            ";" + cookieManager.getCookie("https://secure.soundcloud.com").orEmpty() +
            ";" + cookieManager.getCookie(url ?: "").orEmpty()
        val oauthPart = cookies.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("oauth_token=") }
            ?.removePrefix("oauth_token=")
            ?.trim()
        val cleaned = oauthPart?.let { SoundCloudClient.cleanToken(it) }
        if (!cleaned.isNullOrBlank()) {
            captured = true
            onTokenCaptured(cleaned)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                TopAppBar(
                    title = {
                        Text(if (popupWebView != null) "Подтверждение входа" else "Вход в SoundCloud (OAuth 2.0)")
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            if (popupWebView != null) {
                                popupWebView?.destroy()
                                popupWebView = null
                            } else {
                                onDismiss()
                            }
                        }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close")
                        }
                    }
                )
                if (loading && progress < 100) {
                    LinearProgressIndicator(
                        progress = { (progress / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (errorText != null) {
                    Text(
                        text = errorText!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    // Main SoundCloud OAuth WebView
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                configureWebView(this)
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        progress = newProgress
                                        loading = newProgress < 100
                                    }

                                    override fun onCreateWindow(
                                        view: WebView?,
                                        isDialog: Boolean,
                                        isUserGesture: Boolean,
                                        resultMsg: Message?
                                    ): Boolean {
                                        val popup = WebView(ctx).apply {
                                            configureWebView(this)
                                            webChromeClient = object : WebChromeClient() {
                                                override fun onCloseWindow(window: WebView?) {
                                                    window?.destroy()
                                                    popupWebView = null
                                                }
                                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                                    progress = newProgress
                                                    loading = newProgress < 100
                                                }
                                            }
                                            webViewClient = object : WebViewClient() {
                                                override fun onPageFinished(v: WebView?, url: String?) {
                                                    loading = false
                                                    handleRedirectUrl(url)
                                                    checkCookies(url)
                                                }

                                                override fun shouldOverrideUrlLoading(
                                                    v: WebView?,
                                                    request: WebResourceRequest?
                                                ): Boolean {
                                                    val target = request?.url?.toString()
                                                    if (handleRedirectUrl(target)) {
                                                        popupWebView?.destroy()
                                                        popupWebView = null
                                                        return true
                                                    }
                                                    checkCookies(target)
                                                    return false
                                                }
                                            }
                                        }
                                        popupWebView = popup
                                        val transport = resultMsg?.obj as? WebView.WebViewTransport
                                        transport?.webView = popup
                                        resultMsg?.sendToTarget()
                                        return true
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        loading = false
                                        errorText = null
                                        handleRedirectUrl(url)
                                        checkCookies(url)
                                    }

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val url = request?.url?.toString()
                                        if (handleRedirectUrl(url)) return true
                                        checkCookies(url)
                                        return false
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            errorText = "Ошибка загрузки: ${error?.description}"
                                        }
                                    }
                                }
                                loadUrl(authUrl)
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Overlay popup WebView for Google / Apple / Facebook OAuth windows
                    popupWebView?.let { popup ->
                        AndroidView(
                            factory = { popup },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}
