package dev.omniflow.omniflow

import android.content.Context

/**
 * Selects a signed host declaration for lifecycle fixtures. Keep Robolectric's
 * real AssetManager shadow: replacing it also breaks framework resources before
 * tests start. No registration, ZIP verification or component gate is mocked.
 */
object ModuleProfileAssets {
    fun configure(context: Context, coreOnly: Boolean) {
        val value = ModuleBuildProfile.Declaration(coreOnly,
            if (coreOnly) emptySet() else ModuleCatalog.modules.mapTo(linkedSetOf()) { it.id })
        val cachedType = ModuleBuildProfile::class.java.declaredClasses.single { it.simpleName == "Cached" }
        val constructor = cachedType.declaredConstructors.single().apply { isAccessible = true }
        val cached = constructor.newInstance(context.assets, context.applicationInfo.sourceDir, value)
        ModuleBuildProfile::class.java.getDeclaredField("declaration").apply { isAccessible = true }
            .set(null, cached)
    }
}
