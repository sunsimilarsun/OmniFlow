package dev.omniflow.omniflow

/** UI-owned ordering gate. Reject an old snapshot BEFORE it can cancel a newer merge job. */
internal class SearchResultRevision {
    private var accepted = 0L
    private var delivered = 0L
    fun reset() { accepted = 0L; delivered = 0L }
    fun accept(revision: Long): Boolean {
        if (revision <= accepted) return false
        accepted = revision
        return true
    }
    fun deliver(revision: Long): Boolean {
        if (revision != accepted || revision <= delivered) return false
        delivered = revision
        return true
    }
}
