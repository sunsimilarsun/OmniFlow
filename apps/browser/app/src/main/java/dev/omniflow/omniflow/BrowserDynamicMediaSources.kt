package dev.omniflow.omniflow

/** Passive resource history is a hint, never proof of playback, format, or a blob relationship. */
object BrowserDynamicMediaSources {
    const val MAX_RESOURCE_ENTRIES = 240
    const val MAX_RESOURCE_ROWS = 24
    const val MAX_SCAN_JSON_BYTES = 64 * 1024
    const val MAX_NON_GET_URLS = 120
    const val MAX_HISTORY_RESOURCES = 120

    data class Resource(val url: String, val kind: String)

    /** Deliberately narrower than request observation: no method or MIME is available here. */
    fun resource(raw: String): Resource? {
        val uri = MediaSniffer.httpUri(raw) ?: return null
        val extension = MediaSniffer.pathExtension(uri)
        if (MediaSniffer.isFragmentExtension(extension)) return null
        // Neither query parameters nor extensionless manifest/API paths prove a safe media file.
        val kind = MediaSniffer.kindForExtension(extension) ?: return null
        return Resource(raw.substringBefore('#'), kind)
    }

    /**
     * Fresh snapshots only; no hooks, bridge, response access, buffer changes or retained page state.
     * DOM rows precede optional resource-history rows, so hints never displace media elements.
     * The UTF-8 bound includes serialized rows and JSON separators, not just URL characters.
     */
    val SCAN_JS = """
        (function() {
          var found = [], costs = [], seen = Object.create(null), docs = [], inspected = 0, frames = 0;
          var bytes = 2, entriesRead = 0, resourceRows = 0;
          function utf8Bytes(value) {
            var size = 0;
            for (var n = 0; n < value.length; n++) {
              var c = value.charCodeAt(n);
              size += c < 128 ? 1 : c < 2048 ? 2 : 3;
            }
            return size;
          }
          function add(row) {
            if (Object.prototype.hasOwnProperty.call(seen, row.url)) {
              if (row.hint === 'protected') found[seen[row.url]].hint = 'protected';
              return false;
            }
            // Reserve space for a later protected-hint upgrade of a duplicate DOM URL.
            var cost = utf8Bytes(JSON.stringify(row)) + 17;
            while (found.length >= 40 || bytes + cost > 65536) {
              if (row.hint !== 'protected') return false;
              var replace = -1;
              for (var p = found.length - 1; p >= 0; p--) {
                if (found[p].hint !== 'protected') { replace = p; break; }
              }
              if (replace < 0) return false;
              bytes -= costs[replace];
              found.splice(replace, 1); costs.splice(replace, 1);
              seen = Object.create(null);
              for (var s = 0; s < found.length; s++) seen[found[s].url] = s;
            }
            seen[row.url] = found.length;
            found.push(row);
            costs.push(cost);
            bytes += cost;
            return true;
          }
          function scan(doc, depth) {
            docs.push(doc);
            var nodes = doc.querySelectorAll('video,audio,source');
            for (var i = 0; i < nodes.length && inspected < 120; i++, inspected++) {
              var el = nodes[i];
              var raw = el.currentSrc || el.src || el.getAttribute('src');
              if (!raw) continue;
              try {
                var parsed = new URL(raw, doc.baseURI);
                if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:' && parsed.protocol !== 'blob:') continue;
                var href = parsed.href;
                if (href.length > 2048 || parsed.username || parsed.password) continue;
                var type = (el.getAttribute('type') || '').toLowerCase();
                var protectedMedia = !!el.mediaKeys || !!(el.parentElement && el.parentElement.mediaKeys);
                var hint = protectedMedia ? 'protected' : parsed.protocol === 'blob:' ? 'blob' :
                  type.indexOf('mpegurl') >= 0 ? 'hls' : type.indexOf('dash+xml') >= 0 ? 'dash' :
                  (el.tagName.toLowerCase() === 'audio' ? 'audio' :
                    (el.tagName.toLowerCase() === 'source' ? 'source' : 'video'));
                var owner = el.tagName.toLowerCase() === 'source' ? el.parentElement : el;
                var title = el.getAttribute('title') || el.getAttribute('aria-label') ||
                  (owner && (owner.getAttribute('title') || owner.getAttribute('aria-label'))) || '';
                add({url: href, hint: hint, source: 'dom', title: title.substring(0, 160),
                  width: owner && owner.videoWidth || 0, height: owner && owner.videoHeight || 0});
              } catch (_) {}
            }
            if (depth < 2 && frames < 4) {
              var children = doc.querySelectorAll('iframe');
              for (var j = 0; j < children.length && frames < 4; j++) {
                frames++;
                try {
                  var child = children[j].contentDocument;
                  if (child && child.defaultView.location.origin === document.defaultView.location.origin)
                    scan(child, depth + 1);
                } catch (_) {}
              }
            }
          }
          function resources(doc) {
            try {
              var perf = doc.defaultView && doc.defaultView.performance;
              if (!perf || typeof perf.getEntriesByType !== 'function') return;
              var records = perf.getEntriesByType('resource');
              // Prefer recent evidence. Reading history never clears or increases the page's buffer.
              for (var r = records.length - 1; r >= 0 && entriesRead < 240 && resourceRows < 24 && found.length < 40; r--) {
                entriesRead++;
                var raw = records[r].name;
                if (typeof raw !== 'string' || raw.length > 2048) continue;
                try {
                  var parsed = new URL(raw);
                  if ((parsed.protocol !== 'https:' && parsed.protocol !== 'http:') || parsed.username || parsed.password) continue;
                  parsed.hash = '';
                  var href = parsed.href;
                  if (href.length > 2048) continue;
                  var path = decodeURIComponent(parsed.pathname).toLowerCase();
                  var ext = path.indexOf('.') >= 0 ? path.substring(path.lastIndexOf('.') + 1) : '';
                  var hint = ext === 'm3u8' ? 'hls' : ext === 'mpd' ? 'dash' :
                    /^(mp4|m4v|webm)$/.test(ext) ? 'video' : /^(mp3|m4a|aac|ogg|oga|wav)$/.test(ext) ? 'audio' : '';
                  if (!hint) continue;
                  if (add({url: href, hint: hint, source: 'performance'})) resourceRows++;
                } catch (_) {}
              }
            } catch (_) {}
          }
          scan(document, 0);
          for (var d = 0; d < docs.length && entriesRead < 240 && resourceRows < 24 && found.length < 40; d++) resources(docs[d]);
          return JSON.stringify(found);
        })()
    """.trimIndent()
}
