package com.hisn.app.browser

import com.hisn.app.HisnNative
import java.net.URI
import java.util.Locale

/**
 * Pure Kotlin policy helpers for the Phase 2 Zero-Leak embedded browser.
 * No Android UI or Bitmap dependencies; directly unit-testable on JVM.
 */
object BrowserShieldPolicy {

    const val LOCAL_TEST_URL = "https://hisn-test.local/"

    private val imageExtensions = listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".avif")

    fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            URI(url.trim()).host?.lowercase(Locale.ROOT)?.removePrefix("www.")
        } catch (_: Exception) {
            null
        }
    }

    fun isDomainExcluded(url: String?, excludedDomains: Set<String>): Boolean {
        val host = extractHost(url) ?: return false
        return excludedDomains.any { raw ->
            val domain = raw.trim().lowercase(Locale.ROOT).removePrefix("www.")
            domain.isNotEmpty() && (host == domain || host.endsWith(".$domain"))
        }
    }

    fun isLikelyImageRequest(url: String, acceptHeader: String?): Boolean {
        val lowerUrl = url.lowercase(Locale.ROOT)
        if (lowerUrl.startsWith("https://hisn-test.local/img/")) return true
        val accept = acceptHeader?.lowercase(Locale.ROOT).orEmpty()
        if (accept.contains("image/")) return true
        val pathOnly = lowerUrl.substringBefore('?').substringBefore('#')
        return imageExtensions.any { pathOnly.endsWith(it) }
    }

    fun normalizeUserUrl(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return LOCAL_TEST_URL
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower == "about:hisn-test" || lower == "hisn://test") return LOCAL_TEST_URL
        if (lower.startsWith("https://") || lower.startsWith("http://")) return trimmed
        if (lower.startsWith("javascript:") || lower.startsWith("file:") || lower.startsWith("content:")) {
            return LOCAL_TEST_URL
        }
        return "https://$trimmed"
    }

    fun verdictIsSafe(status: Int): Boolean =
        status == HisnNative.STATUS_SAFE_MISS || status == HisnNative.STATUS_SAFE_CACHE_HIT

    fun verdictIsCacheHit(status: Int): Boolean =
        status == HisnNative.STATUS_SAFE_CACHE_HIT || status == HisnNative.STATUS_UNSAFE_CACHE_HIT

    /**
     * Generates the document-level Blur-by-default stylesheet injector.
     * Every <img> and <video> starts blurred until explicitly marked data-hisn="safe".
     */
    fun buildBlurShieldJs(blurRadiusPx: Int, readingMode: Boolean, excluded: Boolean): String {
        if (excluded) {
            return """
                (function(){
                  var s=document.getElementById('hisn-shield-style');
                  if(s) s.remove();
                  document.querySelectorAll('[data-hisn]').forEach(function(el){
                    el.setAttribute('data-hisn','safe');
                  });
                })();
            """.trimIndent()
        }
        val radius = blurRadiusPx.coerceIn(8, 48)
        val extraVideoRule = if (readingMode) "opacity:0.15 !important;" else ""
        return """
            (function(){
              var css='img:not([data-hisn="safe"]),video:not([data-hisn="safe"]){filter:blur(${radius}px) !important;transition:filter 120ms ease;${extraVideoRule}}';
              var s=document.getElementById('hisn-shield-style');
              if(!s){
                s=document.createElement('style');
                s.id='hisn-shield-style';
                (document.head||document.documentElement).appendChild(s);
              }
              s.textContent=css;
              if(typeof window.__hisnApplyVerdicts==='function'){ window.__hisnApplyVerdicts(); }
            })();
        """.trimIndent()
    }

    /**
     * Installs a minimal DOM observer that queries the local bridge for each image verdict.
     * Only images explicitly marked SAFE are unblurred; everything else stays blurred.
     */
    fun buildImageObserverJs(): String = """
        (function(){
          if(window.__hisnObserverInstalled) return;
          window.__hisnObserverInstalled=true;
          window.__hisnApplyVerdicts=function(){
            if(!window.HisnShieldBridge) return;
            var imgs=document.querySelectorAll('img');
            for(var i=0;i<imgs.length;i++){
              var img=imgs[i];
              var src=img.currentSrc||img.src||'';
              if(!src) continue;
              var state=window.HisnShieldBridge.getImageState(src);
              if(state==='safe'){ img.setAttribute('data-hisn','safe'); }
              else { img.setAttribute('data-hisn','blur'); }
            }
          };
          var obs=new MutationObserver(function(){ window.__hisnApplyVerdicts(); });
          obs.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['src']});
          window.__hisnApplyVerdicts();
        })();
    """.trimIndent()
}
