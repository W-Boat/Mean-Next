package io.github.wboat.mean.next.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.View
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import android.widget.FrameLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.wboat.mean.next.ai.HtmlCard
import io.github.wboat.mean.next.ai.CardResources
import java.io.ByteArrayInputStream

/** The only executable content is in an opaque sandboxed srcdoc. No JS bridge or host data. */
@SuppressLint("SetJavaScriptEnabled")
private fun viewer(context: Context, card: HtmlCard, network: Boolean, failed: () -> Unit) = WebView(context).apply {
    isSaveEnabled = false
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
    setBackgroundColor(Color.TRANSPARENT)
    settings.apply {
        allowFileAccess = false
        allowContentAccess = false
        blockNetworkLoads = !network
        blockNetworkImage = !network
        domStorageEnabled = false
        cacheMode = WebSettings.LOAD_NO_CACHE
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setGeolocationEnabled(false)
        setSupportMultipleWindows(true)
        javaScriptCanOpenWindowsAutomatically = false
        mediaPlaybackRequiresUserGesture = true
        javaScriptEnabled = true
    }
    setDownloadListener { _, _, _, _, _ -> }
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (request.url.scheme == "data" || request.url.toString() == "about:srcdoc") return null
            if (network && !request.isForMainFrame && request.method == "GET" && request.url.scheme == "https") {
                try {
                    val resource = CardResources.load(request.url.toString())
                    if (resource != null) {
                        val body = resource.body
                        val mime = body.contentType()?.toString()?.substringBefore(';') ?: "application/octet-stream"
                        return WebResourceResponse(mime, body.contentType()?.charset()?.name(), 200, "OK",
                            mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-store"), body.byteStream())
                    }
                } catch (_: Exception) { /* A missing resource must not discard the whole page. */ }
            }
            return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            failed()
            return true
        }
    }
    webChromeClient = object : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
            callback.invoke(origin, false, false)
        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<android.net.Uri>>, params: FileChooserParams) = false
        override fun onConsoleMessage(message: ConsoleMessage) = true
    }
    loadData(android.util.Base64.encodeToString(card.page.toByteArray(), android.util.Base64.NO_WRAP), "text/html", "base64")
}

@Composable internal fun InteractiveHtml(card: HtmlCard, visible: Boolean, network: Boolean, modifier: Modifier, onError: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val failed by rememberUpdatedState(onError)
    var mounted by remember(card) { mutableStateOf(visible) }
    LaunchedEffect(visible) { if (visible) mounted = true }
    if (!mounted) return
    var foreground by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val active = visible && foreground
    key(card, network) {
    AndroidView(factory = { context ->
        FrameLayout(context).apply {
            try {
                addView(viewer(context, card, network && card.external) {
                    val view = getChildAt(0) as? WebView
                    removeAllViews()
                    view?.destroy()
                    failed()
                }, -1, -1)
            } catch (_: RuntimeException) { post { failed() } }
        }
    }, modifier = if (visible) modifier.testTag("html-view") else Modifier.size(0.dp),
        onReset = null, onRelease = {
            val view = it.getChildAt(0) as? WebView
            it.removeAllViews()
            view?.destroy()
        }, update = {
            val view = it.getChildAt(0) as? WebView
            if (view != null && it.tag != active) {
                it.tag = active
                if (active) view.onResume() else { view.clearFocus(); view.onPause() }
            }
            it.importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            it.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        })
    }
}
