package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException

/**
 * The signed APK owns this membership manifest, not SharedPreferences or
 * an untrusted downloaded module index. A Core-only base declares no optional
 * modules. Signed ZIP registrations are loaded and verified at explicit launch.
 *
 * Legacy full APKs have no manifest and keep the previous built-in semantics.
 * A PRESENT but corrupt manifest fails closed (no optional modules installed).
 */
object ModuleBuildProfile {
    const val ASSET_NAME = "omniflow/module_profile.json"
    private const val MAX_BYTES = 64 * 1024

    @Volatile private var installedCache: Set<String>? = null

    /** Explicit refresh after system installation or app resume; never install here. */
    fun invalidate() {
        synchronized(this) { installedCache = null }
    }

    /**
     * Core's asset declaration remains authoritative for bundled modules.
     * A Core-only declaration cannot silently bundle business implementations.
     */
    internal fun declaredIds(
        profile: String, declared: Set<String>
    ): Set<String> =
        if (profile == "core") emptySet() else declared

    /**
     * Only the signed base APK asset can authorize installing signed ZIP modules.
     * A monolithic/legacy or corrupt profile never passes this gate.
     */
    fun isCoreOnlyHost(context: Context): Boolean = try {
        val data = JSONObject(context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() })
        data.optInt("schemaVersion") == 1 && data.optString("profile") == "core" &&
            data.optJSONArray("installedModules")?.length() == 0
    } catch (_: Exception) { false }

    fun builtInIds(context: Context): Set<String> {
        if (isCoreOnlyHost(context)) return emptySet()
        return try {
            val value = JSONObject(context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() })
            if (value.optInt("schemaVersion") != 1) return emptySet()
            val all = ModuleCatalog.modules.mapTo(hashSetOf()) { it.id }
            val array = value.optJSONArray("installedModules") ?: return emptySet()
            val result = linkedSetOf<String>()
            for (index in 0 until array.length()) {
                val id = array.optString(index)
                if (id !in all || !result.add(id)) return emptySet()
            }
            result
        } catch (_: FileNotFoundException) {
            // Existing full releases predate this manifest; never dynamic-install into them.
            ModuleCatalog.modules.mapTo(linkedSetOf()) { it.id }
        } catch (_: Exception) { emptySet() }
    }

    fun installedIds(context: Context): Set<String> {
        if (isCoreOnlyHost(context)) {
            // Only special platform components that were successfully enabled
            // count as installed; other signed entries are always reverified
            // by their Core host before execution.
            return ModuleHostContractV1.moduleIds.filterTo(linkedSetOf()) { id ->
                ZipProbeRuntime.registeredVersion(context, id) != null &&
                    (!ModuleHostContractV1.needsSpecialSystemHost(id) ||
                     ModuleSystemComponentSwitch.isActive(context, id))
            }
        }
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
            declaredIds(profile, ids)
        } catch (_: Exception) {
            emptySet()
        }
    }
}
