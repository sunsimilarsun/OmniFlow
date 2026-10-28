package dev.omniflow.omniflow

/** Pure-JVM checks for optional providers and non-equivalent fallback contracts. */
internal object ModuleCapabilityPolicyChecks {
    fun runAll(): Int {
        var passed = 0
        fun checkCase(ok: Boolean) { check(ok); passed++ }
        val bundled = ModuleCapabilityPolicy.bundledModuleIds()
        checkCase(bundled.size == ModuleCatalog.modules.size)
        checkCase(ModuleCapabilityPolicy.resolve("media.play", bundled).internalAvailable)
        checkCase(!ModuleCapabilityPolicy.resolve("media.play", bundled - "media").internalAvailable)
        checkCase(ModuleCapabilityPolicy.resolve("media.play", bundled - "media").canOfferExternal)
        checkCase(ModuleCapabilityPolicy.resolve("media.play", bundled - "media").externalHandoff == ExternalHandoff.VIEW_MEDIA)
        checkCase(ModuleCapabilityPolicy.resolve("web.reader", bundled - "browser").externalHandoff == ExternalHandoff.VIEW_WEB)
        checkCase(ModuleCapabilityPolicy.resolve("web.reader", bundled, setOf("browser")).canOfferExternal)
        checkCase(ModuleCapabilityPolicy.resolve("notes.save", bundled - "notes").externalHandoff == ExternalHandoff.SHARE_TEXT)
        checkCase(ModuleCapabilityPolicy.resolve("media.download", bundled - "media").externalHandoff == ExternalHandoff.SHARE_LINK)
        checkCase(ModuleCapabilityPolicy.resolve("tasks.create", bundled - "todo").canOfferExternal)
        checkCase(!ModuleCapabilityPolicy.resolve("actions.execute", bundled - "actions").canOfferExternal)
        checkCase(!ModuleCapabilityPolicy.resolve("unregistered.capability", bundled).canOfferExternal)
        checkCase(ModuleCapabilityPolicy.resolve("unregistered.capability", bundled).ownerId == null)
        checkCase(!ModuleCapabilityPolicy.resolve("web.open", emptySet()).internalAvailable)
        checkCase(ModuleCapabilityPolicy.resolve("ai.summarize", bundled - "ai").externalHandoff == ExternalHandoff.SHARE_TEXT)
        return passed
    }
}
