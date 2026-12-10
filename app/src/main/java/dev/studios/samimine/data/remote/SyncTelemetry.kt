package dev.studios.samimine.data.remote

import dev.studios.samimine.data.local.entity.SyncEntry
import kotlin.math.roundToLong

/**
 * Technical health of one phone's send queue, reported to users/{uid}/telemetry/sync after each sync run.
 * Only counts and durations: no results, metrics or answers (Administration must not see cognitive data).
 * Delivery figures cover the last [WINDOW_MS]; latency is closing on the phone → confirmation by the server.
 */
data class SyncTelemetry(
    val pending: Int, val attention: Int, val rejected: Int, val oldestPendingAgeMs: Long,
    val windowDelivered: Int, val windowAttempts: Int, val latencyAvgMs: Long, val latencyMaxMs: Long,
) {
    companion object {
        const val WINDOW_MS = 7L * 24 * 60 * 60 * 1000
        /** Upper bounds enforced by the Firestore rules as well. */
        const val MAX_COUNT = 1_000_000
        const val MAX_DURATION_MS = 3_650L * 24 * 60 * 60 * 1000

        fun from(entries: List<SyncEntry>, now: Long): SyncTelemetry {
            val open = entries.filter { it.state != "SYNCED" }
            val delivered = entries.filter { it.state == "SYNCED" && it.syncedAtMillis != null && it.syncedAtMillis >= now - WINDOW_MS }
            val latencies = delivered.mapNotNull { entry -> entry.queuedAtMillis?.let { duration(entry.syncedAtMillis!! - it) } }
            // A confirmed entry took at least one send; open entries count the sends that have failed so far.
            val attempts = delivered.sumOf { it.attempts.coerceAtLeast(1).toLong() } + open.sumOf { it.attempts.coerceAtLeast(0).toLong() }
            return SyncTelemetry(
                pending = count(open.size.toLong()),
                attention = count(open.count { it.state == "ATTENTION" }.toLong()),
                rejected = count(open.count { it.state == "REJECTED" }.toLong()),
                oldestPendingAgeMs = open.mapNotNull { it.queuedAtMillis }.minOrNull()?.let { duration(now - it) } ?: 0,
                windowDelivered = count(delivered.size.toLong()),
                windowAttempts = count(maxOf(attempts, delivered.size.toLong())),
                latencyAvgMs = if (latencies.isEmpty()) 0 else duration(latencies.average().roundToLong()),
                latencyMaxMs = latencies.maxOrNull() ?: 0,
            )
        }
        private fun count(value: Long) = value.coerceIn(0, MAX_COUNT.toLong()).toInt()
        // Phone clocks can move backwards; negative or absurd durations are clamped, never sent.
        private fun duration(value: Long) = value.coerceIn(0, MAX_DURATION_MS)
    }
}
