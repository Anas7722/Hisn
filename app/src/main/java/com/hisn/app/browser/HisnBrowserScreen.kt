package com.hisn.app.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.hisn.app.HisnNative
import com.hisn.app.HisnSettingsState
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

private const val MAX_INTERCEPT_IMAGE_BYTES = 8 * 1024 * 1024

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HisnBrowserScreen(
    engine: HisnNative,
    engineExecutor: Executor,
    settings: HisnSettingsState,
    isActiveTab: Boolean,
    onStatsChanged: () -> Unit,
) {
    val context = LocalContext.current
    var urlInput by remember { mutableStateOf(BrowserShieldPolicy.LOCAL_TEST_URL) }
    var currentUrl by remember { mutableStateOf(BrowserShieldPolicy.LOCAL_TEST_URL) }
    var cacheHits by remember { mutableLongStateOf(engine.cacheHits()) }
    var cacheMisses by remember { mutableLongStateOf(engine.cacheMisses()) }
    var lastDecisionMs by remember { mutableFloatStateOf(engine.lastDecisionMs()) }
    var blurredCount by remember { mutableIntStateOf(0) }
    var safeCount by remember { mutableIntStateOf(0) }

    val latestSettings = remember { mutableStateOf(settings) }
    latestSettings.value = settings

    // Compact in-memory verdict map ("safe"/"blur") and de-duplication set for in-flight URLs.
    // Never logged or persisted.
    val verdictMap = remember { ConcurrentHashMap<String, String>() }
    val inFlightUrls = remember { ConcurrentHashMap.newKeySet<String>() }

    val webView = remember {
        WebView(context).apply {
            this.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }

            val cachedUserAgent = this.settings.userAgentString

            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun getImageState(url: String): String {
                        val s = latestSettings.value
                        if (BrowserShieldPolicy.isDomainExcluded(currentUrl, s.excludedDomains)) {
                            return "safe"
                        }
                        return verdictMap[url] ?: "unknown"
                    }

                    @JavascriptInterface
                    fun requestEvaluation(url: String) {
                        if (!url.startsWith("https://") && !url.startsWith("http://")) return
                        if (url.startsWith("https://hisn-test.local/")) return
                        val s = latestSettings.value
                        if (BrowserShieldPolicy.isDomainExcluded(currentUrl, s.excludedDomains) ||
                            BrowserShieldPolicy.isDomainExcluded(url, s.excludedDomains)
                        ) {
                            return
                        }
                        if (!inFlightUrls.add(url)) return
                        verdictMap.putIfAbsent(url, "blur")
                        val webRef = this@apply
                        val pageRef = currentUrl
                        engineExecutor.execute {
                            try {
                                val jsUrl = JSONObject.quote(url)
                                if (!engine.isModelLoaded()) {
                                    // Fail-closed: keep image blurred when engine is not yet initialized.
                                    verdictMap[url] = "blur"
                                    webRef.post {
                                        webRef.evaluateJavascript(
                                            "if(window.__hisnApplyUrlVerdict){window.__hisnApplyUrlVerdict($jsUrl,'blur');}",
                                            null
                                        )
                                    }
                                    return@execute
                                }
                                val fetched = fetchImageBytes(
                                    url,
                                    mapOf(
                                        "User-Agent" to cachedUserAgent,
                                        "Referer" to pageRef,
                                        "Accept" to "image/*"
                                    )
                                )
                                if (fetched == null) {
                                    // Fail-closed: never unblur when fetching fails.
                                    verdictMap[url] = "blur"
                                    webRef.post {
                                        webRef.evaluateJavascript(
                                            "if(window.__hisnApplyUrlVerdict){window.__hisnApplyUrlVerdict($jsUrl,'blur');}",
                                            null
                                        )
                                    }
                                    return@execute
                                }
                                val status = engine.evaluateImageBytes(fetched.first)
                                val safe = engine.isModelLoaded() && BrowserShieldPolicy.verdictIsSafe(status)
                                val nextState = if (safe) "safe" else "blur"
                                verdictMap[url] = nextState
                                webRef.post {
                                    if (safe) safeCount += 1 else blurredCount += 1
                                    cacheHits = engine.cacheHits()
                                    cacheMisses = engine.cacheMisses()
                                    lastDecisionMs = engine.lastDecisionMs()
                                    onStatsChanged()
                                    webRef.evaluateJavascript(
                                        "if(window.__hisnApplyUrlVerdict){window.__hisnApplyUrlVerdict($jsUrl,'$nextState');}",
                                        null
                                    )
                                }
                            } catch (_: Exception) {
                                // Fail-closed on any unexpected error.
                                verdictMap[url] = "blur"
                                val jsUrl = JSONObject.quote(url)
                                webRef.post {
                                    webRef.evaluateJavascript(
                                        "if(window.__hisnApplyUrlVerdict){window.__hisnApplyUrlVerdict($jsUrl,'blur');}",
                                        null
                                    )
                                }
                            } finally {
                                inFlightUrls.remove(url)
                            }
                        }
                    }
                },
                "HisnShieldBridge"
            )

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    val target = url ?: return
                    currentUrl = target
                    urlInput = target
                    val s = latestSettings.value
                    val excluded = BrowserShieldPolicy.isDomainExcluded(target, s.excludedDomains)
                    view?.evaluateJavascript(BrowserShieldPolicy.buildImageObserverJs(), null)
                    view?.evaluateJavascript(
                        BrowserShieldPolicy.buildBlurShieldJs(s.blurRadiusPx, s.readingMode, excluded),
                        null
                    )
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    val s = latestSettings.value
                    val excluded = BrowserShieldPolicy.isDomainExcluded(url, s.excludedDomains)
                    view?.evaluateJavascript(BrowserShieldPolicy.buildImageObserverJs(), null)
                    view?.evaluateJavascript(
                        BrowserShieldPolicy.buildBlurShieldJs(s.blurRadiusPx, s.readingMode, excluded),
                        null
                    )
                    cacheHits = engine.cacheHits()
                    cacheMisses = engine.cacheMisses()
                    lastDecisionMs = engine.lastDecisionMs()
                    onStatsChanged()
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val req = request ?: return null
                    val reqUrl = req.url?.toString() ?: return null

                    // Built-in offline Zero-Leak self-test page.
                    if (reqUrl == BrowserShieldPolicy.LOCAL_TEST_URL) {
                        return WebResourceResponse(
                            "text/html",
                            "UTF-8",
                            ByteArrayInputStream(HisnLocalTestPage.html().toByteArray(Charsets.UTF_8))
                        )
                    }

                    val s = latestSettings.value
                    val pageExcluded = BrowserShieldPolicy.isDomainExcluded(currentUrl, s.excludedDomains) ||
                        BrowserShieldPolicy.isDomainExcluded(reqUrl, s.excludedDomains)
                    val isImage = BrowserShieldPolicy.isLikelyImageRequest(
                        reqUrl,
                        req.requestHeaders["Accept"]
                    )
                    if (!isImage) return null

                    val bytes: ByteArray
                    val mime: String
                    if (reqUrl.startsWith("https://hisn-test.local/img/")) {
                        bytes = HisnLocalTestPage.imageBytesForPath(reqUrl)
                        mime = "image/png"
                    } else {
                        if (pageExcluded) return null
                        val fetched = fetchImageBytes(reqUrl, req.requestHeaders)
                        if (fetched == null) {
                            // Fail-closed: keep DOM element blurred when intercept fetch fails.
                            verdictMap[reqUrl] = "blur"
                            val jsUrl = JSONObject.quote(reqUrl)
                            view?.post {
                                view.evaluateJavascript(
                                    "if(window.__hisnApplyUrlVerdict){window.__hisnApplyUrlVerdict($jsUrl,'blur');}",
                                    null
                                )
                            }
                            return null
                        }
                        bytes = fetched.first
                        mime = fetched.second
                    }

                    if (pageExcluded) {
                        verdictMap[reqUrl] = "safe"
                        view?.post {
                            safeCount += 1
                            val jsUrl = JSONObject.quote(reqUrl)
                            view.evaluateJavascript(
                                "if(window.__hisnApplyUrlVerdict){window.__hisnApplyUrlVerdict($jsUrl,'safe');}",
                                null
                            )
                        }
                    } else if (inFlightUrls.add(reqUrl)) {
                        // HaramBlur-inspired synchronous blur-before-reveal queued onto
                        // our single Phase 1 C++20/LiteRT OpenCL thread (deduplicated per URL).
                        verdictMap.putIfAbsent(reqUrl, "blur")
                        engineExecutor.execute {
                            try {
                                val jsUrl = JSONObject.quote(reqUrl)
                                if (!engine.isModelLoaded()) {
                                    // Fail-closed: keep image blurred when engine is not initialized.
                                    verdictMap[reqUrl] = "blur"
                                    view?.post {
                                        view.evaluateJavascript(
                                            "if(window.__hisnApplyUrlVerdict){window.__hisnApplyUrlVerdict($jsUrl,'blur');}",
                                            null
                                        )
                                    }
                                    return@execute
                                }
                                val status = engine.evaluateImageBytes(bytes)
                                val safe = engine.isModelLoaded() && BrowserShieldPolicy.verdictIsSafe(status)
                                val nextState = if (safe) "safe" else "blur"
                                verdictMap[reqUrl] = nextState
                                view?.post {
                                    if (safe) safeCount += 1 else blurredCount += 1
                                    cacheHits = engine.cacheHits()
                                    cacheMisses = engine.cacheMisses()
                                    lastDecisionMs = engine.lastDecisionMs()
                                    onStatsChanged()
                                    view.evaluateJavascript(
                                        "if(window.__hisnApplyUrlVerdict){window.__hisnApplyUrlVerdict($jsUrl,'$nextState');}",
                                        null
                                    )
                                }
                            } catch (_: Exception) {
                                verdictMap[reqUrl] = "blur"
                                val jsUrl = JSONObject.quote(reqUrl)
                                view?.post {
                                    view.evaluateJavascript(
                                        "if(window.__hisnApplyUrlVerdict){window.__hisnApplyUrlVerdict($jsUrl,'blur');}",
                                        null
                                    )
                                }
                            } finally {
                                inFlightUrls.remove(reqUrl)
                            }
                        }
                    }

                    return WebResourceResponse(
                        mime,
                        null,
                        200,
                        "OK",
                        mapOf(
                            "X-Hisn-Verdict" to (verdictMap[reqUrl] ?: "blur"),
                            "Cache-Control" to "no-store"
                        ),
                        ByteArrayInputStream(bytes)
                    )
                }
            }

            loadUrl(BrowserShieldPolicy.LOCAL_TEST_URL)
        }
    }

    // Respect Android BACK button inside WebView history before exiting the app.
    BackHandler(enabled = isActiveTab && webView.canGoBack()) {
        webView.goBack()
    }

    LaunchedEffect(settings.blurRadiusPx, settings.readingMode, settings.excludedDomains) {
        val excluded = BrowserShieldPolicy.isDomainExcluded(currentUrl, settings.excludedDomains)
        webView.evaluateJavascript(
            BrowserShieldPolicy.buildBlurShieldJs(settings.blurRadiusPx, settings.readingMode, excluded),
            null
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                singleLine = true,
                modifier = Modifier.weight(1f),
                label = { Text("الرابط") }
            )
            Button(onClick = {
                val target = BrowserShieldPolicy.normalizeUserUrl(urlInput)
                currentUrl = target
                webView.loadUrl(target)
            }) {
                Text("انتقال")
            }
            Button(onClick = {
                webView.reload()
            }) {
                Text("تحديث")
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (settings.readingMode) "وضع القراءة (0 NPU)" else "طمس متزامن فعّال",
                    style = MaterialTheme.typography.labelMedium
                )
                Text(
                    text = "كاش: $cacheHits/$cacheMisses | قرار: ${"%.2f".format(lastDecisionMs)}ms",
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }

        Text(
            text = "آمن: $safeCount | مطموس: $blurredCount",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
        )

        AndroidView(
            factory = { webView },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )
    }
}

private fun fetchImageBytes(
    urlString: String,
    requestHeaders: Map<String, String>?
): Pair<ByteArray, String>? {
    return try {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 5000
            instanceFollowRedirects = true
            requestMethod = "GET"
            // Forward browser headers so CDNs (YouTube, Google Images, Wikimedia) return real images.
            requestHeaders?.forEach { (key, value) ->
                if (key.equals("User-Agent", ignoreCase = true) ||
                    key.equals("Referer", ignoreCase = true) ||
                    key.equals("Accept", ignoreCase = true) ||
                    key.equals("Accept-Language", ignoreCase = true)
                ) {
                    setRequestProperty(key, value)
                }
            }
            val cookie = CookieManager.getInstance().getCookie(urlString)
            if (!cookie.isNullOrEmpty()) {
                setRequestProperty("Cookie", cookie)
            }
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase()
                ?: "image/jpeg"
            if (!contentType.startsWith("image/")) return null
            val bytes = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_INTERCEPT_IMAGE_BYTES) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            bytes to contentType
        } finally {
            conn.disconnect()
        }
    } catch (_: Exception) {
        null
    }
}
