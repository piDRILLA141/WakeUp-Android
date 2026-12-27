package ru.podyom.core

/**
 * A hidden check has no independent alarm until the current action finishes.
 * The blocker already owns a deadline (a ring is bounded by the one-hour limit).
 * The queue is settled inside the same transaction as the change of owner.
 */
object CheckQueue {
    private const val MIN_VISIBLE_MS = 30_000L

    fun deadline(r: AlarmRun): Long = if (r.state == RunState.WAITING_WAKE_CHECK)
        r.eventAt + r.plan.confirmSeconds * 1_000L else r.deadline

    fun isCheck(r: AlarmRun) = r.state == RunState.WAITING_WAKE_CHECK || r.state == RunState.WAKE_CHECK_ACTIVE

    /** Do not turn a delivery that was already late before the obstruction into another chance. */
    fun blocked(r: AlarmRun, from: Long?, until: Long) =
        from != null && isCheck(r) && r.heldCheckMillis == null && from < deadline(r) &&
            (r.state == RunState.WAKE_CHECK_ACTIVE || r.eventAt <= until)

    private fun hold(r: AlarmRun, remaining: Long, now: Long) =
        r.copy(state = RunState.WAKE_CHECK_ACTIVE, heldCheckMillis = remaining.coerceAtLeast(1L),
            eventAt = deadline(r), deadline = 0, version = r.version + 1, updatedAt = now)

    /** Input times have already been aligned to the current wall clock using elapsedRealtime. */
    fun changes(checks: List<AlarmRun>, now: Long, blockedFrom: Long?, ringing: Boolean): List<AlarmRun> {
        val pending = checks.filter { it.state == RunState.WAKE_CHECK_ACTIVE || blocked(it, blockedFrom, now) }
        if (pending.isEmpty()) return emptyList()
        val order = compareBy<AlarmRun> { it.eventAt }.thenBy { it.id }
        val visible = pending.filter { it.heldCheckMillis == null && it.state == RunState.WAKE_CHECK_ACTIVE }
            .minWithOrNull(order)
        val queued = pending.map { r ->
            if (r.heldCheckMillis != null) return@map r
            val window = r.plan.confirmSeconds * 1_000L
            val left = deadline(r) - now
            when {
                r.state == RunState.WAITING_WAKE_CHECK -> hold(r, window, now)
                visible != r && left > 0 -> hold(r, left.coerceAtMost(window), now)
                !blocked(r, blockedFrom, now) -> r
                // After a recovery window has been granted only its unused part can be paused.
                r.checkResumed -> hold(r, deadline(r) - maxOf(blockedFrom!!, r.deadline - window), now)
                left < minOf(window, MIN_VISIBLE_MS) -> hold(r, minOf(window, MIN_VISIBLE_MS), now)
                else -> r // Trial contract: short interruptions keep a usable original deadline.
            }
        }
        val resume = if (ringing || queued.any { it.heldCheckMillis == null }) null else queued.minWithOrNull(order)
        return queued.mapIndexedNotNull { i, r ->
            if (r == resume) {
                val end = now + requireNotNull(r.heldCheckMillis)
                r.copy(eventAt = end, deadline = end, heldCheckMillis = null, checkResumed = true,
                    version = r.version + 1, updatedAt = now)
            } else r.takeIf { it != pending[i] }
        }
    }
}
