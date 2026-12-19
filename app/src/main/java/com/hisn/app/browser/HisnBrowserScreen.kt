package com.hisn.app.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import java.io.ByteArrayInputStream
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

    // Stores only compact verdict strings ("safe"/"blur") keyed by request URL in memory.
    // Never logged or persisted.
    val verdictMap = remember { ConcurrentHashMap<String, String>() }

    val webView = remember {
        WebView(context).apply {
            this.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }

            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun getImageState(url: String): String {
                        val s = latestSettings.value
                        if (BrowserShieldPolicy.isDomainExcluded(currentUrl, s.excludedDomains)) {
                            return "safe"
                        }
                        return verdictMap[url] ?: "blur"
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
                        val fetched = fetchImageBytes(reqUrl) ?: return null
                        bytes = fetched.first
                        mime = fetched.second
                    }

                    if (pageExcluded) {
                        verdictMap[reqUrl] = "safe"
                        view?.post {
                            safeCount += 1
                            view.evaluateJavascript(
                                "if(window.__hisnApplyVerdicts){window.__hisnApplyVerdicts();}",
                                null
                            )
                        }
                    } else {
                        // Zero-Leak: keep blurred immediately while evaluating asynchronously
                        // on the single dedicated engine thread that owns the LiteRT OpenCL context.
                        verdictMap[reqUrl] = "blur"
                        engineExecutor.execute {
                            val status = engine.evaluateImageBytes(bytes)
                            val safe = BrowserShieldPolicy.verdictIsSafe(status)
                            verdictMap[reqUrl] = if (safe) "safe" else "blur"
                            view?.post {
                                if (safe) safeCount += 1 else blurredCount += 1
                                cacheHits = engine.cacheHits()
                                cacheMisses = engine.cacheMisses()
                                lastDecisionMs = engine.lastDecisionMs()
                                onStatsChanged()
                                view.evaluateJavascript(
                                    "if(window.__hisnApplyVerdicts){window.__hisnApplyVerdicts();}",
                                    null
                                )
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
                    text = if (settings.readingMode) "وضع القراءة (0 NPU)" else "طمس مبدئي فعّال",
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

private fun fetchImageBytes(urlString: String): Pair<ByteArray, String>? {
    return try {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = 4000
            readTimeout = 4000
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase()
                ?: "image/jpeg"
            if (!contentType.startsWith("image/")) return null
            val bytes = conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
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
