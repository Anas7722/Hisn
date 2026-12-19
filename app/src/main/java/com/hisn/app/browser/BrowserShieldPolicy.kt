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
     * Generates the document-level synchronous Blur-by-default stylesheet injector.
     * Inspired by HaramBlur's class/state blur style: every <img> and <video> starts
     * blurred until explicitly marked data-hisn="safe" by our Phase 1 C++20/LiteRT engine.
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
              var css='img:not([data-hisn="safe"]):not([data-hisn="skip"]),video:not([data-hisn="safe"]){filter:blur(${radius}px) !important;transition:filter 100ms ease !important;${extraVideoRule}}';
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
     * Installs a HaramBlur-inspired synchronous DOM observer:
     * - Watches childList, subtree, and src/srcset/data-src attribute changes (lazy-loaded images).
     * - Resets data-hisn to "blur" immediately whenever an <img> receives a new src (zero flash).
     * - Skips tiny UI icons (< 48x48 once loaded) so toolbars stay readable and GPU isn't wasted.
     * - Exposes __hisnApplyUrlVerdict(url, state) for targeted updates without full DOM rescans.
     */
    fun buildImageObserverJs(): String = """
        (function(){
          if(window.__hisnObserverInstalled) return;
          window.__hisnObserverInstalled=true;

          var MIN_DIM = 40;

          function isTinyIcon(img){
            if(!img.complete) return false;
            var w = img.naturalWidth || 0;
            var h = img.naturalHeight || 0;
            if(w === 0 && h === 0) return false;
            return (w < MIN_DIM && h < MIN_DIM);
          }

          function applyToImg(img){
            if(!window.HisnShieldBridge) return;
            var src = img.currentSrc || img.getAttribute('src') || img.getAttribute('data-src') || '';
            if(!src || src.indexOf('data:') === 0) return;

            var prevSrc = img.getAttribute('data-hisn-src') || '';
            if(prevSrc !== src){
              img.setAttribute('data-hisn-src', src);
              img.setAttribute('data-hisn', 'blur');
            }

            if(isTinyIcon(img)){
              img.setAttribute('data-hisn', 'skip');
              return;
            }

            var state = window.HisnShieldBridge.getImageState(src);
            if(state === 'safe'){
              img.setAttribute('data-hisn', 'safe');
            } else {
              img.setAttribute('data-hisn', 'blur');
              if(state === 'unknown' && typeof window.HisnShieldBridge.requestEvaluation === 'function'){
                window.HisnShieldBridge.requestEvaluation(src);
              }
            }
          }

          window.__hisnApplyVerdicts = function(){
            var imgs = document.querySelectorAll('img');
            for(var i=0;i<imgs.length;i++){
              applyToImg(imgs[i]);
            }
          };

          window.__hisnApplyUrlVerdict = function(targetUrl, state){
            var imgs = document.querySelectorAll('img');
            var next = (state === 'safe') ? 'safe' : 'blur';
            for(var i=0;i<imgs.length;i++){
              var img = imgs[i];
              var src = img.currentSrc || img.getAttribute('src') || img.getAttribute('data-src') || '';
              if(src === targetUrl){
                img.setAttribute('data-hisn-src', src);
                img.setAttribute('data-hisn', isTinyIcon(img) ? 'skip' : next);
              }
            }
          };

          document.addEventListener('load', function(e){
            if(e.target && e.target.tagName === 'IMG'){
              applyToImg(e.target);
            }
          }, true);

          var io = (typeof IntersectionObserver === 'function')
            ? new IntersectionObserver(function(entries){
                for(var i=0;i<entries.length;i++){
                  if(entries[i].isIntersecting) applyToImg(entries[i].target);
                }
              }, { rootMargin: '200px' })
            : null;

          function watchImg(img){
            applyToImg(img);
            if(io && !img.__hisnWatched){
              img.__hisnWatched = true;
              io.observe(img);
            }
          }

          window.__hisnApplyVerdicts = function(){
            var imgs = document.querySelectorAll('img');
            for(var i=0;i<imgs.length;i++){
              watchImg(imgs[i]);
            }
          };

          var obs = new MutationObserver(function(mutations){
            for(var i=0;i<mutations.length;i++){
              var m = mutations[i];
              if(m.type === 'attributes' && m.target && m.target.tagName === 'IMG'){
                watchImg(m.target);
              } else if(m.type === 'childList'){
                for(var j=0;j<m.addedNodes.length;j++){
                  var node = m.addedNodes[j];
                  if(!node || node.nodeType !== 1) continue;
                  if(node.tagName === 'IMG'){
                    watchImg(node);
                  } else if(node.querySelectorAll){
                    var nested = node.querySelectorAll('img');
                    for(var k=0;k<nested.length;k++) watchImg(nested[k]);
                  }
                }
              }
            }
          });
          obs.observe(document.documentElement, {
            childList: true,
            subtree: true,
            attributes: true,
            attributeFilter: ['src', 'srcset', 'data-src']
          });
          window.__hisnApplyVerdicts();
          // Periodic lightweight sweep catches SPA/Service-Worker recycled thumbnails.
          window.setInterval(function(){ window.__hisnApplyVerdicts(); }, 1000);
        })();
    """.trimIndent()
}
