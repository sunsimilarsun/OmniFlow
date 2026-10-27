package dev.omniflow.omniflow

import android.content.Context
import android.os.Looper
import android.os.Process
import android.os.UserManager
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * One native writer; all methods run on HomeIo, never in the first-frame path.
 * V1 preferences and all unrelated stores remain unchanged as a migration source.
 * Atomic replacement plus revision CAS prevents an old editor from overwriting new state.
 */
internal class HomeLayoutStore(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.noBackupFilesDir, "omniflow_home_v2")
    private val file get() = File(directory, "layout.json")
    private val journalFile get() = File(directory, "widget_journal.json")
    companion object {
        private val lock = Any()
        private const val MAX_BYTES = 128 * 1024
    }
    private fun workerOnly() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Home persistence must run on a worker" }
    }
    private fun exists(f: File) = f.exists() || File(f.path + ".bak").exists()
    private fun read(f: File): JSONObject {
        val text = AtomicFile(f).openRead().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val n = input.read(buffer); if (n < 0) break
                if (output.size() + n > MAX_BYTES) throw HomeStateException("STATE_TOO_LARGE")
                output.write(buffer, 0, n)
            }
            output.toByteArray().toString(Charsets.UTF_8)
        }
        return JSONObject(text)
    }
    private fun write(f: File, data: JSONObject) {
        check(directory.isDirectory || directory.mkdirs())
        val bytes = data.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) throw HomeStateException("STATE_TOO_LARGE")
        val atomic = AtomicFile(f)
        val stream = atomic.startWrite()
        try { stream.write(bytes); atomic.finishWrite(stream) }
        catch (failure: Exception) { atomic.failWrite(stream); throw failure }
    }
    private fun loadLocked(): HomeLayoutSnapshot {
        if (exists(file)) return HomeLayoutJson.decode(read(file)) // corrupt/unknown: stop, do not reset
        val legacy = app.getSharedPreferences("omniflow_home_v1", Context.MODE_PRIVATE).all
        val serial = (app.getSystemService(Context.USER_SERVICE) as UserManager)
            .getSerialNumberForUser(Process.myUserHandle())
        val state = HomeLegacyMigration.migrate(legacy, serial)
        val backup = File(directory, "legacy_v1_snapshot.json")
        if (!exists(backup)) {
            val raw = JSONObject()
            legacy.forEach { (key, value) -> raw.put(key, when (value) {
                is Set<*> -> JSONArray(value.toList())
                else -> value ?: JSONObject.NULL
            }) }
            write(backup, JSONObject().put("format", "omniflow-home-v1-backup").put("values", raw))
        }
        write(file, HomeLayoutJson.encode(state))
        return state
    }
    fun load(): HomeLayoutSnapshot { workerOnly(); return synchronized(lock) { loadLocked() } }
    fun mutate(expectedRevision: Long, change: (HomeLayoutSnapshot) -> HomeLayoutSnapshot): HomeLayoutSnapshot {
        workerOnly()
        return synchronized(lock) {
            val current = loadLocked()
            val next = HomeLayoutPolicy.commit(current, expectedRevision, change)
            val reservation = journalLocked().pending
            if (reservation != null && current.page(reservation.pageId) != null && next.page(reservation.pageId) == null)
                throw HomeStateException("BINDING_PENDING")
            if (next != current) write(file, HomeLayoutJson.encode(next))
            next
        }
    }

    private data class Journal(val nextRequest: Int = 8000, val pending: HomeWidgetTransaction? = null)
    private fun journalLocked(): Journal {
        if (!exists(journalFile)) return Journal()
        val root = read(journalFile)
        HomeLayoutJson.keys(root, setOf("schemaVersion", "nextRequest", "pending"))
        if (HomeLayoutJson.number(root, "schemaVersion") != 1L) throw HomeStateException("UNSUPPORTED_JOURNAL")
        val next = HomeLayoutJson.int(root, "nextRequest")
        require(next in 8000..60002)
        val pending = if (root.isNull("pending")) null else HomeLayoutJson.transaction(root.getJSONObject("pending"))
        return Journal(next, pending)
    }
    private fun writeJournal(j: Journal) = write(journalFile, JSONObject()
        .put("schemaVersion", 1).put("nextRequest", j.nextRequest)
        .put("pending", j.pending?.let(HomeLayoutJson::transactionJson) ?: JSONObject.NULL))
    fun pendingWidget(): HomeWidgetTransaction? {
        workerOnly(); return synchronized(lock) { journalLocked().pending }
    }
    fun beginWidget(pageId: String, provider: String, serial: Long, heightDp: Int): HomeWidgetTransaction {
        workerOnly()
        return synchronized(lock) {
            val layout = loadLocked()
            val page = layout.page(pageId) ?: throw HomeStateException("PAGE_MISSING")
            if (page.widgets.size >= HomeLayoutPolicy.MAX_WIDGETS) throw HomeStateException("PAGE_FULL")
            val j = journalLocked()
            if (j.pending != null) throw HomeStateException("BINDING_PENDING")
            if (j.nextRequest > 60000) throw HomeStateException("REQUEST_CODES_EXHAUSTED")
            val pending = HomeWidgetState.validate(HomeWidgetTransaction("bind-" + UUID.randomUUID(),
                pageId, provider, serial, bindRequest = j.nextRequest, configureRequest = j.nextRequest + 1,
                heightDp = heightDp))
            writeJournal(Journal(j.nextRequest + 2, pending)); pending
        }
    }
    fun updateWidget(token: String, change: (HomeWidgetTransaction) -> HomeWidgetTransaction): HomeWidgetTransaction {
        workerOnly()
        return synchronized(lock) {
            val j = journalLocked(); val current = j.pending ?: throw HomeStateException("BINDING_MISSING")
            if (current.token != token) throw HomeStateException("STALE_BINDING")
            val next = HomeWidgetState.validate(change(current))
            require(next.token == current.token && next.pageId == current.pageId &&
                next.provider == current.provider && next.userSerial == current.userSerial &&
                next.bindRequest == current.bindRequest && next.configureRequest == current.configureRequest)
            writeJournal(j.copy(pending = next)); next
        }
    }
    fun commitReadyWidget(token: String): Pair<HomeLayoutSnapshot, HomeWidgetTransaction?> {
        workerOnly()
        return synchronized(lock) {
            val journal = journalLocked()
            val t = journal.pending ?: throw HomeStateException("BINDING_MISSING")
            if (t.token != token || t.phase != HomeWidgetPhase.READY) throw HomeStateException("STALE_BINDING")
            val s = loadLocked()
            val next = HomeLayoutPolicy.commit(s, s.revision) { current ->
                val saved = HomeLayoutPolicy.addWidget(current, t.pageId, HomeWidget("widget-${t.widgetId}",
                    t.widgetId, t.provider, t.userSerial, t.heightDp))
                HomeLayoutPolicy.select(saved, t.pageId)
            }
            if (next != s) write(file, HomeLayoutJson.encode(next))
            // Two files: if this second write fails, recovery sees the reference and only clears journal.
            runCatching { writeJournal(journal.copy(pending = null)) }
            next to journalLocked().pending
        }
    }
    fun clearWidget(token: String, expected: HomeWidgetTransaction? = null) {
        workerOnly(); synchronized(lock) {
            val j = journalLocked()
            if (j.pending == null) return@synchronized
            if (j.pending.token != token || (expected != null && j.pending != expected)) throw HomeStateException("STALE_BINDING")
            writeJournal(j.copy(pending = null))
        }
    }
}

/** Strict primitive parsing: JSON strings/floats cannot be silently coerced into ids. */
internal object HomeLayoutJson {
    fun keys(j: JSONObject, allowed: Set<String>) {
        require(j.keys().asSequence().all { it in allowed }) { "Unsupported Home fields" }
    }
    fun number(j: JSONObject, key: String): Long {
        val v = j.get(key)
        require(v is Int || v is Long) { "Invalid integer field" }
        return (v as Number).toLong()
    }
    fun int(j: JSONObject, key: String): Int {
        val n = number(j, key); require(n in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()); return n.toInt()
    }
    private fun string(j: JSONObject, key: String): String = j.get(key) as? String
        ?: throw HomeStateException("BAD_STRING")
    private fun bool(j: JSONObject, key: String) = j.get(key) as? Boolean
        ?: throw HomeStateException("BAD_BOOLEAN")
    private fun maybeString(j: JSONObject, key: String) = if (j.isNull(key)) null else string(j, key)
    private fun maybeLong(j: JSONObject, key: String) = if (j.isNull(key)) null else number(j, key)
    fun decode(j: JSONObject): HomeLayoutSnapshot {
        val schema = int(j, "schemaVersion")
        if (schema !in 2..3) throw HomeStateException("UNSUPPORTED_SCHEMA")
        keys(j, setOf("schemaVersion", "revision", "columns", "showClock", "activePageId", "pages", "releaseWidgetIds"))
        val pages = j.getJSONArray("pages"); require(pages.length() in 1..5)
        val decoded = (0 until pages.length()).map { index ->
            val p = pages.getJSONObject(index)
            keys(p, if (schema == 3) setOf("id", "pins", "widgets", "cards")
                else setOf("id", "pins", "widgets"))
            val pins = p.getJSONArray("pins"); val widgets = p.getJSONArray("widgets")
            val cards = if (schema == 3 && p.has("cards")) p.getJSONArray("cards") else JSONArray()
            require(pins.length() <= 30 && widgets.length() <= 3 &&
                cards.length() <= HomeLayoutPolicy.MAX_CARDS)
            HomePage(string(p, "id"), (0 until pins.length()).map { n ->
                val a = pins.getJSONObject(n); keys(a, setOf("id", "component", "userSerial", "shortcutId", "label"))
                HomePin(string(a, "id"), string(a, "component"), number(a, "userSerial"),
                    maybeString(a, "shortcutId"), string(a, "label"))
            }, (0 until widgets.length()).map { n ->
                val w = widgets.getJSONObject(n); keys(w, setOf("id", "widgetId", "provider", "userSerial", "heightDp"))
                HomeWidget(string(w, "id"), int(w, "widgetId"), maybeString(w, "provider"),
                    maybeLong(w, "userSerial"), int(w, "heightDp"))
            }, (0 until cards.length()).map { n ->
                val c = cards.getJSONObject(n)
                keys(c, setOf("id", "kind", "itemId", "widthUnits", "heightDp"))
                HomeCard(string(c, "id"), HomeCardKind.fromWire(string(c, "kind")),
                    maybeString(c, "itemId"), int(c, "widthUnits"), int(c, "heightDp"))
            })
        }
        val releases = j.getJSONArray("releaseWidgetIds"); require(releases.length() <= 32)
        val ids = (0 until releases.length()).map { i ->
            val v = releases.get(i); require(v is Int || v is Long)
            val n = (v as Number).toLong(); require(n in 1..Int.MAX_VALUE.toLong()); n.toInt()
        }
        return HomeLayoutPolicy.validate(HomeLayoutSnapshot(schemaVersion = schema, revision = number(j, "revision"),
            columns = int(j, "columns"), showClock = bool(j, "showClock"),
            activePageId = string(j, "activePageId"), pages = decoded, releaseWidgetIds = ids))
    }
    fun encode(s: HomeLayoutSnapshot): JSONObject {
        HomeLayoutPolicy.validate(s)
        return JSONObject().put("schemaVersion", s.schemaVersion).put("revision", s.revision)
            .put("columns", s.columns).put("showClock", s.showClock).put("activePageId", s.activePageId)
            .put("pages", JSONArray(s.pages.map { page ->
                JSONObject().put("id", page.id).put("pins", JSONArray(page.pins.map { pin ->
                    JSONObject().put("id", pin.id).put("component", pin.component).put("userSerial", pin.userSerial)
                        .put("shortcutId", pin.shortcutId ?: JSONObject.NULL).put("label", pin.label)
                })).put("widgets", JSONArray(page.widgets.map { w ->
                    JSONObject().put("id", w.id).put("widgetId", w.widgetId)
                        .put("provider", w.provider ?: JSONObject.NULL).put("userSerial", w.userSerial ?: JSONObject.NULL)
                        .put("heightDp", w.heightDp)
                })).apply {
                    if (s.schemaVersion == 3) put("cards", JSONArray(page.cards.map { c ->
                        JSONObject().put("id", c.id).put("kind", c.kind.wireValue)
                            .put("itemId", c.itemId ?: JSONObject.NULL)
                            .put("widthUnits", c.widthUnits).put("heightDp", c.heightDp)
                    }))
                }
            })).put("releaseWidgetIds", JSONArray(s.releaseWidgetIds))
    }
    fun transaction(j: JSONObject): HomeWidgetTransaction {
        keys(j, setOf("token", "pageId", "provider", "userSerial", "widgetId", "bindRequest", "configureRequest", "phase", "heightDp"))
        return HomeWidgetState.validate(HomeWidgetTransaction(string(j, "token"), string(j, "pageId"),
            string(j, "provider"), number(j, "userSerial"), int(j, "widgetId"), int(j, "bindRequest"),
            int(j, "configureRequest"), HomeWidgetPhase.valueOf(string(j, "phase")), int(j, "heightDp")))
    }
    fun transactionJson(t: HomeWidgetTransaction) = JSONObject().put("token", t.token).put("pageId", t.pageId)
        .put("provider", t.provider).put("userSerial", t.userSerial).put("widgetId", t.widgetId)
        .put("bindRequest", t.bindRequest).put("configureRequest", t.configureRequest)
        .put("phase", t.phase.name).put("heightDp", t.heightDp)
}
