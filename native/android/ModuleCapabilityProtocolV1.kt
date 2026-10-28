package dev.omniflow.omniflow

/**
 * Core-owned v1 capability discovery and wire-envelope contract.
 * Discovery is not a promise of module installation or execution. Implementations
 * remain behind the existing trusted feature ports / explicit Activity entry points.
 */
internal object ModuleCapabilityProtocolV1 {
    const val VERSION = 1
    const val MAX_REQUEST_ID_LENGTH = 96

    object Code {
        const val AVAILABLE = "AVAILABLE"
        const val UNKNOWN_CAPABILITY = "UNKNOWN_CAPABILITY"
        const val MODULE_NOT_INSTALLED = "MODULE_NOT_INSTALLED"
        const val MODULE_DISABLED = "MODULE_DISABLED"
        const val MODULE_INCOMPATIBLE = "MODULE_INCOMPATIBLE"
        const val PERMISSION_DENIED = "PERMISSION_DENIED"
        const val USER_CANCELLED = "USER_CANCELLED"
        const val INVALID_ARGUMENTS = "INVALID_ARGUMENTS"
        const val EXECUTION_FAILED = "EXECUTION_FAILED"
        const val HOST_DETACHED = "HOST_DETACHED"
    }

    val coreCapabilities: Set<String> = setOf(
        "router.open", "module.catalog", "storage.saf", "system.external_media_open"
    )

    data class Discovery(
        val capabilityId: String,
        val moduleId: String?,
        val code: String,
        val interfaceVersion: Int = VERSION
    ) {
        val available: Boolean get() = code == Code.AVAILABLE
        fun toWire(): Map<String, Any?> = mapOf(
            "schemaVersion" to VERSION,
            "capabilityId" to capabilityId,
            "moduleId" to moduleId,
            "interfaceVersion" to interfaceVersion,
            "available" to available,
            "code" to code
        )
    }

    /** Common envelope for future inter-module calls; each port still checks its own schema. */
    data class Request(
        val requestId: String,
        val capabilityId: String,
        val interfaceVersion: Int,
        val arguments: Map<String, Any?>
    ) {
        fun hasValidEnvelope(): Boolean =
            requestId.length in 1..MAX_REQUEST_ID_LENGTH &&
                requestId.all { it.isLetterOrDigit() || it == '_' || it == '-' } &&
                capabilityId.matches(Regex("[a-z][a-z0-9_.]{1,95}")) &&
                arguments.size <= 32 && arguments.keys.all {
                    it.matches(Regex("[a-z][a-zA-Z0-9_]{0,63}"))
                }
    }

    data class Receipt(
        val requestId: String,
        val capabilityId: String,
        val code: String,
        val data: Map<String, Any?> = emptyMap()
    ) {
        fun toWire(): Map<String, Any?> = mapOf(
            "schemaVersion" to VERSION,
            "requestId" to requestId,
            "capabilityId" to capabilityId,
            "ok" to (code == Code.AVAILABLE),
            "code" to code,
            "data" to if (code == Code.AVAILABLE) data else emptyMap<String, Any?>()
        )
    }

    fun resolve(
        capabilityId: String?, installedModules: Set<String>,
        disabledModules: Set<String>, requestedVersion: Int = VERSION
    ): Discovery {
        val id = capabilityId.orEmpty()
        if (id in coreCapabilities) return Discovery(
            id, "core", if (requestedVersion == VERSION) Code.AVAILABLE else Code.MODULE_INCOMPATIBLE
        )
        val provider = ModuleCatalog.modules.firstOrNull { id in it.capabilities }
            ?: return Discovery(id, null, Code.UNKNOWN_CAPABILITY)
        val code = when {
            provider.id !in installedModules -> Code.MODULE_NOT_INSTALLED
            provider.canDisable && provider.id in disabledModules -> Code.MODULE_DISABLED
            requestedVersion != VERSION -> Code.MODULE_INCOMPATIBLE
            else -> Code.AVAILABLE
        }
        return Discovery(id, provider.id, code)
    }

    fun discover(installedModules: Set<String>, disabledModules: Set<String>): List<Map<String, Any?>> =
        (coreCapabilities + ModuleCatalog.modules.flatMap { it.capabilities })
            .sorted().map { resolve(it, installedModules, disabledModules).toWire() }

    fun checkRequest(
        request: Request, installedModules: Set<String>, disabledModules: Set<String>
    ): String {
        if (!request.hasValidEnvelope()) return Code.INVALID_ARGUMENTS
        return resolve(request.capabilityId, installedModules,
            disabledModules, request.interfaceVersion).code
    }
}
