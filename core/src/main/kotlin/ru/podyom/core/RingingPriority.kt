package ru.podyom.core

/** One playback episode. Mission progress and clock rebasing must not restart it. */
@kotlinx.serialization.Serializable data class RingKey(val runId: String, val cycle: Int, val snoozes: Int)
val AlarmRun.ringKey: RingKey get() = RingKey(id, cycle, snoozes)

/** Reconstructs playback order using persisted occurrence times, independent of UI and process. */
object RingingPriority {
    fun ordered(runs: Iterable<AlarmRun>): List<AlarmRun> {
        val ringing = runs.filter { it.sounding }
        if (ringing.size < 2) return ringing
        // Every episode has the same lifetime. Order by its monotonic end on one boot,
        // falling back to wall time for the whole list when restoring legacy rows.
        val boot = ringing.first().bootCount
        val anchored = boot >= 0 && ringing.all { it.bootCount == boot && it.ringDeadlineElapsed != null }
        return ringing.sortedWith(compareByDescending<AlarmRun> {
            if (anchored) requireNotNull(it.ringDeadlineElapsed)
            else it.ringingSince ?: it.firedAt.takeIf { at -> at > 0 } ?: it.scheduledAt
        }.thenByDescending { it.scheduledAt }.thenBy { it.id })
    }

    fun next(runs: Iterable<AlarmRun>): AlarmRun? = ordered(runs).firstOrNull()
}

/** Recovery budget belongs to one selected ring, never to the service or the next alarm. */
data class AudioRecovery(val failures: Int = 0, val useFallback: Boolean = false) {
    val exhausted: Boolean get() = failures > RETRY_DELAYS_MILLIS.size
    val retryDelayMillis: Long get() = RETRY_DELAYS_MILLIS.getOrElse(failures - 1) { 0L }

    fun failed(canFallback: Boolean): AudioRecovery = copy(
        failures = (failures + 1).coerceAtMost(RETRY_DELAYS_MILLIS.size + 1),
        useFallback = useFallback || canFallback,
    )

    private companion object {
        val RETRY_DELAYS_MILLIS = listOf(250L, 1_000L, 3_000L)
    }
}
