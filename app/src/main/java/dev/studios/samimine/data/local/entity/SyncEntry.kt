package dev.studios.samimine.data.local.entity

import androidx.room.Entity

/**
 * One closed result waiting to reach Firestore. States: PENDING, SENDING, SYNCED, ATTENTION (retryable
 * failure) and REJECTED (inconsistent delivery that needs review). The timestamps feed the sync telemetry:
 * queuedAtMillis when the result was closed on the phone, syncedAtMillis when the server confirmed it.
 * Rows created before database version 8 have no timestamps and are left out of latency figures.
 */
@Entity(tableName = "sync_queue", primaryKeys = ["kind", "runId"])
data class SyncEntry(
    val kind: String, val runId: String, val workerId: String,
    val state: String = "PENDING", val attempts: Int = 0, val error: String? = null,
    val queuedAtMillis: Long? = null, val syncedAtMillis: Long? = null,
)
