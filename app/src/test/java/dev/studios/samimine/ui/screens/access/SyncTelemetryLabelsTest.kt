package dev.studios.samimine.ui.screens.access

import org.junit.Assert.assertEquals
import org.junit.Test

class SyncTelemetryLabelsTest {
    @Test fun durationsReadNaturally() {
        assertEquals("menos de 1 min", durationLabel(59_000))
        assertEquals("12 min", durationLabel(12 * 60_000L))
        assertEquals("3 h 5 min", durationLabel(3 * 3_600_000L + 5 * 60_000L))
        assertEquals("4 días", durationLabel(4 * 86_400_000L + 1))
    }

    @Test fun everyServerStateHasALabel() {
        listOf("REJECTED", "ATTENTION", "STALE", "PENDING", "NO_REPORT").forEach { assert(syncHealthLabel(it) != syncHealthLabel("OK")) }
        assertEquals("Al día", syncHealthLabel("OK"))
        assertEquals("Rechazado: requiere revisión", syncLabel("REJECTED"))
    }
}
