package dev.studios.samimine.data

import dev.studios.samimine.data.local.entity.SyncEntry
import dev.studios.samimine.data.remote.SyncTelemetry
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncTelemetryTest {
    private val now = 1_800_000_000_000L
    private val minute = 60_000L
    private fun entry(id: String, state: String, attempts: Int, queued: Long?, synced: Long? = null) =
        SyncEntry("PVT", id, "w1", state, attempts, null, queued, synced)

    @Test fun summarizesQueueDeliveriesAndLatency() {
        val report = SyncTelemetry.from(listOf(
            entry("a", "SYNCED", 1, now - 30 * minute, now - 20 * minute),   // 10 min, first try
            entry("b", "SYNCED", 3, now - 90 * minute, now - 60 * minute),   // 30 min, two failures first
            entry("c", "PENDING", 0, now - 5 * minute),
            entry("d", "ATTENTION", 2, now - 120 * minute),
            entry("e", "REJECTED", 1, now - 15 * minute),
        ), now)
        assertEquals(SyncTelemetry(pending = 3, attention = 1, rejected = 1, oldestPendingAgeMs = 120 * minute,
            windowDelivered = 2, windowAttempts = 1 + 3 + 0 + 2 + 1, latencyAvgMs = 20 * minute, latencyMaxMs = 30 * minute), report)
    }

    @Test fun ignoresOldDeliveriesAndLegacyRowsWithoutTimestamps() {
        val report = SyncTelemetry.from(listOf(
            entry("old", "SYNCED", 1, now - 9 * 24 * 60 * minute, now - 8 * 24 * 60 * minute),
            entry("legacy-synced", "SYNCED", 1, null, null),
            entry("legacy-pending", "PENDING", 0, null),
            entry("unknown-queue", "SYNCED", 1, null, now - minute),
        ), now)
        assertEquals(1, report.pending)
        assertEquals(0L, report.oldestPendingAgeMs)
        assertEquals(1, report.windowDelivered)   // only "unknown-queue" was confirmed inside the window
        assertEquals(0L, report.latencyAvgMs)       // ...but its queue time is unknown, so no latency
    }

    @Test fun clampsClockSkewAndEmptyQueues() {
        assertEquals(SyncTelemetry(0, 0, 0, 0, 0, 0, 0, 0), SyncTelemetry.from(emptyList(), now))
        val skewed = SyncTelemetry.from(listOf(
            entry("future", "SYNCED", 0, now + 10 * minute, now - minute),
            entry("ahead", "PENDING", 0, now + 5 * minute),
        ), now)
        assertEquals(0L, skewed.latencyMaxMs)
        assertEquals(0L, skewed.oldestPendingAgeMs)
        assertEquals(1, skewed.windowAttempts)      // a confirmed send counts as at least one attempt
    }
}
