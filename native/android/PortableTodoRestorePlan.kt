package dev.omniflow.omniflow

/** Private scheduler receipt; NEVER written to Tasks/tasks.json or Calendar/events.ics. */
internal data class PortableTodoAlarmReceipt(
    val itemId: String,
    val itemRevision: Long,
    val triggerAt: Long,
    val authorityHeadSha256: String,
    val scheduleGeneration: Long,
    /** Private-only fired state prevents duplicate notifications after reboot. */
    val state: String = "scheduled"
)

internal data class PortableTodoAlarmRequest(
    val itemId: String,
    val itemRevision: Long,
    val triggerAt: Long,
    val authorityHeadSha256: String,
    val nextScheduleGeneration: Long,
    val exactIfAllowed: Boolean
)

internal data class PortableTodoAlarmPlan(
    val cancelIds: Set<String>,
    val arm: List<PortableTodoAlarmRequest>,
    val skipped: Map<String, String>,
    val blocked: String? = null
)

/**
 * Pure reconciliation plan, no side effects. B2 executor must:
 *  1. Require a durable S00 verified FILE_PRIMARY commit receipt.
 *  2. Cancel obsolete alarms, persist monotonically increasing local generation
 *     before arming, and match that generation + business revision on delivery.
 *  3. On boot, run with rearmAfterBoot=true; do NOT create recurring tasks here.
 *  4. On revoked SAF permission, cancel stale alarms but preserve all source data.
 */
internal object PortableTodoReminderPlan {
    private val sha = Regex("[0-9a-f]{64}")

    fun build(
        snapshot: PortableTodoSnapshot?,
        authorityState: String,
        authorityHeadSha256: String?,
        previous: List<PortableTodoAlarmReceipt>,
        nowMillis: Long,
        optedIn: Boolean,
        notificationsGranted: Boolean,
        exactAllowed: Boolean,
        rearmAfterBoot: Boolean = false
    ): PortableTodoAlarmPlan {
        if (nowMillis < 0) throw PortableTodoRejected("INVALID_TIMESTAMP")
        if (previous.size > 5000) throw PortableTodoRejected("TOO_MANY_ALARM_RECEIPTS")
        if (previous.map { it.itemId }.toSet().size != previous.size)
            throw PortableTodoRejected("DUPLICATE_ALARM_RECEIPT")
        val hash = Regex("[0-9a-f]{64}")
        for (receipt in previous) {
            if (receipt.itemRevision < 1 || receipt.triggerAt < 0 ||
                receipt.scheduleGeneration < 1 ||
                !hash.matches(receipt.authorityHeadSha256) ||
                receipt.state !in setOf("scheduled", "fired") ||
                !Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").matches(receipt.itemId))
                throw PortableTodoRejected("INVALID_ALARM_RECEIPT")
        }
        if (authorityState == "permission_lost" || authorityState == "missing") {
            return PortableTodoAlarmPlan(previous.map { it.itemId }.toSet(), emptyList(),
                emptyMap(), "AUTHORITY_UNAVAILABLE")
        }
        if (authorityState != "file_primary")
            return PortableTodoAlarmPlan(emptySet(), emptyList(), emptyMap(),
                "NO_FILE_PRIMARY_RECEIPT")
        if (snapshot == null || authorityHeadSha256 == null ||
            !sha.matches(authorityHeadSha256)) {
            return PortableTodoAlarmPlan(previous.map { it.itemId }.toSet(),
                emptyList(), emptyMap(), "AUTHORITY_UNAVAILABLE")
        }
        PortableTodoRules.validate(snapshot)
        if (!snapshot.source.complete) return PortableTodoAlarmPlan(
            previous.map { it.itemId }.toSet(), emptyList(), emptyMap(),
            "INCOMPLETE_SOURCE_SNAPSHOT")
        val past = previous.associateBy { it.itemId }
        if (!optedIn || !notificationsGranted) {
            return PortableTodoAlarmPlan(past.keys, emptyList(),
                emptyMap(), if (!optedIn) "USER_NOT_OPTED_IN" else "NOTIFICATION_PERMISSION_REQUIRED")
        }
        val eligible = snapshot.tasks.filter {
            it.deletedAt == null && it.completedAt == null && it.remind
        }
        if (eligible.size > 5000) return PortableTodoAlarmPlan(
            previous.map { it.itemId }.toSet(), emptyList(), emptyMap(),
            "TOO_MANY_REMINDERS")
        val skipped = mutableMapOf<String, String>()
        val needed = mutableMapOf<String, Long>()
        for (item in eligible) {
            val instants = PortableTodoRules.wallClockInstants(
                item.dueDate!!, item.dueTime!!, item.zone
            )
            if (instants.size != 1) {
                skipped[item.id] = "AMBIGUOUS_DST_DUE"
                continue
            }
            val trigger = item.snoozeUntil?.takeIf { it > nowMillis } ?: instants.single()
            if (trigger <= nowMillis) {
                skipped[item.id] = "PAST_DUE"
            } else {
                needed[item.id] = trigger
            }
        }
        val currentById = snapshot.tasks.associateBy { it.id }
        val toCancel = past.keys.filterTo(mutableSetOf()) { id ->
            val item = currentById[id]
            val receipt = past.getValue(id)
            item == null || needed[id] != receipt.triggerAt ||
                item.revision != receipt.itemRevision ||
                receipt.authorityHeadSha256 != authorityHeadSha256
        }
        val requests = mutableListOf<PortableTodoAlarmRequest>()
        for (item in eligible) {
            val trigger = needed[item.id] ?: continue
            val old = past[item.id]
            if (old?.state == "fired" && old.itemRevision == item.revision &&
                old.triggerAt == trigger) {
                skipped[item.id] = "ALREADY_FIRED"
                continue
            }
            val unchanged = old != null && item.id !in toCancel
            if (unchanged && !rearmAfterBoot) continue
            if (old != null && rearmAfterBoot) toCancel += item.id
            val nextGeneration = (old?.scheduleGeneration ?: 0L) + 1L
            if (nextGeneration < 1) throw PortableTodoRejected("GENERATION_OVERFLOW")
            requests += PortableTodoAlarmRequest(
                item.id, item.revision, trigger, authorityHeadSha256,
                nextGeneration, exactAllowed
            )
        }
        return PortableTodoAlarmPlan(toCancel, requests, skipped)
    }
}
