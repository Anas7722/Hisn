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
                  document.querySelectorAll('[data-hisn-bg]').forEach(function(el){
                    el.setAttribute('data-hisn-bg','safe');
                  });
                })();
            """.trimIndent()
        }
        val radius = blurRadiusPx.coerceIn(8, 48)
        val extraVideoRule = if (readingMode) "opacity:0.15 !important;" else ""
        return """
            (function(){
              var css='img:not([data-hisn="safe"]):not([data-hisn="skip"]),video:not([data-hisn="safe"]),[data-hisn-bg="blur"]{filter:blur(${radius}px) grayscale(100%) !important;image-rendering:pixelated !important;transition:filter 100ms ease !important;${extraVideoRule}}';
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
     * - Watches childList, subtree, and src/srcset/data-src/style/class/poster changes.
     * - Resets data-hisn to "blur" immediately whenever an <img> receives a new src (zero flash).
     * - Evaluates data: URLs instead of skipping them (fail-closed when engine hasn't cleared them).
     * - Catches CSS background-image URLs and keeps <video> elements blurred by default.
     * - Skips tiny UI icons (< 32x32) ONLY when img.complete && img.naturalHeight > 0.
     * - Exposes __hisnApplyUrlVerdict(url, state) for targeted updates without full DOM rescans.
     */
    fun buildImageObserverJs(): String = """
        (function(){
          if(window.__hisnObserverInstalled) return;
          window.__hisnObserverInstalled=true;

          var MIN_DIM = 32;

          function isTinyIcon(img){
            if(!img.complete || !(img.naturalHeight > 0)) return false;
            var w = img.naturalWidth || 0;
            var h = img.naturalHeight || 0;
            return (w < MIN_DIM && h < MIN_DIM);
          }

          function extractBgUrl(el){
            if(!el || el.nodeType !== 1 || typeof window.getComputedStyle !== 'function') return '';
            var bg = window.getComputedStyle(el).backgroundImage || '';
            if(!bg || bg === 'none' || bg.indexOf('url(') === -1) return '';
            var m = bg.match(/url\((['"]?)(.*?)\1\)/i);
            return (m && m[2]) ? m[2].trim() : '';
          }

          function applyToImg(img){
            if(!window.HisnShieldBridge) return;
            var src = img.currentSrc || img.getAttribute('src') || img.getAttribute('data-src') || '';
            if(!src){
              img.setAttribute('data-hisn', 'blur');
              return;
            }

            var prevSrc = img.getAttribute('data-hisn-src') || '';
            if(prevSrc !== src){
              img.setAttribute('data-hisn-src', src);
              img.setAttribute('data-hisn', 'blur');
            }

            if(isTinyIcon(img)){
              img.setAttribute('data-hisn', 'skip');
              return;
            }

            // Fail-closed for inline data: images (never skip without explicit safe verdict).
            if(src.indexOf('data:') === 0){
              var dataState = window.HisnShieldBridge.getImageState(src);
              img.setAttribute('data-hisn', (dataState === 'safe') ? 'safe' : 'blur');
              if(dataState === 'unknown' && typeof window.HisnShieldBridge.requestEvaluation === 'function'){
                window.HisnShieldBridge.requestEvaluation(src);
              }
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

          function applyToVideo(video){
            if(!video || video.nodeType !== 1) return;
            // Keep <video> blurred by default while video shield is active.
            video.setAttribute('data-hisn', 'blur');
            var poster = video.getAttribute('poster') || '';
            if(poster && window.HisnShieldBridge){
              video.setAttribute('data-hisn-poster', poster);
              var pState = window.HisnShieldBridge.getImageState(poster);
              if(pState === 'unknown' && typeof window.HisnShieldBridge.requestEvaluation === 'function'){
                window.HisnShieldBridge.requestEvaluation(poster);
              }
            }
          }

          function applyToBg(el){
            if(!window.HisnShieldBridge || !el || el.nodeType !== 1) return;
            var bgUrl = extractBgUrl(el);
            if(!bgUrl){
              if(el.hasAttribute('data-hisn-bg')) el.removeAttribute('data-hisn-bg');
              if(el.hasAttribute('data-hisn-bg-src')) el.removeAttribute('data-hisn-bg-src');
              return;
            }
            var prev = el.getAttribute('data-hisn-bg-src') || '';
            if(prev !== bgUrl){
              el.setAttribute('data-hisn-bg-src', bgUrl);
              el.setAttribute('data-hisn-bg', 'blur');
            }
            if(bgUrl.indexOf('data:') === 0){
              var ds = window.HisnShieldBridge.getImageState(bgUrl);
              el.setAttribute('data-hisn-bg', (ds === 'safe') ? 'safe' : 'blur');
              return;
            }
            var state = window.HisnShieldBridge.getImageState(bgUrl);
            if(state === 'safe'){
              el.setAttribute('data-hisn-bg', 'safe');
            } else {
              el.setAttribute('data-hisn-bg', 'blur');
              if(state === 'unknown' && typeof window.HisnShieldBridge.requestEvaluation === 'function'){
                window.HisnShieldBridge.requestEvaluation(bgUrl);
              }
            }
          }

          window.__hisnApplyUrlVerdict = function(targetUrl, state){
            var next = (state === 'safe') ? 'safe' : 'blur';
            var imgs = document.querySelectorAll('img');
            for(var i=0;i<imgs.length;i++){
              var img = imgs[i];
              var src = img.currentSrc || img.getAttribute('src') || img.getAttribute('data-src') || '';
              if(src === targetUrl){
                img.setAttribute('data-hisn-src', src);
                img.setAttribute('data-hisn', isTinyIcon(img) ? 'skip' : next);
              }
            }
            var bgs = document.querySelectorAll('[data-hisn-bg-src]');
            for(var j=0;j<bgs.length;j++){
              if(bgs[j].getAttribute('data-hisn-bg-src') === targetUrl){
                bgs[j].setAttribute('data-hisn-bg', next);
              }
            }
          };

          document.addEventListener('load', function(e){
            if(!e.target) return;
            if(e.target.tagName === 'IMG'){
              applyToImg(e.target);
            } else if(e.target.tagName === 'VIDEO'){
              applyToVideo(e.target);
            }
          }, true);

          var io = (typeof IntersectionObserver === 'function')
            ? new IntersectionObserver(function(entries){
                for(var i=0;i<entries.length;i++){
                  if(!entries[i].isIntersecting) continue;
                  var t = entries[i].target;
                  if(t.tagName === 'IMG') applyToImg(t);
                  else if(t.tagName === 'VIDEO') applyToVideo(t);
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

          function watchVideo(video){
            applyToVideo(video);
            if(io && !video.__hisnWatched){
              video.__hisnWatched = true;
              io.observe(video);
            }
          }

          window.__hisnApplyVerdicts = function(){
            var imgs = document.querySelectorAll('img');
            for(var i=0;i<imgs.length;i++){
              watchImg(imgs[i]);
            }
            var videos = document.querySelectorAll('video');
            for(var v=0;v<videos.length;v++){
              watchVideo(videos[v]);
            }
            var styled = document.querySelectorAll('[style*="background"]');
            for(var b=0;b<styled.length;b++){
              applyToBg(styled[b]);
            }
          };

          var obs = new MutationObserver(function(mutations){
            for(var i=0;i<mutations.length;i++){
              var m = mutations[i];
              if(m.type === 'attributes' && m.target){
                if(m.target.tagName === 'IMG'){
                  watchImg(m.target);
                } else if(m.target.tagName === 'VIDEO'){
                  watchVideo(m.target);
                } else {
                  applyToBg(m.target);
                }
              } else if(m.type === 'childList'){
                for(var j=0;j<m.addedNodes.length;j++){
                  var node = m.addedNodes[j];
                  if(!node || node.nodeType !== 1) continue;
                  if(node.tagName === 'IMG'){
                    watchImg(node);
                  } else if(node.tagName === 'VIDEO'){
                    watchVideo(node);
                  } else {
                    applyToBg(node);
                    if(node.querySelectorAll){
                      var nestedImgs = node.querySelectorAll('img');
                      for(var k=0;k<nestedImgs.length;k++) watchImg(nestedImgs[k]);
                      var nestedVideos = node.querySelectorAll('video');
                      for(var nv=0;nv<nestedVideos.length;nv++) watchVideo(nestedVideos[nv]);
                      var nestedBg = node.querySelectorAll('[style*="background"]');
                      for(var nb=0;nb<nestedBg.length;nb++) applyToBg(nestedBg[nb]);
                    }
                  }
                }
              }
            }
          });
          obs.observe(document.documentElement, {
            childList: true,
            subtree: true,
            attributes: true,
            attributeFilter: ['src', 'srcset', 'data-src', 'poster', 'style', 'class']
          });
          window.__hisnApplyVerdicts();
          // Periodic lightweight sweep catches SPA/Service-Worker recycled thumbnails.
          window.setInterval(function(){ window.__hisnApplyVerdicts(); }, 1000);
        })();
    """.trimIndent()
}
