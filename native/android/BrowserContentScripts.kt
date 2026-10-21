package dev.omniflow.omniflow

/**
 * Small, versioned scripts run only inside the already opened WebView.
 * No JavascriptInterface, remote script fetch, hidden form capture,
 * network posting or page text persistence.
 */
internal object BrowserContentScripts {
    /** Optional cosmetic rules; avoid blanket ad/aside/header selectors. */
    val cosmeticCss: String = """
        (function () {
          try {
            if (document.getElementById('omniflow-b2-cosmetic')) return;
            var root = document.head || document.documentElement;
            if (!root) return;
            var style = document.createElement('style');
            style.id = 'omniflow-b2-cosmetic';
            style.textContent = [
              '[data-ad-slot]', '[data-ad-unit]',
              '[id^="google_ads_"]', '[id^="div-gpt-ad-"]',
              '[class~="ad-banner"]', '[class~="advertisement"]',
              '[class~="adsbygoogle"]', '[class~="ad-container"]',
              'iframe[src*="doubleclick.net"]',
              'iframe[src*="googlesyndication.com"]',
              'iframe[src*="amazon-adsystem.com"]'
            ].join(',') + ' { display:none !important; }';
            root.appendChild(style);
          } catch (e) { /* never break the host page */ }
        })();
    """.trimIndent()

    /**
     * User-triggered extraction of visible prose from article, main, or
     * conversation/feed regions. Return JSON text to the native caller.
     * Every rendered character goes to a TextView, never loadDataWithBaseURL.
     */
    val extractReaderText: String = """
        (function () {
          try {
            var candidates = document.querySelectorAll(
              'article,[role="article"],main,[role="main"],' +
              '[role="log"],[role="feed"],.post-content,.entry-content');
            var source = document.body;
            var bestScore = 0;
            for (var i = 0; i < candidates.length && i < 150; i++) {
              var el = candidates[i];
              var length = (el.innerText || el.textContent || '').length;
              var blocks = el.querySelectorAll('p,li,blockquote,pre').length;
              var score = Math.min(length, 200000) + blocks * 30;
              if (score > bestScore) { bestScore = score; source = el; }
            }
            if (!source) return JSON.stringify({error:'页面尚未加载内容'});
            var copy = source.cloneNode(true);
            var noise = copy.querySelectorAll(
              'script,style,noscript,nav,footer,header,form,input,textarea,' +
              'button,iframe,svg,[hidden],[aria-hidden="true"],' +
              '[role="navigation"],[role="complementary"],' +
              '.adsbygoogle,.advertisement,.ad-banner,[data-ad-slot]');
            for (var j = noise.length - 1; j >= 0; j--) noise[j].remove();
            var blocks = copy.querySelectorAll(
              'h1,h2,h3,h4,p,li,blockquote,pre,figcaption,[role="listitem"]');
            var paragraphs = [];
            var total = 0;
            for (var k = 0; k < blocks.length && k < 600; k++) {
              var part = (blocks[k].textContent || '')
                .replace(/[\t\r ]+/g,' ').replace(/\n{3,}/g,'\n\n').trim();
              if (!part || part.length < 2) continue;
              if (paragraphs.length && paragraphs[paragraphs.length - 1] === part) continue;
              if (total + part.length > 100000) break;
              paragraphs.push(part);
              total += part.length;
            }
            var text = paragraphs.join('\n\n');
            if (text.length < 40) {
              text = (copy.textContent || '').replace(/[\t\r ]+/g,' ')
                .replace(/\n{3,}/g,'\n\n').trim().slice(0,100000);
            }
            if (text.length < 40) {
              return JSON.stringify({error:'未找到足够的正文或对话内容'});
            }
            return JSON.stringify({
              title: (document.title || '').slice(0,300),
              text: text
            });
          } catch (error) {
            return JSON.stringify({error:'提取正文失败'});
          }
        })();
    """.trimIndent()
}
