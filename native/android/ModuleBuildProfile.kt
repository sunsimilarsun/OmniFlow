package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException

/**
 * The signed APK owns this membership manifest, not SharedPreferences or
 * an untrusted downloaded module index. A Core-only APK declares no optional
 * feature implementations until verified Android split delivery is available.
 *
 * Legacy full APKs have no manifest and keep the previous built-in semantics.
 * A PRESENT but corrupt manifest fails closed (no optional modules installed).
 */
internal object ModuleBuildProfile {
    const val ASSET_NAME = "omniflow/module_profile.json"
    private const val MAX_BYTES = 64 * 1024

    @Volatile private var installedCache: Set<String>? = null

    fun installedIds(context: Context): Set<String> {
        installedCache?.let { return it }
        return synchronized(this) {
            installedCache ?: load(context.applicationContext).also { installedCache = it }
        }
    }

    private fun load(context: Context): Set<String> {
        val bytes = try {
            context.assets.open(ASSET_NAME).use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val length = stream.read(buffer)
                    if (length < 0) break
                    if (length == 0) continue
                    if (output.size() + length > MAX_BYTES) return emptySet()
                    output.write(buffer, 0, length)
                }
                output.toByteArray()
            }
        } catch (_: FileNotFoundException) {
            // Existing B10/R4 APKs predate this asset; their optional features
            // were genuinely compiled into the single base APK.
            return ModuleCatalog.modules.mapTo(linkedSetOf()) { it.id }
        } catch (_: Exception) {
            return emptySet()
        }

        return try {
            val value = JSONObject(bytes.toString(Charsets.UTF_8))
            if (value.optInt("schemaVersion") != 1) return emptySet()
            val profile = value.optString("profile")
            if (profile.isEmpty() || profile.length > 64) return emptySet()
            val raw = value.optJSONArray("installedModules") ?: return emptySet()
            val available = ModuleCatalog.modules.mapTo(hashSetOf()) { it.id }
            val ids = linkedSetOf<String>()
            for (index in 0 until raw.length()) {
                val id = raw.optString(index)
                if (id !in available || !ids.add(id)) return emptySet()
            }
            ids
        } catch (_: Exception) {
            emptySet()
        }
    }
}
