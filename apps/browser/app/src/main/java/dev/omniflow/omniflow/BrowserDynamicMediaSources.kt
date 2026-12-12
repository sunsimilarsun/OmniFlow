package dev.omniflow.omniflow

/** Passive resource history is a hint, never proof of playback, format, or a blob relationship. */
object BrowserDynamicMediaSources {
    const val MAX_RESOURCE_ENTRIES = 240
    const val MAX_RESOURCE_ROWS = 24
    const val MAX_SCAN_JSON_BYTES = 64 * 1024
    const val MAX_FRAME_SCAN_JSON_BYTES = 16 * 1024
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
     * Frame ownership is collected separately so frame URLs cannot crowd out the media budget.
     * Only actual frame elements establish a parent/child relation. Cross-origin frame URLs are
     * read from their src; their DOM is never accessed. Blank/srcdoc children inherit their parent.
     */
    val FRAME_SCAN_JS = """
        (function() {
          var found = [], seen = Object.create(null), inspected = 0, bytes = 2;
          function http(raw, base) {
            try {
              var url = new URL(raw, base);
              url.hash = '';
              return (url.protocol === 'https:' || url.protocol === 'http:') &&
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
          function add(url, parent) {
            if (!url || url === parent || Object.prototype.hasOwnProperty.call(seen, url)) return;
            var row = {source: 'frame', documentUrl: url, parentDocumentUrl: parent};
            var cost = utf8Bytes(JSON.stringify(row)) + 1;
            if (found.length >= 32 || bytes + cost > 16384) return;
            seen[url] = true;
            found.push(row); bytes += cost;
          }
          var topUrl = documentUrl(document, '');
          if (!topUrl) return JSON.stringify(found);
          var topOrigin = new URL(topUrl).origin;
          function scan(doc, parent, depth) {
            if (depth >= 3 || inspected >= 96 || found.length >= 32) return;
            var children;
            try { children = doc.querySelectorAll('iframe,frame'); } catch (_) { return; }
            for (var i = 0; i < children.length && inspected < 96 && found.length < 32; i++) {
              inspected++;
              try {
                var frame = children[i];
                var srcdoc = frame.getAttribute && frame.getAttribute('srcdoc') !== null;
                var raw = srcdoc ? 'about:srcdoc' : frame.src || (frame.getAttribute && frame.getAttribute('src')) || 'about:blank';
                var inherited = /^about:(blank|srcdoc)(#.*)?$/i.test(raw);
                var url = inherited ? parent : http(raw, doc.baseURI);
                if (!url) continue;
                var child = null;
                // The frame element is readable cross-origin; its content document is not.
                if (new URL(url).origin === topOrigin) {
                  try {
                    child = frame.contentDocument;
                    if (child) {
                      var actual = documentUrl(child, parent);
                      if (actual && new URL(actual).origin === topOrigin) url = actual;
                      else child = null;
                    }
                  } catch (_) { child = null; }
                }
                add(url, parent);
                if (child && (url === parent || seen[url])) scan(child, url, depth + 1);
              } catch (_) {}
            }
          }
          scan(document, topUrl, 0);
          return JSON.stringify(found);
        })()
    """.trimIndent()

    /**
     * Fresh snapshots only; no hooks, bridge, response access, buffer changes or retained page state.
     * DOM rows precede optional resource-history rows, so hints never displace media elements.
     * The UTF-8 bound includes serialized rows and JSON separators, not just URL characters.
     */
    val SCAN_JS = """
        (function() {
          var found = [], costs = [], seen = Object.create(null), docs = [], inspected = 0, frames = 0;
          var bytes = 2, entriesRead = 0, resourceRows = 0, owners = [], ownerKeys = [];
          function documentUrl(doc, parent) {
            try {
              var raw = doc.defaultView.location.href || doc.URL || doc.documentURI || '';
              if (/^about:(blank|srcdoc)(#.*)?$/i.test(raw)) return parent;
              var url = new URL(raw);
              url.hash = '';
              return (url.protocol === 'https:' || url.protocol === 'http:') &&
                !url.username && !url.password && url.href.length <= 2048 ? url.href : '';
            } catch (_) { return ''; }
          }
          function playerKey(owner, sourceUrl, fallback) {
            if (!owner || !/^(video|audio)$/i.test(owner.tagName || '')) return '';
            var index = owners.indexOf(owner);
            if (index >= 0) return ownerKeys[index];
            index = owners.length;
            var ownerSource = owner.currentSrc || owner.src || fallback || '';
            if (ownerSource.length > 2048) return '';
            var value = sourceUrl + '|' + owner.tagName.toLowerCase() + '|' + ownerSource;
            // Two bounded hashes avoid exposing a signed source URL through the grouping key.
            var first = 2166136261, second = 5381;
            for (var h = 0; h < value.length; h++) {
              var code = value.charCodeAt(h);
              first = Math.imul(first ^ code, 16777619);
              second = Math.imul(second, 33) ^ code;
            }
            var key = 'p' + index + '-' + (first >>> 0).toString(16) + '-' + (second >>> 0).toString(16);
            owners.push(owner); ownerKeys.push(key);
            return key;
          }
          function utf8Bytes(value) {
            var size = 0;
            for (var n = 0; n < value.length; n++) {
              var c = value.charCodeAt(n);
              size += c < 128 ? 1 : c < 2048 ? 2 : 3;
            }
            return size;
          }
          function mediaIdentity(row) { return JSON.stringify([row.documentUrl, row.url]); }
          function add(row) {
            var identity = mediaIdentity(row);
            if (Object.prototype.hasOwnProperty.call(seen, identity)) {
              if (row.hint === 'protected') found[seen[identity]].hint = 'protected';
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
              for (var s = 0; s < found.length; s++) seen[mediaIdentity(found[s])] = s;
            }
            seen[identity] = found.length;
            found.push(row);
            costs.push(cost);
            bytes += cost;
            return true;
          }
          function scan(doc, depth, parentUrl) {
            var sourceUrl = documentUrl(doc, parentUrl);
            docs.push({doc: doc, documentUrl: sourceUrl});
            var nodes = doc.querySelectorAll('video,audio,source');
            for (var i = 0; i < nodes.length && inspected < 120; i++, inspected++) {
              var el = nodes[i];
              var tag = el.tagName.toLowerCase();
              var owner = tag === 'source' ? el.parentElement : el;
              // Picture sources are images, not media players; do not spend the
              // bounded media list on responsive-image candidates.
              if (tag === 'source' && (!owner || !/^(video|audio)$/i.test(owner.tagName || ''))) continue;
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
                  (owner.tagName.toLowerCase() === 'audio' || type.indexOf('audio/') === 0 ? 'audio' :
                    (tag === 'source' ? 'source' : 'video'));
                var title = el.getAttribute('title') || el.getAttribute('aria-label') ||
                  (owner && (owner.getAttribute('title') || owner.getAttribute('aria-label'))) || '';
                add({url: href, hint: hint, source: 'dom', title: title.substring(0, 160),
                  width: owner && owner.videoWidth || 0, height: owner && owner.videoHeight || 0,
                  documentUrl: sourceUrl, playerKey: playerKey(owner, sourceUrl, href)});
              } catch (_) {}
            }
            if (depth < 2 && frames < 4) {
              var children = doc.querySelectorAll('iframe');
              for (var j = 0; j < children.length && frames < 4; j++) {
                frames++;
                try {
                  var child = children[j].contentDocument;
                  if (child && child.defaultView.location.origin === document.defaultView.location.origin)
                    scan(child, depth + 1, sourceUrl);
                } catch (_) {}
              }
            }
          }
          function resources(entry) {
            try {
              var doc = entry.doc;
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
                    /^(mp4|m4v|webm)$/.test(ext) ? 'video' : /^(mp3|m4a|aac|ogg|oga|wav|flac|opus)$/.test(ext) ? 'audio' : '';
                  if (!hint) continue;
                  if (add({url: href, hint: hint, source: 'performance', documentUrl: entry.documentUrl})) resourceRows++;
                } catch (_) {}
              }
            } catch (_) {}
          }
          scan(document, 0, '');
          for (var d = 0; d < docs.length && entriesRead < 240 && resourceRows < 24 && found.length < 40; d++) resources(docs[d]);
          return JSON.stringify(found);
        })()
    """.trimIndent()
}
