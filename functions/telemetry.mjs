/**
 * Sync telemetry for the Administration "Monitor de seguimiento operativo" (doc_dashboards.md §3).
 * Phones report users/{uid}/telemetry/sync after each sync run; this module turns those reports into
 * organization-wide technical indicators. No cognitive data is read or returned.
 */
export const STALE_AFTER_MS = 24 * 60 * 60 * 1000;

const sum = (rows, key) => rows.reduce((total, row) => total + (row[key] ?? 0), 0);

/** Row state, most urgent first: REJECTED, ATTENTION, STALE (pending but silent > 24 h), PENDING, NO_REPORT, OK. */
function stateOf(row, now) {
  if (!row.reported) return 'NO_REPORT';
  if (row.rejected > 0) return 'REJECTED';
  if (row.attention > 0) return 'ATTENTION';
  if (row.pending > 0 && now - row.lastReportMillis > STALE_AFTER_MS) return 'STALE';
  if (row.pending > 0) return 'PENDING';
  return 'OK';
}
const ORDER = ['REJECTED', 'ATTENTION', 'STALE', 'PENDING', 'NO_REPORT', 'OK'];

/**
 * @param workers active WORKER profiles of the organization ({ uid, name, area })
 * @param reports telemetry documents ({ ownerUid, ..., reportedAtMillis })
 */
export function summarizeSyncTelemetry(workers, reports, now = Date.now()) {
  const byOwner = new Map(reports.map(report => [report.ownerUid, report]));
  const rows = workers.map(worker => {
    const report = byOwner.get(worker.uid);
    if (!report) return { uid: worker.uid, name: worker.name ?? worker.uid, area: worker.area ?? '', reported: false };
    const silentFor = Math.max(0, now - report.reportedAtMillis);
    return {
      uid: worker.uid, name: worker.name ?? worker.uid, area: worker.area ?? '', reported: true,
      appVersionCode: report.appVersionCode, lastReportMillis: report.reportedAtMillis,
      pending: report.pending, attention: report.attention, rejected: report.rejected,
      // The oldest pending result keeps aging while the phone is offline and cannot report.
      oldestPendingAgeMs: report.pending > 0 ? report.oldestPendingAgeMs + silentFor : 0,
      windowDelivered: report.windowDelivered, windowAttempts: report.windowAttempts,
      latencyAvgMs: report.latencyAvgMs, latencyMaxMs: report.latencyMaxMs,
    };
  }).map(row => ({ ...row, state: stateOf(row, now) }))
    .sort((a, b) => ORDER.indexOf(a.state) - ORDER.indexOf(b.state) || (b.oldestPendingAgeMs ?? 0) - (a.oldestPendingAgeMs ?? 0) || a.name.localeCompare(b.name));

  const reported = rows.filter(row => row.reported);
  const delivered = sum(reported, 'windowDelivered');
  const attempts = sum(reported, 'windowAttempts');
  const versions = {};
  for (const row of reported) versions[row.appVersionCode] = (versions[row.appVersionCode] ?? 0) + 1;
  return {
    windowDays: 7,
    summary: {
      workers: rows.length,
      reporting: reported.length,
      withoutReport: rows.length - reported.length,
      stale: rows.filter(row => row.state === 'STALE').length,
      pending: sum(reported, 'pending'),
      attention: sum(reported, 'attention'),
      rejected: sum(reported, 'rejected'),
      oldestPendingAgeMs: Math.max(0, ...reported.map(row => row.oldestPendingAgeMs)),
      delivered,
      attempts,
      // Share of send attempts that ended confirmed by the server (null without activity in the window).
      successRate: attempts > 0 ? Math.round((delivered / attempts) * 1000) / 1000 : null,
      // Weighted by deliveries so that busy phones count more than idle ones.
      latencyAvgMs: delivered > 0 ? Math.round(reported.reduce((total, row) => total + row.latencyAvgMs * row.windowDelivered, 0) / delivered) : null,
      latencyMaxMs: reported.length ? Math.max(0, ...reported.map(row => row.latencyMaxMs)) : null,
      appVersions: versions,
    },
    rows,
  };
}
