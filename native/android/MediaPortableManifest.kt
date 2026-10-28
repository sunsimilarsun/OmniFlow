package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * S08M B1: bounded, strictly allowlisted portable *business metadata*.
 *
 * Not a SAF writer, a Media3 cache export, or proof that a referenced file exists.
 * B2 must obtain explicit user consent, provider permission and read-back SHA-256
 * from S00 before publishing any workspace_file as an included backup file.
 */
internal object MediaPortableManifest {
    const val SCHEMA = "omniflow.media.playlists.v2"
    const val LEGACY_SCHEMA = "omniflow.media.playlists.v1"
    const val LOGICAL_PATH = "Media/playlists.json"
    private const val MAX_BYTES = 512 * 1024
    private const val MAX_PLAYLISTS = 40
    private const val MAX_ITEMS_PER_PLAYLIST = 40
    private const val MAX_TOTAL_ITEMS = 400
    private val stableId = Regex("[A-Za-z0-9][A-Za-z0-9_-]{7,127}")
    private val sourceId = Regex("[A-Za-z0-9][A-Za-z0-9_.:-]{7,127}")
    private val sha256 = Regex("[a-f0-9]{64}")
    private val revisionId = Regex("[0-9]{1,18}")
    private val refKind = Regex("[A-Z0-9_/-]{1,32}")
    private val language = Regex("[a-z]{2,3}(-[A-Z]{2})?")
    private val titleSecrets = Regex(
        "(?i)(https?://|\\b(?:authorization|cookie|bearer|token|signature|secret|apikey|api[_-]?key|sessionid|x-amz-|x-goog-)\\b)"
    )
    private val pathSecrets = Regex(
        "(?i)(token|signature|signed|secret|session|bearer|auth|apikey|api[_-]?key|expires?|credential|private)"
    )
    private val hostname = Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+")
    private val safePath = Regex("[A-Za-z0-9/_.+~-]+")

    data class NativeRef(
        val module: String,
        val nativeId: String,
        /** Only source-defined non-sensitive metadata; null if legacy has none. */
        val kind: String? = null,
        val revision: String? = null,
        val contentHash: String? = null
    )
    data class FileRef(val path: String, val sha256: String, val lengthBytes: Long)
    sealed class Source {
        object Unavailable : Source()
        data class PublicUrl(val url: String) : Source()
        data class WorkspaceFile(val file: FileRef) : Source()
    }
    data class Chapter(val id: String, val title: String, val startMs: Long)
    data class Subtitle(val id: String, val language: String, val format: String, val file: FileRef)
    data class Anchor(val id: String, val label: String, val positionMs: Long,
                      val linkedNote: NativeRef? = null)
    data class Item(
        val id: String,
        val sourceRef: NativeRef,
        val mediaKind: String,
        val title: String,
        val durationMs: Long?,
        val source: Source,
        val chapters: List<Chapter> = emptyList(),
        val subtitles: List<Subtitle> = emptyList(),
        val anchors: List<Anchor> = emptyList()
    )
    data class Playlist(
        val id: String,
        val title: String,
        val items: List<Item>,
        /** No revision is invented for old transient MediaPlaylistStore snapshots. */
        val revision: Long? = null,
        val sourceHash: String? = null
    )
    data class Library(val playlists: List<Playlist>)

    /**
     * Existing MediaPlaylistStore snapshots are expiring private playback state,
     * NOT saved user playlists. Caller supplies a stable logical entry ID.
     * Raw Referer/User-Agent are never read; original signed URLs never leave
     * Media3 or the private transient playlist store.
     */
    fun fromTransientItem(
        item: MediaPlaylistStore.Item,
        entryId: String,
        userApprovedPublicUrl: Boolean
    ): Item {
        // Preserve existing URL-exact Media3 identity; never claim that two
        // signed URL variants are the same media because their path matches.
        require(item.id.matches(sha256) &&
            item.id == MediaOfflineDownloads.stableId(item.url)) {
            "Transient media source identity mismatch"
        }
        val kind = item.kind.takeIf {
            it.matches(Regex("[A-Za-z0-9/+.-]{1,20}"))
        } ?: "UNKNOWN"
        return Item(
            id = entryId,
            sourceRef = NativeRef("media", item.id),
            mediaKind = kind,
            title = safeDisplayTitle(item.displayTitle()),
            durationMs = null,
            source = if (userApprovedPublicUrl && allowPublicUrl(item.url) != null)
                Source.PublicUrl(item.url) else Source.Unavailable
        )
    }

    /** Reject (rather than strip) query strings: stripping signatures creates false links. */
    fun allowPublicUrl(raw: String): String? {
        if (raw.length !in 12..2048 || raw.any { it.code <= 32 || it.code == 127 }) return null
        return try {
            val uri = URI(raw)
            if (uri.scheme?.lowercase(Locale.ROOT) != "https" ||
                uri.rawUserInfo != null || uri.rawQuery != null ||
                uri.rawFragment != null || uri.port !in listOf(-1, 443)) return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            if (host.length > 253 || !hostname.matches(host) ||
                host.split('.').any { it.isEmpty() || it.length > 63 || it.startsWith('-') || it.endsWith('-') } ||
                host.matches(Regex("[0-9.]+")) ||
                listOf(".local", ".internal", ".localhost", ".lan",
                    ".home", ".onion", ".test", ".invalid").any { host.endsWith(it) }) return null
            val path = uri.rawPath.orEmpty()
            if (path.isEmpty() || path == "/" || !safePath.matches(path) ||
                path.split('/').any { it == "." || it == ".." || pathSecrets.containsMatchIn(it) }) return null
            // No implicit URL normalization, redirects, query-removal or signed path guesses.
            if (uri.toASCIIString() != raw) return null
            raw
        } catch (_: Exception) { null }
    }

    fun safeDisplayTitle(raw: String): String {
        val value = raw.trim()
        return if (safeText(value, 160)) value else "媒体项目"
    }

    private fun safeText(value: String, max: Int): Boolean =
        value.isNotBlank() && value.length <= max &&
            value.none { it.code < 32 || it.code == 127 } &&
            hasValidUnicode(value) && !titleSecrets.containsMatchIn(value)

    /** Reject unpaired surrogate escapes that some JSON decoders would replace. */
    private fun hasValidUnicode(value: String): Boolean {
        var position = 0
        while (position < value.length) {
            val char = value[position]
            when {
                char.isHighSurrogate() -> {
                    if (position + 1 >= value.length ||
                        !value[position + 1].isLowSurrogate()) return false
                    position += 2
                }
                char.isLowSurrogate() -> return false
                else -> position++
            }
        }
        return true
    }

    private fun requireId(id: String) { require(stableId.matches(id)) { "Invalid portable ID" } }
    private fun requireRef(ref: NativeRef, note: Boolean = false) {
        require(ref.module in (if (note) setOf("b05", "notes") else setOf("media")) &&
            sourceId.matches(ref.nativeId) &&
            (ref.kind == null || refKind.matches(ref.kind)) &&
            (ref.revision == null || revisionId.matches(ref.revision)) &&
            (ref.contentHash == null || sha256.matches(ref.contentHash)) &&
            (ref.kind == null || if (note) ref.kind == "NOTE" else
                ref.kind in setOf("MEDIA_REF", "AUDIO", "VIDEO", "HLS", "DASH"))) {
            "Invalid cross-module reference"
        }
    }
    private fun requireFile(file: FileRef, directory: String) {
        require(file.path.length <= 384 && file.path.startsWith("Media/$directory/") &&
            file.path.split('/').all {
                it.isNotEmpty() && it != "." && it != ".." &&
                    it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*"))
            } && !file.path.contains("..") && !pathSecrets.containsMatchIn(file.path) &&
            sha256.matches(file.sha256) && file.lengthBytes > 0L) {
            "Invalid portable file reference"
        }
        // A valid relative path is NOT a verified SAF grant, included file or cache export.
    }

    fun validate(library: Library) {
        require(library.playlists.size <= MAX_PLAYLISTS) { "Too many playlists" }
        require(library.playlists.sumOf { it.items.size } <= MAX_TOTAL_ITEMS) { "Too many media items" }
        require(library.playlists.map { it.id }.distinct().size == library.playlists.size)
        val globallyUsedItems = HashSet<String>()
        val globallyUsedPaths = HashMap<String, FileRef>()
        fun registerFile(ref: FileRef) {
            // A case-insensitive SAF provider may alias A.mp4 and a.mp4.
            // The same physical path can be referenced repeatedly ONLY with
            // an identical SHA-256 and length; no metadata "last wins".
            val key = ref.path.lowercase(Locale.ROOT)
            val previous = globallyUsedPaths.putIfAbsent(key, ref)
            require(previous == null || previous == ref) {
                "Conflicting portable file references"
            }
        }
        library.playlists.forEach { playlist ->
            requireId(playlist.id)
            require(safeText(playlist.title, 160))
            // A sourceRevision without a source hash cannot support conflict checks.
            require((playlist.revision == null && playlist.sourceHash == null) ||
                (playlist.revision != null && playlist.revision > 0 &&
                    playlist.sourceHash != null && sha256.matches(playlist.sourceHash)))
            require(playlist.items.size <= MAX_ITEMS_PER_PLAYLIST)
            require(playlist.items.map { it.id }.distinct().size == playlist.items.size)
            playlist.items.forEach { item ->
                requireId(item.id)
                require(globallyUsedItems.add(item.id)) { "Duplicate global media item ID" }
                requireRef(item.sourceRef)
                require(item.mediaKind.matches(Regex("[A-Za-z0-9/+.-]{1,32}")))
                require(safeText(item.title, 160))
                require(item.durationMs == null || item.durationMs in 0L..Long.MAX_VALUE)
                when (val source = item.source) {
                    Source.Unavailable -> Unit
                    is Source.PublicUrl -> require(allowPublicUrl(source.url) == source.url) {
                        "Unsafe URL: use unavailable source instead"
                    }
                    is Source.WorkspaceFile -> {
                        requireFile(source.file, "Files")
                        registerFile(source.file)
                    }
                }
                require(item.chapters.size <= 128 && item.subtitles.size <= 16 && item.anchors.size <= 256)
                require(item.chapters.map { it.id }.distinct().size == item.chapters.size)
                require(item.subtitles.map { it.id }.distinct().size == item.subtitles.size)
                require(item.anchors.map { it.id }.distinct().size == item.anchors.size)
                var previous = -1L
                item.chapters.forEach { chapter ->
                    requireId(chapter.id)
                    require(safeText(chapter.title, 160) && chapter.startMs >= 0L &&
                        chapter.startMs > previous && (item.durationMs == null || chapter.startMs <= item.durationMs))
                    previous = chapter.startMs
                }
                item.subtitles.forEach { subtitle ->
                    requireId(subtitle.id)
                    require(language.matches(subtitle.language) &&
                        subtitle.format in setOf("srt", "vtt"))
                    requireFile(subtitle.file, "Subtitles")
                    require(subtitle.file.path.lowercase(Locale.ROOT)
                        .endsWith("." + subtitle.format)) { "Subtitle format mismatch" }
                    registerFile(subtitle.file)
                }
                item.anchors.forEach { anchor ->
                    requireId(anchor.id)
                    require(safeText(anchor.label, 160) && anchor.positionMs >= 0L &&
                        (item.durationMs == null || anchor.positionMs <= item.durationMs))
                    anchor.linkedNote?.let { requireRef(it, note = true) }
                }
            }
        }
    }

    /**
     * S03 may use these *metadata-only* counts for a partial backup report.
     * No number here proves a SAF file was copied, read back, or authorized.
     * A complete Media3 cache / DownloadIndex backup is never implied.
     */
    data class Coverage(
        val playlistCount: Int,
        val itemCount: Int,
        val publicLinkCount: Int,
        val workspaceFileRefCount: Int,
        val missingSourceCount: Int,
        val subtitleFileRefCount: Int,
        val dataState: String = "reference_only"
    )

    fun coverage(library: Library): Coverage {
        validate(library)
        val all = library.playlists.flatMap { it.items }
        return Coverage(
            playlistCount = library.playlists.size,
            itemCount = all.size,
            publicLinkCount = all.count { it.source is Source.PublicUrl },
            workspaceFileRefCount = all.count { it.source is Source.WorkspaceFile },
            missingSourceCount = all.count { it.source == Source.Unavailable },
            subtitleFileRefCount = all.sumOf { it.subtitles.size }
        )
    }

    fun encode(library: Library): String {
        validate(library)
        val json = JSONObject().put("schema", SCHEMA).put("playlists", JSONArray().also { playlists ->
            library.playlists.forEach { list ->
                playlists.put(JSONObject()
                    .put("id", list.id).put("title", list.title)
                    .put("revision", list.revision ?: JSONObject.NULL)
                    .put("sourceHash", list.sourceHash ?: JSONObject.NULL)
                    .put("items", JSONArray().also { items ->
                        list.items.forEach { item ->
                            items.put(JSONObject()
                                .put("id", item.id)
                                .put("sourceRef", encodeRef(item.sourceRef))
                                .put("mediaKind", item.mediaKind)
                                .put("title", item.title)
                                .put("durationMs", item.durationMs ?: JSONObject.NULL)
                                .put("source", encodeSource(item.source))
                                .put("chapters", JSONArray().also { chapters ->
                                    item.chapters.forEach { c ->
                                        chapters.put(JSONObject().put("id", c.id)
                                            .put("title", c.title).put("startMs", c.startMs))
                                    }
                                })
                                .put("subtitles", JSONArray().also { subtitles ->
                                    item.subtitles.forEach { s ->
                                        subtitles.put(JSONObject().put("id", s.id)
                                            .put("language", s.language).put("format", s.format)
                                            .put("file", encodeFile(s.file)))
                                    }
                                })
                                .put("anchors", JSONArray().also { anchors ->
                                    item.anchors.forEach { a ->
                                        anchors.put(JSONObject().put("id", a.id)
                                            .put("label", a.label).put("positionMs", a.positionMs)
                                            .put("linkedNote", a.linkedNote?.let(::encodeRef) ?: JSONObject.NULL))
                                    }
                                }))
                        }
                    }))
            }
        })
        val result = json.toString()
        require(result.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Manifest too large" }
        return result
    }

    /** Exact UTF-8 bytes only; replacement-decoded corrupt files are rejected. */
    fun decodeBytes(bytes: ByteArray): Library {
        require(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) { "Invalid manifest length" }
        require(!(bytes.size >= 3 && bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte())) {
            "UTF-8 BOM is not a supported manifest"
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val raw = try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("Invalid manifest UTF-8")
        }
        return decode(raw)
    }

    fun decode(raw: String): Library {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Manifest too large" }
        MediaPortableJsonGuard.rejectDuplicateKeys(raw)
        val root = JSONObject(raw)
        keys(root, "schema", "playlists")
        val schema = root.string("schema")
        require(schema == SCHEMA || schema == LEGACY_SCHEMA) { "Unknown manifest version" }
        val legacy = schema == LEGACY_SCHEMA
        val lists = root.getJSONArray("playlists")
        require(lists.length() <= MAX_PLAYLISTS)
        val playlists = ArrayList<Playlist>()
        for (i in 0 until lists.length()) {
            val list = lists.getJSONObject(i)
            if (legacy) keys(list, "id", "title", "items")
            else keys(list, "id", "title", "revision", "sourceHash", "items")
            val rows = list.getJSONArray("items")
            require(rows.length() <= MAX_ITEMS_PER_PLAYLIST)
            val items = ArrayList<Item>()
            for (j in 0 until rows.length()) {
                val obj = rows.getJSONObject(j)
                keys(obj, "id", "sourceRef", "mediaKind", "title", "durationMs",
                    "source", "chapters", "subtitles", "anchors")
                val chapters = obj.getJSONArray("chapters")
                val subtitles = obj.getJSONArray("subtitles")
                val anchors = obj.getJSONArray("anchors")
                require(chapters.length() <= 128 && subtitles.length() <= 16 && anchors.length() <= 256)
                items.add(Item(
                    id = obj.string("id"),
                    sourceRef = decodeRef(obj.getJSONObject("sourceRef"), legacy),
                    mediaKind = obj.string("mediaKind"),
                    title = obj.string("title"),
                    durationMs = obj.optionalLong("durationMs"),
                    source = decodeSource(obj.getJSONObject("source")),
                    chapters = (0 until chapters.length()).map { k ->
                        val c = chapters.getJSONObject(k)
                        keys(c, "id", "title", "startMs")
                        Chapter(c.string("id"), c.string("title"), c.naturalLong("startMs"))
                    },
                    subtitles = (0 until subtitles.length()).map { k ->
                        val s = subtitles.getJSONObject(k)
                        keys(s, "id", "language", "format", "file")
                        Subtitle(s.string("id"), s.string("language"),
                            s.string("format"), decodeFile(s.getJSONObject("file")))
                    },
                    anchors = (0 until anchors.length()).map { k ->
                        val a = anchors.getJSONObject(k)
                        keys(a, "id", "label", "positionMs", "linkedNote")
                        Anchor(a.string("id"), a.string("label"), a.naturalLong("positionMs"),
                            if (a.isNull("linkedNote")) null else decodeRef(a.getJSONObject("linkedNote"), legacy))
                    }
                ))
            }
            playlists.add(Playlist(list.string("id"), list.string("title"), items,
                revision = if (legacy) null else list.optionalLong("revision"),
                sourceHash = if (legacy || list.isNull("sourceHash")) null
                    else list.string("sourceHash")))
        }
        return Library(playlists).also(::validate)
    }

    private fun encodeRef(ref: NativeRef): JSONObject =
        JSONObject().put("module", ref.module).put("nativeId", ref.nativeId)
            .put("kind", ref.kind ?: JSONObject.NULL)
            .put("revision", ref.revision ?: JSONObject.NULL)
            .put("contentHash", ref.contentHash ?: JSONObject.NULL)
    private fun decodeRef(obj: JSONObject, legacy: Boolean): NativeRef {
        if (legacy) keys(obj, "module", "nativeId")
        else keys(obj, "module", "nativeId", "kind", "revision", "contentHash")
        return NativeRef(obj.string("module"), obj.string("nativeId"),
            kind = if (legacy || obj.isNull("kind")) null else obj.string("kind"),
            revision = if (legacy || obj.isNull("revision")) null else obj.string("revision"),
            contentHash = if (legacy || obj.isNull("contentHash")) null
                else obj.string("contentHash"))
    }
    private fun encodeFile(file: FileRef): JSONObject = JSONObject()
        .put("path", file.path).put("sha256", file.sha256)
        .put("lengthBytes", file.lengthBytes)
    private fun decodeFile(obj: JSONObject): FileRef {
        keys(obj, "path", "sha256", "lengthBytes")
        return FileRef(obj.string("path"), obj.string("sha256"),
            obj.naturalLong("lengthBytes"))
    }
    private fun encodeSource(source: Source): JSONObject = when (source) {
        Source.Unavailable -> JSONObject().put("type", "unavailable")
        is Source.PublicUrl -> JSONObject().put("type", "public_url").put("url", source.url)
        is Source.WorkspaceFile -> JSONObject().put("type", "workspace_file")
            .put("file", encodeFile(source.file))
    }
    private fun decodeSource(obj: JSONObject): Source = when (obj.string("type")) {
        "unavailable" -> {
            keys(obj, "type")
            Source.Unavailable
        }
        "public_url" -> {
            keys(obj, "type", "url")
            Source.PublicUrl(obj.string("url"))
        }
        "workspace_file" -> {
            keys(obj, "type", "file")
            Source.WorkspaceFile(decodeFile(obj.getJSONObject("file")))
        }
        else -> throw IllegalArgumentException("Unknown media source type")
    }
    private fun keys(obj: JSONObject, vararg expected: String) {
        val found = HashSet<String>()
        val iter = obj.keys()
        while (iter.hasNext()) found.add(iter.next())
        require(found == expected.toSet()) { "Unexpected or missing manifest fields" }
    }
    private fun JSONObject.string(key: String): String =
        (get(key) as? String) ?: throw IllegalArgumentException("Expected text: $key")
    private fun JSONObject.naturalLong(key: String): Long {
        val number = get(key) as? Number
            ?: throw IllegalArgumentException("Expected number: $key")
        // Never round via Double: Long.MAX_VALUE + 1 could falsely compare equal.
        // Int/Long/BigInteger accepted only as exact canonical decimal integers.
        val raw = number.toString()
        require(raw.matches(Regex("(0|[1-9][0-9]*)"))) { "Invalid number: $key" }
        return raw.toLongOrNull()
            ?: throw IllegalArgumentException("Integer overflow: $key")
    }

    /** Importing a legacy B1 v1 manifest does not generate a fake source revision.
     * Re-encoding it produces v2 with explicit null provenance and the same
     * playlist/item/source identities, relations and user order.
     */
    fun upgradeV1(raw: String): String {
        // Never parse an untrusted legacy document before duplicate-key and
        // identity validation. A failed upgrade leaves the original untouched.
        val verified = decode(raw)
        val root = JSONObject(raw)
        require(root.string("schema") == LEGACY_SCHEMA) { "Not a legacy manifest" }
        return encode(verified)
    }

    private fun JSONObject.optionalLong(key: String): Long? =
        if (isNull(key)) null else naturalLong(key)
}
