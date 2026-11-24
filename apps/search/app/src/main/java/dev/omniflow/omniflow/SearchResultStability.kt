package dev.omniflow.omniflow

/** Retain still-authorized identities during a gesture; removals always take effect immediately. */
internal object SearchResultStability {
    fun order(previous: List<String>, incoming: List<String>, interacting: Boolean): List<String> {
        if (!interacting) return incoming
        val allowed = incoming.toHashSet()
        val retained = previous.filter { it in allowed }
        val retainedSet = retained.toHashSet()
        return retained + incoming.filterNot { it in retainedSet }
    }
}
