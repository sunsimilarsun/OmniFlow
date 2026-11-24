package dev.omniflow.omniflow

import android.content.Context
import android.content.SharedPreferences
import java.util.Collections

/** Caches decoding, never the authoritative preference read. Values must be immutable records. */
internal class SearchDecodedStoreCache<T>(private val capacity: Int = 4) {
    internal data class Identity(val packageName: String, val directory: String,
                                 val deviceProtected: Boolean, val file: String,
                                 val preferences: SharedPreferences)
    internal data class Version(val raw: String?, val nonce: String?)
    internal class Snapshot<T>(internal val identity: Identity, internal val key: String,
                               internal val nonceKey: String, internal val version: Version,
                               val values: List<T>)
    private val snapshots = LinkedHashMap<Identity, Snapshot<T>>(4, .75f, true)

    init { require(capacity in 1..16) }

    /** getAll supplies one atomic in-process view of raw and nonce, including external edits. */
    private fun version(preferences: SharedPreferences, key: String, nonceKey: String): Version {
        val values = preferences.all
        val raw = values[key]
        val nonce = values[nonceKey]
        require(raw == null || raw is String) { "保存的数据类型无效，原数据未覆盖" }
        require(nonce == null || nonce is String) { "保存的版本标记无效，原数据未覆盖" }
        return Version(raw as String?, nonce as String?)
    }

    @Synchronized
    fun read(context: Context, file: String, key: String, nonceKey: String = "write_nonce",
             decode: (String?) -> List<T>): Snapshot<T> {
        val identity = Identity(context.packageName, context.dataDir.absolutePath,
            context.isDeviceProtectedStorage, file, context.getSharedPreferences(file, Context.MODE_PRIVATE))
        try {
            val current = version(identity.preferences, key, nonceKey)
            snapshots[identity]?.let {
                if (it.key == key && it.nonceKey == nonceKey && it.version == current) return it
            }
            // A changed or corrupt source must never fall back to the earlier successful decode.
            snapshots.remove(identity)
            val values = Collections.unmodifiableList(ArrayList(decode(current.raw)))
            val result = Snapshot(identity, key, nonceKey, current, values)
            snapshots[identity] = result
            while (snapshots.size > capacity) snapshots.remove(snapshots.keys.first())
            return result
        } catch (error: Exception) {
            snapshots.remove(identity)
            throw error
        }
    }

    /** A final execution guard checks the captured source again; no JSON or Intent is cached here. */
    fun isCurrent(snapshot: Snapshot<T>): Boolean = try {
        version(snapshot.identity.preferences, snapshot.key, snapshot.nonceKey) == snapshot.version
    } catch (_: Exception) { false }
}
