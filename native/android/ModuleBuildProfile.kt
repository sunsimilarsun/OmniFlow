package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException

/**
 * The signed APK owns this membership manifest, not SharedPreferences or
 * an untrusted downloaded module index. A Core-only base declares no optional
 * modules. The platform PackageManager may additionally confirm a native
 * Media Split installed by the Android installer (never by SharedPreferences).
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
     * Dynamic modules are admitted only for a matching Core-only host and
     * literal split names reported by Android PackageManager.
     */
    internal fun mergeInstalledIds(
        profile: String, declared: Set<String>, platformSplits: Set<String>
    ): Set<String> =
        if (profile == "core") {
            if (declared.isNotEmpty()) emptySet()
            else platformSplits.intersect(ModuleCatalog.modules.mapTo(hashSetOf()) { it.id })
        } else declared

    /**
     * Only the signed base APK asset can authorize installing optional splits.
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

    private fun installedPlatformSplits(context: Context): Set<String> =
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.splitNames?.toSet().orEmpty()
        } catch (_: Exception) { emptySet() }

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
            mergeInstalledIds(profile, ids, installedPlatformSplits(context))
        } catch (_: Exception) {
            emptySet()
        }
    }
}
