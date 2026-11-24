package dev.omniflow.omniflow

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/** Signer evidence is compared on this device; it is never persisted as imported trust. */
internal object SearchBackupPickedShortcuts {
    data class Ref(val entry: NativePickedShortcutStore.Entry, val signer: String?)
    @Suppress("DEPRECATION")
    private fun signer(context: Context, owner: String): String {
        val info = context.packageManager.getPackageInfo(owner,
            if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
        val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        require(!signatures.isNullOrEmpty()) { "创建器入口的应用签名不可读取，请在此设备重新添加" }
        return StaticShortcutPolicy.hashFields(*signatures.map { StaticShortcutPolicy.digest(it.toByteArray()) }.sorted().toTypedArray())
    }
    fun export(context: Context): String = encode(NativePickedShortcutStore.load(context).map {
        Ref(it, runCatching { signer(context, it.owner) }.getOrNull())
    })
    fun encode(refs: List<Ref>): String = JSONObject().put("version", 1).put("entries", JSONArray().apply {
        refs.forEach { ref ->
            val entry = ref.entry
            put(JSONObject().put("id", entry.id).put("label", entry.label).put("owner", entry.owner)
                .put("intentUri", entry.intentUri).put("ownerSigner", ref.signer ?: JSONObject.NULL))
        }
    }).toString().also { decode(it) }
    fun decode(raw: String): List<Ref> {
        SearchImportPolicy.checkShape(raw)
        val root = JSONObject(raw)
        require(root.keys().asSequence().toSet() == setOf("version", "entries")) { "创建器分区字段无效" }
        SearchValuePolicy.versionOne(root.get("version"))
        val values = root.getJSONArray("entries")
        require(values.length() <= 64) { "创建器入口超过64个" }
        val refs = (0 until values.length()).map { index ->
            val value = values.getJSONObject(index)
            require(value.keys().asSequence().toSet() == setOf("id", "label", "owner", "intentUri", "ownerSigner")) {
                "创建器引用不能包含权限、URI授权或固定回执"
            }
            val evidence = value.get("ownerSigner").takeUnless { it === JSONObject.NULL }
            require(evidence == null || evidence is String && Regex("[a-f0-9]{64}").matches(evidence)) { "创建器应用签名摘要无效" }
            Ref(NativePickedShortcutStore.Entry(SearchValuePolicy.uuid(value.get("id")),
                SearchValuePolicy.text(value.get("label"), "入口名称", 80),
                SearchValuePolicy.text(value.get("owner"), "应用包名", 255),
                SearchValuePolicy.text(value.get("intentUri"), "入口Intent", 4096)), evidence as? String)
        }
        NativePickedShortcutStore.decode(NativePickedShortcutStore.encode(refs.map { it.entry }))
        return refs
    }
    @Synchronized fun apply(context: Context, expected: List<NativePickedShortcutStore.Entry>, incoming: List<Ref>,
                            mode: SearchImportPolicy.Mode) = synchronized(NativePickedShortcutStore) {
        val current = NativePickedShortcutStore.load(context)
        SearchImportPolicy.requireUnchanged(expected, current)
        val merged = SearchImportPolicy.plan(current, incoming.map { it.entry }, { it.id }, mode, 64).merged
        val byId = incoming.associateBy { it.entry.id }
        merged.filter { it !in current }.forEach { entry ->
            val evidence = byId.getValue(entry.id).signer
            require(evidence != null && signer(context, entry.owner) == evidence) {
                "创建器入口缺少可核对的应用签名或本机签名不符，请在此设备重新添加：${entry.label}"
            }
        }
        NativePickedShortcutStore.importEntries(context, current, incoming.map { it.entry }, mode)
    }
}
