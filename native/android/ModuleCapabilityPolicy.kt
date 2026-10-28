package dev.omniflow.omniflow

/** A capability belongs to one optional module, never to the caller. */
internal enum class ExternalHandoff {
    NONE, VIEW_MEDIA, VIEW_WEB, SHARE_TEXT, SHARE_LINK
}

internal data class CapabilityResolution(
    val capability: String,
    val ownerId: String?,
    val internalAvailable: Boolean,
    val externalHandoff: ExternalHandoff
) {
    val canOfferExternal: Boolean get() = !internalAvailable && externalHandoff != ExternalHandoff.NONE
}

/**
 * Pure contract for capability negotiation. `installed` is the discovered set,
 * not a wish-list and not a module toggle. The current monolithic host passes
 * its bundled set; a future signed-package discovery provider will supply the
 * actual installed IDs without changing module callers.
 *
 * An external handoff is a user-selected approximation, never proof that the
 * other application completed a save, download, AI action or Reader view.
 */
internal object ModuleCapabilityPolicy {
    private val external = mapOf(
        "web.open" to ExternalHandoff.VIEW_WEB,
        "web.reader" to ExternalHandoff.VIEW_WEB,
        "media.play" to ExternalHandoff.VIEW_MEDIA,
        "media.download" to ExternalHandoff.SHARE_LINK,
        "notes.save" to ExternalHandoff.SHARE_TEXT,
        "tasks.create" to ExternalHandoff.SHARE_TEXT,
        "ai.summarize" to ExternalHandoff.SHARE_TEXT,
        "feeds.open_article" to ExternalHandoff.VIEW_WEB
    )

    fun resolve(
        capability: String,
        installed: Set<String>,
        disabled: Set<String> = emptySet()
    ): CapabilityResolution {
        val owner = ModuleCatalog.modules.firstOrNull { capability in it.capabilities }
        val available = owner != null && owner.id in installed &&
            ModuleCatalog.isEnabled(owner.id, disabled)
        return CapabilityResolution(
            capability = capability,
            ownerId = owner?.id,
            internalAvailable = available,
            externalHandoff = if (owner != null) external[capability] ?: ExternalHandoff.NONE
                else ExternalHandoff.NONE
        )
    }

    /** Transitional monolithic build only. Not an installation detector. */
    fun bundledModuleIds(): Set<String> = ModuleCatalog.modules.mapTo(mutableSetOf()) { it.id }
}
