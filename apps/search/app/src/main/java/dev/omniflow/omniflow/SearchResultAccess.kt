package dev.omniflow.omniflow

/** The same predicate guards retained rows, queued clicks and personal result projection. */
internal object SearchResultAccess {
    fun canExecute(active: Boolean, currentGeneration: Long, renderedGeneration: Long,
                   currentQuery: String, renderedQuery: String): Boolean =
        active && currentGeneration == renderedGeneration && currentQuery == renderedQuery

    fun permitted(kind: String, contacts: Boolean, calendar: Boolean): Boolean = when (kind) {
        "contact" -> contacts
        "calendar" -> calendar
        else -> true
    }
}
