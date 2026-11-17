package dev.omniflow.omniflow

import org.json.JSONArray

/** Page navigation entries, deliberately separate from observed media requests and their probe budget. */
internal class BrowserMediaPageLinks {
    private var epoch = 0L
    private var page = ""
    private var entries = emptyList<MediaSniffer.Candidate>()

    fun reset(pageUrl: String, generation: Long) {
        epoch = generation
        page = MediaSniffer.safeHttpUrl(pageUrl).orEmpty()
        entries = emptyList()
    }

    /** A link never registers frame ownership, supplies request headers, or becomes a media GET. */
    fun replace(rows: JSONArray, generation: Long, ownedDocument: (String) -> String?) {
        if (generation != epoch || page.isEmpty()) return
        val next = linkedMapOf<String, MediaSniffer.Candidate>()
        for (index in 0 until minOf(rows.length(), MAX_LINKS)) {
            val row = rows.optJSONObject(index) ?: continue
            val resource = BrowserDynamicMediaSources.resource(row.optString("url")) ?: continue
            val document = ownedDocument(row.optString("documentUrl"))?.let(MediaSniffer::safeHttpUrl) ?: continue
            if (resource.url == document || resource.url in next) continue
            val title = row.optString("title").filter { it >= ' ' && it != '\u007f' }.trim().take(160)
            next[resource.url] = MediaSniffer.Candidate(
                url = resource.url, kind = "PAGE", source = MediaSniffer.Source.DOM,
                evidence = "页面中的音视频文件链接；打开预览后再识别实际播放地址",
                status = MediaSniffer.Status.WEB_ONLY, pageUrl = page,
                contextIdentity = "page-link:" + MediaRequestContext.sha256(document),
                pageGeneration = epoch, title = title, titleFromMedia = title.isNotEmpty(),
                playbackBlocked = true, sourceDocumentUrl = document
            )
        }
        entries = next.values.toList()
    }

    /** An actually playable exact URL takes precedence, without equating unrelated preview/media URLs. */
    fun snapshot(actualResources: List<MediaSniffer.Candidate> = emptyList()): List<MediaSniffer.Candidate> {
        val observed = actualResources.filter { it.pageGeneration == epoch && it.canTryPlayback }.map { it.url }.toSet()
        return entries.filter { it.url !in observed }
    }

    fun candidate(id: String, generation: Long): MediaSniffer.Candidate? =
        if (generation == epoch) entries.firstOrNull { it.id == id } else null

    companion object {
        const val MAX_LINKS = 40
        const val MAX_SCAN_JSON_BYTES = 32 * 1024

        /** Fresh bounded DOM reads only. Links are preview/navigation hints, never fetched or rewritten. */
        val SCAN_JS = """
            (function() {
              var found = [], seen = Object.create(null), inspected = 0, frames = 0, bytes = 2;
              function http(raw, base) {
                try {
                  var url = new URL(raw, base);
                  url.hash = '';
                  return (url.protocol === 'http:' || url.protocol === 'https:') &&
                    !url.username && !url.password && url.href.length <= 2048 ? url.href : '';
                } catch (_) { return ''; }
              }
              function documentUrl(doc, parent) {
                try {
                  var raw = doc.defaultView.location.href || doc.URL || doc.documentURI || '';
                  return /^about:(blank|srcdoc)(#.*)?$/i.test(raw) ? parent : http(raw);
                } catch (_) { return ''; }
              }
              function utf8Bytes(value) {
                var size = 0;
                for (var n = 0; n < value.length; n++) {
                  var c = value.charCodeAt(n);
                  size += c < 128 ? 1 : c < 2048 ? 2 : 3;
                }
                return size;
              }
              function scan(doc, parent, depth) {
                var source = documentUrl(doc, parent), links;
                if (!source) return;
                try { links = doc.querySelectorAll('a[href]'); } catch (_) { links = []; }
                for (var i = 0; i < links.length && inspected < 240 && found.length < 40; i++, inspected++) {
                  try {
                    var link = links[i], raw = link.href || link.getAttribute('href');
                    if (!raw || raw.length > 2048) continue;
                    var url = http(raw, doc.baseURI);
                    if (!url || url === source || seen[url]) continue;
                    var path = decodeURIComponent(new URL(url).pathname);
                    if (!/\.(mp3|m4a|aac|ogg|oga|wav|flac|opus|mp4|m4v|webm|m3u8|mpd)$/i.test(path)) continue;
                    var named = link.querySelector && link.querySelector('[title]');
                    var title = link.getAttribute('title') || link.getAttribute('aria-label') ||
                      (named && named.getAttribute('title')) || link.textContent || '';
                    var row = {url: url, title: title.replace(/[\x00-\x1f\x7f]/g, ' ').trim().substring(0, 160), documentUrl: source};
                    var cost = utf8Bytes(JSON.stringify(row)) + 1;
                    if (bytes + cost > 32768) continue;
                    seen[url] = true; found.push(row); bytes += cost;
                  } catch (_) {}
                }
                if (depth >= 2 || frames >= 4 || inspected >= 240 || found.length >= 40) return;
                var children;
                try { children = doc.querySelectorAll('iframe'); } catch (_) { return; }
                for (var j = 0; j < children.length && frames < 4; j++) {
                  frames++;
                  try {
                    var child = children[j].contentDocument;
                    if (child && child.defaultView.location.origin === document.defaultView.location.origin)
                      scan(child, source, depth + 1);
                  } catch (_) {}
                }
              }
              scan(document, '', 0);
              return JSON.stringify(found);
            })()
        """.trimIndent()
    }
}
