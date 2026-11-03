package dev.omniflow.omniflow

/** A reconciliation view, never an authorization or a pin operation. */
internal object SearchPinAuditPolicy {
    enum class State { MATCHED, ORPHAN, MISSING_RECEIPT, CHANGED, STALE_RECEIPT, UNPINNED, DISABLED }
    data class Local(val key: String, val label: String, val proof: String?)
    data class SystemPin(val key: String, val label: String, val proof: String, val enabled: Boolean)
    data class Row(val key: String, val local: Local?, val system: SystemPin?, val state: State)
    fun inspect(local: List<Local>, system: List<SystemPin>): List<Row> {
        require(local.size <= 128 && system.size <= 2048)
        require(local.map { it.key }.distinct().size == local.size)
        require(system.map { it.key }.distinct().size == system.size)
        val l = local.associateBy { it.key }; val s = system.associateBy { it.key }
        return (l.keys + s.keys).sorted().map { key ->
            val a = l[key]; val b = s[key]
            val state = when {
                b != null && !b.enabled -> State.DISABLED
                a == null -> State.ORPHAN
                b == null && a.proof != null -> State.STALE_RECEIPT
                b == null -> State.UNPINNED
                a.proof == null -> State.MISSING_RECEIPT
                a.proof != b.proof || a.label != b.label -> State.CHANGED
                else -> State.MATCHED
            }
            Row(key, a, b, state)
        }
    }
    fun mayRecover(row: Row): Boolean = row.system?.enabled == true && row.state in
        setOf(State.ORPHAN, State.MISSING_RECEIPT, State.CHANGED)
    fun mayClearProof(row: Row): Boolean = row.state == State.STALE_RECEIPT
}
