package com.zinccast.app.ui.screens

import android.content.Context
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.zinccast.app.core.AdBlocker
import com.zinccast.app.core.AdRules
import com.zinccast.core.WebRequestKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Ties [AdBlocker] to the Browser's WebViews: refuses requests and pop-ups, and hides what is left. */
internal class BrowserAds(private val context: Context, private val blocker: AdBlocker) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val worker = Dispatchers.Default.limitedParallelism(2)
    private val script: String? by lazy {
        runCatching { context.assets.open("zinc_hide_ads.js").bufferedReader().use { it.readText() } }.getOrNull()
    }

    fun destroy() = scope.cancel()

    /** Loads the lists if that is due. Called with every page; costs nothing otherwise. */
    fun pageStarted() = blocker.ensure()

    /** The answer to a refused request, or null to let it through. Background threads. */
    fun refuse(request: WebResourceRequest, pageUrl: String?): WebResourceResponse? {
        if (request.isForMainFrame) return null
        return if (AdRules.refuses(blocker, request.url.toString(), request.requestHeaders.orEmpty(), pageUrl)) refused() else null
    }

    /** Whether [url] is an ad that the page at [openerUrl] opened as a window. */
    fun isPopupAd(url: String, openerUrl: String?): Boolean = blocker.blocks(url, openerUrl, WebRequestKind.POPUP)

    /** An error status, so that the page sees a failed load, as with any ad blocker. */
    fun refused() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))

    /** Before the first page of [w]. [pageUrl]: the page the tab shows, read on the main thread. */
    fun install(w: WebView, pageUrl: () -> String?) {
        coverServiceWorkers()
        val js = script ?: return
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addWebMessageListener(w, "zincHide", setOf("*")) { _, message, sourceOrigin, _, reply ->
                if (message.type == WebMessageCompat.TYPE_STRING) message.data?.let { answer(it, sourceOrigin.toString(), pageUrl(), reply) }
            }
            WebViewCompat.addDocumentStartJavaScript(w, js, setOf("*"))
        }
    }

    /** The message comes from the page's world: anything may stand in it. */
    private fun answer(text: String, origin: String, pageUrl: String?, reply: JavaScriptReplyProxy) {
        if (text.length > MAX_MESSAGE || blocker.leavesAlone(origin)) return
        scope.launch {
            val out = withContext(worker) {
                runCatching {
                    val m = JSONObject(text)
                    if (m.has("u")) {
                        val url = m.getString("u").takeIf { it == origin || it.startsWith("$origin/") } ?: origin
                        val rules = blocker.pageRules(url, pageUrl) ?: return@runCatching null
                        JSONObject().put("page", true).put("hide", JSONArray(rules.hide)).put("e", JSONArray(rules.exceptions)).put("look", rules.lookUp)
                    } else {
                        fun list(k: String) = m.optJSONArray(k)?.let { a -> List(minOf(a.length(), MAX_NAMES)) { a.optString(it) } }.orEmpty()
                        val hide = blocker.hideFor(list("c"), list("i"), list("e"), pageUrl)
                        if (hide.isEmpty()) null else JSONObject().put("hide", JSONArray(hide))
                    }
                }.getOrNull()
            } ?: return@launch
            runCatching { reply.postMessage(out.toString()) } // the frame may be gone
        }
    }

    /** Many sites load through a service worker, whose requests no WebView is asked about. */
    private fun coverServiceWorkers() {
        if (workersCovered) return
        workersCovered = true
        val blocker = blocker
        runCatching {
            ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                    val headers = request.requestHeaders.orEmpty()
                    val page = headers.entries.firstOrNull { it.key.equals("Referer", true) || it.key.equals("Origin", true) }?.value
                    return if (AdRules.refuses(blocker, request.url.toString(), headers, page)) refused() else null
                }
            })
        }
    }

    private companion object {
        const val MAX_MESSAGE = 512 * 1024
        const val MAX_NAMES = 5_000
        /** One for the whole app, and it lives as long as the app. */
        var workersCovered = false
    }
}
