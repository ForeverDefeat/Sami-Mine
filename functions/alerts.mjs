/** Values are derived from stored completed results, never from client-supplied thresholds. */
export function evaluateStoredResult(result, rules) {
  if (!result?.complete || result.status !== 'COMPLETED') return [];
  let root; try { root = JSON.parse(result.summaryJson); } catch { return []; }
  const metrics = Array.isArray(root.storedMetrics) ? Object.fromEntries(root.storedMetrics.filter(x => typeof x?.key === 'string').map(x => [x.key,x.value])) : root.metrics?.values ?? root.metrics ?? (typeof root.total === 'number' ? { total: root.total } : {});
  const match = (operator, value, threshold) => ({ ABOVE: value > threshold, AT_OR_ABOVE: value >= threshold, BELOW: value < threshold, AT_OR_BELOW: value <= threshold })[operator] === true;
  return rules.filter(r => /^[A-Za-z][A-Za-z0-9]{0,63}$/.test(r.metricKey) && typeof metrics[r.metricKey] === 'number' && Number.isFinite(metrics[r.metricKey]) && Number.isFinite(r.value) && match(r.operator, metrics[r.metricKey], r.value))
    .map(r => ({ metricKey: r.metricKey, observedValue: metrics[r.metricKey], operator: r.operator, thresholdValue: r.value }));
}

export async function ensureAlerts(db, workerUid, runId, createdBy = 'server') {
  const worker = db.collection('users').doc(workerUid);
  const [person, result] = await Promise.all([worker.get(), worker.collection('results').doc(runId).get()]);
  if (!person.exists || !result.exists) return;
  const organizationId = person.get('organizationId');
  const org = db.collection('organizations').doc(organizationId);
  const settings = await org.collection('thresholdSettings').doc('active').get();
  const version = settings.get('version');
  if (!Number.isSafeInteger(version) || version < 1) return;
  const config = await org.collection('thresholdVersions').doc(String(version)).get();
  const rules = config.get('rules');
  if (!Array.isArray(rules)) return;
  for (const row of evaluateStoredResult(result.data(), rules)) {
    try { await worker.collection('alerts').doc(runId + '_' + row.metricKey).create({ ...row, workerUid, runId, organizationId, thresholdVersion: version, createdBy, createdAtMillis: Date.now() }); }
    catch (e) { if (e.code !== 6 && e.code !== 'already-exists') throw e; }
  }
}
