package dev.omniflow.omniflow

/** Pure Kotlin/JVM tests; no Android services or feature implementations needed. */
internal object ModuleCapabilityProtocolChecks {
    fun runAll(): Int {
        var checks = 0
        fun checkCase(value: Boolean) { check(value); checks++ }
        val installed = ModuleCatalog.modules.map { it.id }.toSet()
        val caps = ModuleCatalog.modules.flatMap { it.capabilities }
        checkCase(caps.toSet().size == caps.size)
        checkCase((caps.toSet() intersect ModuleCapabilityProtocolV1.coreCapabilities).isEmpty())
        checkCase(ModuleCapabilityProtocolV1.discover(emptySet(), emptySet()).size ==
            caps.size + ModuleCapabilityProtocolV1.coreCapabilities.size)
        for (cap in ModuleCapabilityProtocolV1.coreCapabilities) {
            val result = ModuleCapabilityProtocolV1.resolve(cap, emptySet(), emptySet())
            checkCase(result.available && result.moduleId == "core")
        }
        for (definition in ModuleCatalog.modules) {
            for (cap in definition.capabilities) {
                checkCase(ModuleCapabilityProtocolV1.resolve(cap, installed, emptySet()).available)
                val absent = ModuleCapabilityProtocolV1.resolve(cap, emptySet(), emptySet())
                checkCase(absent.code == ModuleCapabilityProtocolV1.Code.MODULE_NOT_INSTALLED)
                checkCase(absent.moduleId == definition.id)
                val incompatible = ModuleCapabilityProtocolV1.resolve(cap, installed, emptySet(), 2)
                checkCase(incompatible.code == ModuleCapabilityProtocolV1.Code.MODULE_INCOMPATIBLE)
            }
        }
        checkCase(ModuleCapabilityProtocolV1.resolve("web.open", installed, setOf("browser")).code ==
            ModuleCapabilityProtocolV1.Code.MODULE_DISABLED)
        checkCase(ModuleCapabilityProtocolV1.resolve("media.play", installed, setOf("media")).code ==
            ModuleCapabilityProtocolV1.Code.MODULE_DISABLED)
        checkCase(ModuleCapabilityProtocolV1.resolve("unregistered.operation", installed, emptySet()).code ==
            ModuleCapabilityProtocolV1.Code.UNKNOWN_CAPABILITY)
        val request = ModuleCapabilityProtocolV1.Request("req-17", "web.open", 1,
            mapOf("url" to "https://example.org"))
        checkCase(request.hasValidEnvelope())
        checkCase(ModuleCapabilityProtocolV1.checkRequest(request, installed, emptySet()) ==
            ModuleCapabilityProtocolV1.Code.AVAILABLE)
        checkCase(ModuleCapabilityProtocolV1.checkRequest(request.copy(requestId = "a b"), installed,
            emptySet()) == ModuleCapabilityProtocolV1.Code.INVALID_ARGUMENTS)
        checkCase(ModuleCapabilityProtocolV1.checkRequest(request.copy(interfaceVersion = 9), installed,
            emptySet()) == ModuleCapabilityProtocolV1.Code.MODULE_INCOMPATIBLE)
        val receipt = ModuleCapabilityProtocolV1.Receipt("req-17", "web.open",
            ModuleCapabilityProtocolV1.Code.PERMISSION_DENIED, mapOf("private" to "blocked"))
        checkCase(receipt.toWire()["ok"] == false)
        checkCase((receipt.toWire()["data"] as Map<*, *>).isEmpty())
        checkCase(ModuleCapabilityProtocolV1.Receipt("req-17", "web.open",
            ModuleCapabilityProtocolV1.Code.AVAILABLE).toWire()["ok"] == true)
        return checks
    }
}
