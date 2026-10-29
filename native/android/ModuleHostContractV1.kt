package dev.omniflow.omniflow

/**
 * Core ABI v1: immutable module identifiers and routes.
 *
 * These names are product-owned, not loaded from ZIP metadata, user input,
 * or a remote catalog. No optional class is referenced here.
 *
 * Native Android system components (MediaSessionService, launcher, alarm)
 * remain distinct from the generic screen/job hosts and require explicit
 * manifest support before their ZIP can be marked operational.
 */
object ModuleHostContractV1 {
    const val VERSION = 1
    const val MIN_CORE_VERSION_CODE = 11L
    const val ENTRY_CLASS = "dev.omniflow.modules.HostedModuleEntry"

    private val screens: Map<String, Set<String>> = mapOf(
        "rss" to setOf("feeds", "article", "sources", "cards"),
        "notes" to setOf("library", "editor", "reader", "content"),
        "todo" to setOf("list", "detail", "reminders"),
        "ai" to setOf("chat", "history", "settings"),
        "actions" to setOf("review", "runs", "flows")
    )
    private val jobs: Map<String, Set<String>> = mapOf(
        "rss" to setOf("refresh"),
        "notes" to setOf("index"),
        "todo" to setOf("reconcile"),
        "actions" to setOf("reconcile")
    )

    /** All product modules are cataloged once, but being known is not proof of readiness. */
    val moduleIds: Set<String> = setOf(
        "browser", "media", "rss", "notes", "todo", "ai", "actions", "home"
    )

    /** Generic ZIP screen/job ABI, not full implementation availability. */
    val genericIds: Set<String> get() = screens.keys

    fun acceptsScreen(moduleId: String?, route: String?): Boolean =
        moduleId != null && route != null && screens[moduleId]?.contains(route) == true

    fun acceptsJob(moduleId: String?, action: String?): Boolean =
        moduleId != null && action != null && jobs[moduleId]?.contains(action) == true

    fun acceptsOpaqueToken(token: String?): Boolean =
        token != null && token.length in 1..96 &&
            token.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    fun entryClass(moduleId: String?): String? =
        if (moduleId in genericIds) ENTRY_CLASS else null

    /**
     * System components must be predeclared in the base APK. These are exact,
     * immutable class identities, never a name provided by a downloaded ZIP.
     * Only API 28+ can instantiate them through AppComponentFactory.
     */
    private val systemComponents = mapOf(
        "media" to setOf(
            "dev.omniflow.omniflow.MediaPlayerActivity",
            "dev.omniflow.omniflow.MediaDownloadsActivity",
            "dev.omniflow.omniflow.MediaShareActivity",
            "dev.omniflow.omniflow.MediaPlaybackService",
            "dev.omniflow.omniflow.MediaDownloadService",
            "dev.omniflow.omniflow.PlayerPipActionReceiver",
            "androidx.media3.exoplayer.scheduler.PlatformScheduler\$PlatformSchedulerService"
        ),
        "home" to setOf("dev.omniflow.omniflow.OmniHomeActivity")
    )

    fun systemOwner(className: String?): String? =
        systemComponents.entries.firstOrNull { className in it.value }?.key

    fun systemComponentNames(moduleId: String): Set<String> =
        systemComponents[moduleId].orEmpty()

    /** Generic hosts cannot impersonate these Android service/launcher roles. */
    fun needsSpecialSystemHost(moduleId: String?): Boolean =
        moduleId in systemComponents
}
