package com.relaychat.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import org.json.JSONObject

private const val DIAGRAM_HOST = "diagram.chatdeck.invalid"
private const val DIAGRAM_PAGE = "https://$DIAGRAM_HOST/index.html"
private val ASSET_TYPES = mapOf(
    "/index.html" to "text/html",
    "/diagram.js" to "text/javascript",
    "/mermaid-11.17.2.min.js" to "text/javascript"
)

internal fun canRenderMermaid(source: String): Boolean =
    source.length in 1..10_000 && !source.trimStart().startsWith("---") && "%%{" !in source

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
internal fun MermaidDiagram(source: String, showSource: @Composable () -> Unit) {
    if (!canRenderMermaid(source)) {
        showSource()
        return
    }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    var height by remember(source, dark) { mutableIntStateOf(0) }
    LaunchedEffect(source, dark) {
        delay(8_000)
        if (height == 0) height = -1
    }
    if (height < 0) {
        showSource()
        return
    }
    key(source, dark) {
        AndroidView(
            modifier = Modifier.fillMaxWidth().height((if (height == 0) 48 else height).dp)
                .semantics { contentDescription = "Mermaid diagram" },
            factory = { context ->
                WebView(context).apply {
                    setBackgroundColor(Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    addJavascriptInterface(RenderHeight { height = it }, "DiagramSize")
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                            val url = request.url
                            val mime = ASSET_TYPES[url.path]
                            if (url.scheme == "https" && url.host == DIAGRAM_HOST && url.port == -1 && mime != null) {
                                return WebResourceResponse(mime, "UTF-8", context.assets.open("diagram${url.path}"))
                            }
                            return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), null)
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            if (url == DIAGRAM_PAGE) {
                                view.evaluateJavascript("renderDiagram(${JSONObject.quote(source)}, $dark)", null)
                            }
                        }
                    }
                    loadUrl(DIAGRAM_PAGE)
                }
            },
            onRelease = { view ->
                view.stopLoading()
                view.removeJavascriptInterface("DiagramSize")
                view.destroy()
            }
        )
    }
}

private class RenderHeight(private val report: (Int) -> Unit) {
    @JavascriptInterface
    fun result(value: Int) {
        Handler(Looper.getMainLooper()).post { report(if (value > 0) value.coerceIn(40, 900) else -1) }
    }
}
