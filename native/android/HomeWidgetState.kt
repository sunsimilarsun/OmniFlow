package dev.omniflow.omniflow

internal enum class HomeWidgetPhase { PLANNED, ALLOCATED, WAITING_BIND, WAITING_CONFIGURE, READY, ABORTING }
internal data class HomeWidgetTransaction(
    val token: String,
    val pageId: String,
    val provider: String,
    val userSerial: Long,
    val widgetId: Int = 0,
    val bindRequest: Int,
    val configureRequest: Int,
    val phase: HomeWidgetPhase = HomeWidgetPhase.PLANNED,
    val heightDp: Int = 180,
)
internal object HomeWidgetState {
    fun validate(t: HomeWidgetTransaction): HomeWidgetTransaction {
        require(HomeLayoutPolicy.validId(t.token) && HomeLayoutPolicy.validId(t.pageId))
        require(HomeLayoutPolicy.validComponent(t.provider) && t.userSerial >= 0)
        require(t.bindRequest in 8000..60000 && t.configureRequest == t.bindRequest + 1)
        require(t.heightDp in 80..1200)
        require(if (t.phase == HomeWidgetPhase.PLANNED) t.widgetId == 0 else t.widgetId > 0)
        return t
    }
    fun allocate(t: HomeWidgetTransaction, id: Int): HomeWidgetTransaction {
        require(t.phase == HomeWidgetPhase.PLANNED && id > 0)
        return validate(t.copy(widgetId = id, phase = HomeWidgetPhase.ALLOCATED))
    }
    fun accepts(t: HomeWidgetTransaction, request: Int, returnedId: Int?): Boolean =
        ((t.phase == HomeWidgetPhase.WAITING_BIND && request == t.bindRequest) ||
         (t.phase == HomeWidgetPhase.WAITING_CONFIGURE && request == t.configureRequest)) &&
            (returnedId == null || returnedId == t.widgetId)
    fun referenced(s: HomeLayoutSnapshot, t: HomeWidgetTransaction) = s.containsWidget(t.widgetId)
    fun canRelease(s: HomeLayoutSnapshot, t: HomeWidgetTransaction): Boolean =
        t.widgetId > 0 && !s.containsWidget(t.widgetId) && t.phase == HomeWidgetPhase.ABORTING
    // Bound is not configured: recovery from WAITING_CONFIGURE must ask the user.
    fun recover(t: HomeWidgetTransaction, layout: HomeLayoutSnapshot): String = when {
        referenced(layout, t) -> "CLEAR_COMMITTED_JOURNAL"
        t.phase == HomeWidgetPhase.PLANNED -> "REVIEW_ALLOCATION"
        t.phase == HomeWidgetPhase.ABORTING -> "RELEASE_OWNED_PENDING"
        layout.page(t.pageId) == null -> "PAGE_REMOVED"
        t.phase == HomeWidgetPhase.READY -> "COMMIT_READY"
        else -> "ASK_RESUME_OR_CANCEL"
    }
}
