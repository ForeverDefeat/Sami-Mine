import { test } from 'node:test';
import assert from 'node:assert/strict';
import { summarizeSyncTelemetry, STALE_AFTER_MS } from '../telemetry.mjs';

const NOW = 1_800_000_000_000;
const HOUR = 3_600_000;
const report = (ownerUid, extra = {}) => ({ ownerUid, organizationId: 'mine-a', appVersionCode: 3, pending: 0, attention: 0, rejected: 0,
  oldestPendingAgeMs: 0, windowDelivered: 0, windowAttempts: 0, latencyAvgMs: 0, latencyMaxMs: 0, reportedAtMillis: NOW - HOUR, ...extra });
const workers = ['ana', 'beto', 'caro', 'dani', 'eva'].map(uid => ({ uid, name: uid.toUpperCase(), area: 'Mina' }));

test('aggregates phones into organization indicators', () => {
  const { summary, rows } = summarizeSyncTelemetry(workers, [
    report('ana', { windowDelivered: 8, windowAttempts: 10, latencyAvgMs: 1000, latencyMaxMs: 4000 }),
    report('beto', { windowDelivered: 2, windowAttempts: 2, latencyAvgMs: 6000, latencyMaxMs: 9000, pending: 3, attention: 1, oldestPendingAgeMs: 2 * HOUR, appVersionCode: 2 }),
    report('caro', { pending: 1, rejected: 1, oldestPendingAgeMs: HOUR }),
    report('dani', { pending: 2, oldestPendingAgeMs: HOUR, reportedAtMillis: NOW - STALE_AFTER_MS - HOUR }),
  ], NOW);
  assert.deepEqual(summary, {
    workers: 5, reporting: 4, withoutReport: 1, stale: 1, pending: 6, attention: 1, rejected: 1,
    oldestPendingAgeMs: HOUR + STALE_AFTER_MS + HOUR, delivered: 10, attempts: 12, successRate: 0.833,
    latencyAvgMs: 2000, latencyMaxMs: 9000, appVersions: { 2: 1, 3: 3 },
  });
  assert.deepEqual(rows.map(r => [r.uid, r.state]), [['caro', 'REJECTED'], ['beto', 'ATTENTION'], ['dani', 'STALE'], ['eva', 'NO_REPORT'], ['ana', 'OK']]);
  // Pending results keep aging while the phone stays silent.
  assert.equal(rows.find(r => r.uid === 'beto').oldestPendingAgeMs, 3 * HOUR);
});

test('reports without activity or from unknown accounts do not distort the indicators', () => {
  const { summary, rows } = summarizeSyncTelemetry(workers.slice(0, 1), [report('ana'), report('intruso', { pending: 99 })], NOW);
  assert.equal(summary.successRate, null);
  assert.equal(summary.latencyAvgMs, null);
  assert.equal(summary.pending, 0);
  assert.deepEqual(rows.map(r => r.uid), ['ana']);
  assert.deepEqual(summarizeSyncTelemetry([], [], NOW).summary.latencyMaxMs, null);
});

test('returns technical fields only', () => {
  const { rows } = summarizeSyncTelemetry(workers.slice(0, 1), [report('ana', { summaryJson: 'secreto' })], NOW);
  assert.deepEqual(Object.keys(rows[0]).sort(), ['appVersionCode', 'area', 'attention', 'lastReportMillis', 'latencyAvgMs', 'latencyMaxMs', 'name',
    'oldestPendingAgeMs', 'pending', 'rejected', 'reported', 'state', 'uid', 'windowAttempts', 'windowDelivered']);
});
