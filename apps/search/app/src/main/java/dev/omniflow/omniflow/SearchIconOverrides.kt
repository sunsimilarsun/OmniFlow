package dev.omniflow.omniflow

import android.content.Context
import android.os.Looper
import android.util.AtomicFile
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.Collections

/** Only app/picked/static/system overrides. Rules and buttons keep their original authorities. */
internal object SearchIconOverrides {
    private const val FILE = "search_icon_overrides_v1.json"
    private const val MAX_BYTES = 1024 * 1024
    private const val MAX_ITEMS = 512
    private data class Snapshot(val owner: Context, val values: Map<String, String>)
    @Volatile private var snapshot: Snapshot? = null

    /** Optional read of an already loaded snapshot. No disk access, PM, decoding, or waiting. */
    fun peek(context: Context, key: String): String? =
        snapshot?.takeIf { it.owner === context.applicationContext }?.values?.get(key)

    fun validate(values: Map<String, String>): Map<String, String> {
        require(values.size <= MAX_ITEMS) { "自定义图标超过上限" }
        for ((key, value) in values) {
            require(SearchIconTarget.validOverrideKey(key)) { "自定义图标目标无效" }
            val spec = SourceIconSpec.parse(value) ?: error("自定义图标格式无效")
            require(spec.kind != "pack" || spec.resource != null || key.startsWith("app:")) {
                "快捷入口请选择图标包中的具体图标"
            }
        }
        return Collections.unmodifiableMap(LinkedHashMap(values))
    }
    fun encode(values: Map<String, String>): String {
        val checked = validate(values)
        val icons = JSONObject()
        checked.toSortedMap().forEach { (key, value) -> icons.put(key, value) }
        return JSONObject().put("schemaVersion", 1).put("icons", icons).toString().also {
            require(it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "自定义图标配置过大" }
        }
    }
    fun decode(raw: String): Map<String, String> {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "自定义图标配置过大" }
        val root = JSONObject(raw)
        require(root.keys().asSequence().toSet() == setOf("schemaVersion", "icons")) { "自定义图标字段无效" }
        SearchValuePolicy.versionOne(root.opt("schemaVersion"))
        val icons = root.getJSONObject("icons")
        require(icons.length() <= MAX_ITEMS) { "自定义图标超过上限" }
        return validate(icons.keys().asSequence().associateWith {
            SearchValuePolicy.text(icons.opt(it), "图标引用", 335)
        })
    }

    fun read(context: Context): Map<String, String> {
        background()
        return synchronized(this) { readLocked(context) }
    }
    private fun readLocked(context: Context): Map<String, String> {
        val app = context.applicationContext
        snapshot = null // A failed reload must not retain a stale authoritative snapshot.
        val atomic = AtomicFile(File(app.filesDir, FILE))
        val raw = try {
            atomic.openRead().use { input ->
                val out = ByteArrayOutputStream()
                val bytes = ByteArray(4096)
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    require(out.size() + count <= MAX_BYTES) { "自定义图标配置过大" }
                    out.write(bytes, 0, count)
                }
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString()
            }
        } catch (error: FileNotFoundException) {
            if (atomic.baseFile.exists() || File(atomic.baseFile.path + ".bak").exists()) throw error
            null
        }
        val values = raw?.let(::decode) ?: emptyMap()
        snapshot = Snapshot(app, values)
        return values
    }

    fun update(context: Context, key: String, expected: String?, value: String?) {
        background()
        synchronized(this) {
            val current = readLocked(context)
            require(SearchIconTarget.validOverrideKey(key)) { "自定义图标目标无效" }
            require(current[key] == expected) { "图标已在另一页面改变，请刷新后重试" }
            val next = current.toMutableMap().apply { if (value == null) remove(key) else put(key, value) }
            write(context, next)
        }
    }

    fun replace(context: Context, expected: Map<String, String>, values: Map<String, String>) {
        background()
        synchronized(this) {
            require(readLocked(context) == expected) { "自定义图标已变化，请重新预览" }
            write(context, values)
        }
    }

    private fun write(context: Context, values: Map<String, String>) {
        background()
        val raw = encode(values)
        // Lock order is overrides -> assets. Asset cleanup holds all three store locks first.
        SearchIconAssets.withLock {
            SearchIconAssets.export(context, values.values)
            val atomic = AtomicFile(File(context.applicationContext.filesDir, FILE))
            val stream = atomic.startWrite()
            try {
                stream.write(raw.toByteArray(Charsets.UTF_8))
                atomic.finishWrite(stream)
            } catch (error: Exception) {
                atomic.failWrite(stream)
                snapshot = null
                throw error
            }
            check(read(context) == values) { "图标保存回读未确认，请重新打开核对" }
        }
    }
    private fun background() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "请在后台读写自定义图标" }
    }
}
