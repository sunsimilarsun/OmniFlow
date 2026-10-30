package dev.omniflow.omniflow

import android.content.Context
import android.content.res.AssetManager
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException

/** Signed APK membership is immutable within a process; ZIP metadata is not. */
object ModuleBuildProfile {
    const val ASSET_NAME = "omniflow/module_profile.json"
    private const val MAX_BYTES = 64 * 1024
    internal data class Declaration(val coreOnly: Boolean, val builtIn: Set<String>)
    private data class Cached(val assets: AssetManager, val source: String?, val value: Declaration)
    @Volatile private var declaration: Cached? = null

    /** Explicit host refresh invalidates only the small signed-asset cache. */
    fun invalidate() { synchronized(this) { declaration = null } }

    internal fun declaredIds(profile: String, declared: Set<String>): Set<String> =
        if (profile == "core") emptySet() else declared

    private fun profile(context: Context): Declaration {
        val assets = context.assets
        val source = context.applicationInfo.sourceDir
        declaration?.takeIf { it.assets === assets && it.source == source }?.let { return it.value }
        return synchronized(this) {
            declaration?.takeIf { it.assets === assets && it.source == source }?.value
                ?: load(assets).also { declaration = Cached(assets, source, it) }
        }
    }

    fun isCoreOnlyHost(context: Context): Boolean = profile(context).coreOnly
    fun builtInIds(context: Context): Set<String> = profile(context).builtIn.toSet()
    fun isInstalled(context: Context, moduleId: String): Boolean {
        val value = profile(context)
        return if (value.coreOnly) moduleId in ModuleHostContractV1.moduleIds &&
            ZipProbeRuntime.registeredVersion(context, moduleId) != null
        else moduleId in value.builtIn
    }

    fun installedIds(context: Context): Set<String> {
        val value = profile(context)
        if (!value.coreOnly) return value.builtIn.toSet()
        // Registration is metadata, not trust or enablement. Disabled modules
        // remain listed so the user can enable them. Every execution re-verifies.
        return ModuleHostContractV1.moduleIds.filterTo(linkedSetOf()) {
            ZipProbeRuntime.registeredVersion(context, it) != null
        }
    }

    private fun load(assets: AssetManager): Declaration {
        val bytes = try {
            assets.open(ASSET_NAME).use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val length = stream.read(buffer)
                    if (length < 0) break
                    if (length == 0) continue
                    if (output.size() + length > MAX_BYTES) return Declaration(false, emptySet())
                    output.write(buffer, 0, length)
                }
                output.toByteArray()
            }
        } catch (_: FileNotFoundException) {
            // Full development APKs that predate the asset keep built-in semantics.
            return Declaration(false, ModuleCatalog.modules.mapTo(linkedSetOf()) { it.id })
        } catch (_: Exception) { return Declaration(false, emptySet()) }
        return parse(bytes.toString(Charsets.UTF_8))
    }

    internal fun parse(raw: String): Declaration = try {
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_BYTES) Declaration(false, emptySet())
        else {
            val value = JSONObject(raw)
            val profile = value.optString("profile")
            val modules = value.optJSONArray("installedModules")
            if (value.optInt("schemaVersion") != 1 || profile.isBlank() || profile.length > 64 || modules == null)
                Declaration(false, emptySet())
            else {
                val known = ModuleCatalog.modules.mapTo(hashSetOf()) { it.id }
                val ids = linkedSetOf<String>()
                var valid = true
                for (index in 0 until modules.length()) {
                    val id = modules.opt(index)
                    if (id !is String || id !in known || !ids.add(id)) valid = false
                }
                if (!valid || (profile == "core" && ids.isNotEmpty())) Declaration(false, emptySet())
                else Declaration(profile == "core", declaredIds(profile, ids).toSet())
            }
        }
    } catch (_: Exception) { Declaration(false, emptySet()) }
}
