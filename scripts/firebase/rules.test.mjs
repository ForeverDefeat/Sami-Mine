import { before, after, beforeEach, test } from 'node:test';
import { readFile } from 'node:fs/promises';
import { initializeTestEnvironment, assertSucceeds, assertFails } from '@firebase/rules-unit-testing';
import { doc, collection, setDoc, updateDoc, getDoc, getDocs, query, where, orderBy, limit, writeBatch, serverTimestamp, deleteDoc } from 'firebase/firestore';

let env;
const profile = (uid, role = 'WORKER', extra = {}) => ({ uid, role, name: uid, organizationId: 'mine-a', active: true, area: 'Demo', employment: 'Demo', wellbeingUid: role === 'WORKER' ? 'well' : null, ...extra });
const result = (extra = {}) => ({ ownerUid: 'a', organizationId: 'mine-a', kind: 'PVT', title: 'Reacción', status: 'COMPLETED', startedAtMillis: 100,
  summaryJson: '{"metrics":{"responses":3}}', chunkCount: 1, complete: false, ...extra });
const db = uid => env.authenticatedContext(uid).firestore();
const resultPath = 'users/a/results/PVT_run';
const configurationRoot = 'organizations/mine-a';
const batteryDraft = (extra = {}) => ({ name: 'Batería de prueba', modules: ['PVT', 'DSST'], revision: 1, schemaVersion: 1, ...extra });
const batteryVersion = (extra = {}) => ({ id: 'default', name: 'Batería de prueba', version: 1,
  organizationId: 'mine-a', modules: ['PVT', 'DSST'], protocols: { PVT: 'demo-pvt-v1', DSST: 'experimental-dsst-v1' }, schemaVersion: 1, ...extra });
async function publishConfiguration(client, value = batteryVersion()) {
  const batch = writeBatch(client);
  batch.set(doc(client, `${configurationRoot}/batteryVersions/${value.version}`), value);
  batch.set(doc(client, `${configurationRoot}/batterySettings/active`), { version: value.version, publishedDraftRevision: 1 });
  return batch.commit();
}
before(async () => {
  env = await initializeTestEnvironment({ projectId: 'demo-samimine', firestore: { rules: await readFile('firestore.rules', 'utf8') } });
});
after(async () => { await env?.cleanup(); });
beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async context => {
    const admin = context.firestore();
    for (const p of [profile('a'), profile('b'), profile('c', 'WORKER', { wellbeingUid: null }), profile('well', 'WELLBEING'), profile('other-well', 'WELLBEING'), profile('admin', 'ADMIN'), profile('foreign', 'WELLBEING', { organizationId: 'other' })])
      await setDoc(doc(admin, `users/${p.uid}`), p);
  });
});

test('Spark battery publishing requires admin, saved draft, valid protocol and atomic pointer', async () => {
  for (const uid of ['a','well','foreign','unknown']) {
    await assertFails(setDoc(doc(db(uid), configurationRoot + '/batteryDrafts/default'), batteryDraft()));
    await assertFails(getDoc(doc(db(uid), configurationRoot + '/batteryDrafts/default')));
    await assertFails(publishConfiguration(db(uid)));
  }
  const client = db('admin');
  await assertFails(publishConfiguration(client));
  await assertSucceeds(setDoc(doc(client, configurationRoot + '/batteryDrafts/default'), batteryDraft()));
  await assertSucceeds(getDoc(doc(client, configurationRoot + '/batteryDrafts/default')));
  await assertFails(publishConfiguration(client, batteryVersion({ protocols: {PVT:'forged',DSST:'experimental-dsst-v1'} })));
  await assertFails(publishConfiguration(client, batteryVersion({name:'unsaved'})));
  await assertSucceeds(publishConfiguration(client));
  await assertFails(publishConfiguration(client));
  await assertFails(updateDoc(doc(client, configurationRoot + '/batteryDrafts/default'), { revision: 3 }));
  await assertSucceeds(updateDoc(doc(client, configurationRoot + '/batteryDrafts/default'), { revision: 2 }));
  await assertFails(setDoc(doc(client, 'instrument_catalog/KSS'), {approved:true,version:'invented'}));
});
test('published configurations remain readable to the organization but immutable', async () => {
  await env.withSecurityRulesDisabled(async ctx => {
    await setDoc(doc(ctx.firestore(), configurationRoot + '/batteryVersions/1'), batteryVersion());
    await setDoc(doc(ctx.firestore(), configurationRoot + '/batterySettings/active'), {version:1});
  });
  await assertSucceeds(getDoc(doc(db('a'), configurationRoot + '/batteryVersions/1')));
  await assertFails(getDoc(doc(db('foreign'), configurationRoot + '/batteryVersions/1')));
  for (const uid of ['a','admin','well']) {
    await assertFails(updateDoc(doc(db(uid), configurationRoot + '/batteryVersions/1'), {name:'Changed'}));
    await assertFails(deleteDoc(doc(db(uid), configurationRoot + '/batteryVersions/1')));
    await assertFails(setDoc(doc(db(uid), configurationRoot + '/batterySettings/active'), {version:2}));
  }
});

async function publishTrial(client, revision = 1, extra = {}) {
  const batch = writeBatch(client);
  batch.set(doc(client, `${configurationRoot}/questionnaireVersions/${revision}`), {
    revision, organizationId: 'mine-a', editorUid: 'well', publishedAt: serverTimestamp(), trial: true, definitionJson: '[{}]', ...extra,
  });
  batch.set(doc(client, `${configurationRoot}/questionnaireSettings/active`), { revision });
  return batch.commit();
}

test('trial forms are published only by organization health staff, with immutable atomic revisions', async () => {
  for (const uid of ['a', 'admin', 'foreign', 'unknown']) await assertFails(publishTrial(db(uid)));
  await assertFails(publishTrial(env.unauthenticatedContext().firestore()));
  const well = db('well');
  await assertFails(setDoc(doc(well, `${configurationRoot}/questionnaireSettings/active`), { revision: 1 }));
  await assertFails(setDoc(doc(well, `${configurationRoot}/questionnaireVersions/1`), {
    revision: 1, organizationId: 'mine-a', editorUid: 'well', publishedAt: serverTimestamp(), trial: true, definitionJson: '[{}]',
  }));
  await assertSucceeds(publishTrial(well));
  for (const uid of ['a', 'well', 'admin']) await assertSucceeds(getDoc(doc(db(uid), `${configurationRoot}/questionnaireVersions/1`)));
  await assertFails(getDoc(doc(db('foreign'), `${configurationRoot}/questionnaireVersions/1`)));
  await assertFails(updateDoc(doc(well, `${configurationRoot}/questionnaireVersions/1`), { definitionJson: '[]' }));
  await assertFails(deleteDoc(doc(well, `${configurationRoot}/questionnaireVersions/1`)));
  await assertFails(publishTrial(well, 1));
  await assertFails(publishTrial(well, 3));
  for (const extra of [{ trial: false }, { editorUid: 'other-well' }, { organizationId: 'other' },
    { definitionJson: 'x'.repeat(100001) }, { extra: true }, { publishedAt: 1 }]) await assertFails(publishTrial(well, 2, extra));
  await assertSucceeds(publishTrial(well, 2));
  await assertFails(setDoc(doc(well, `${configurationRoot}/questionnaireSettings/active`), { revision: 1 }));
  await assertFails(setDoc(doc(well, `${configurationRoot}/questionnaireSettings/active`), { revision: 3, extra: true }));
});

test('preventive thresholds are versioned and private to occupational health', async () => {
  const well = db('well');
  const versionPath = `${configurationRoot}/thresholdVersions/1`;
  await assertSucceeds(setDoc(doc(well, versionPath), { organizationId: 'mine-a', version: 1, editorUid: 'well', updatedAtMillis: 100,
    rules: [{ metricKey: 'medianReactionMillis', operator: 'ABOVE', value: 500 }] }));
  await assertSucceeds(setDoc(doc(well, `${configurationRoot}/thresholdSettings/active`), { version: 1 }));
  await assertFails(getDoc(doc(db('a'), versionPath)));
  await assertFails(getDoc(doc(db('foreign'), versionPath)));
  await assertSucceeds(getDoc(doc(well, versionPath)));
  await assertFails(updateDoc(doc(well, versionPath), { updatedAtMillis: 200 }));
  await assertFails(setDoc(doc(well, `${configurationRoot}/thresholdVersions/3`), { organizationId: 'mine-a', version: 3, editorUid: 'well', updatedAtMillis: 200, rules: [] }));
});
test('preventive alerts are restricted to assigned wellbeing and completed results', async () => {
  const alertPath = 'users/a/alerts/PVT_run_medianReactionMillis';
  const alert = { workerUid: 'a', runId: 'PVT_run', organizationId: 'mine-a', metricKey: 'medianReactionMillis', observedValue: 600,
    operator: 'ABOVE', thresholdValue: 500, thresholdVersion: 1, createdBy: 'well', createdAtMillis: 200 };
  await assertFails(setDoc(doc(db('well'), alertPath), alert));
  await draft(); await finalize();
  await assertFails(setDoc(doc(db('well'), alertPath), alert));
  await assertFails(getDoc(doc(db('well'), alertPath)));
  await assertFails(getDoc(doc(db('a'), alertPath)));
  await assertFails(getDoc(doc(db('other-well'), alertPath)));
  await assertFails(updateDoc(doc(db('well'), alertPath), { observedValue: 700 }));
});
async function draft() { await assertSucceeds(setDoc(doc(db('a'), resultPath), result())); }
async function finalize() {
  const client = db('a');
  await assertSucceeds(setDoc(doc(client, `${resultPath}/chunks/0`), { index: 0, json: '[{"index":1}]' }));
  const batch = writeBatch(client);
  batch.update(doc(client, resultPath), { complete: true });
  batch.set(doc(client, 'users/a/tracking/PVT_run'), { ownerUid: 'a', organizationId: 'mine-a', kind: 'PVT', status: 'COMPLETED', startedAtMillis: 100, receivedAt: serverTimestamp() });
  await assertSucceeds(batch.commit());
}
test('unprofiled and anonymous accounts cannot access results', async () => {
  await draft();
  await assertFails(getDoc(doc(db('unknown'), resultPath)));
  await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(), resultPath)));
  await assertFails(setDoc(doc(db('unknown'), 'users/unknown'), profile('unknown', 'ADMIN')));
});
test('Spark wellbeing reads only completed assigned evaluations', async () => {
  await draft();
  await assertSucceeds(getDoc(doc(db('a'), resultPath)));
  for (const uid of ['b', 'well', 'other-well', 'admin', 'foreign']) await assertFails(getDoc(doc(db(uid), resultPath)));
  await finalize();
  await assertSucceeds(getDoc(doc(db('well'), resultPath)));
  await assertSucceeds(getDocs(query(collection(db('well'), 'users/a/results'), where('complete', '==', true), orderBy('startedAtMillis', 'desc'), orderBy('__name__'), limit(25))));
  await assertFails(getDocs(query(collection(db('well'), 'users/a/results'), limit(25))));
  await assertFails(getDoc(doc(db('admin'), `${resultPath}/chunks/0`)));
});
test('Spark administration reads tracking without detailed results', async () => {
  await draft(); await finalize();
  await assertSucceeds(getDoc(doc(db('admin'), 'users/a/tracking/PVT_run')));
  await assertSucceeds(getDocs(query(collection(db('admin'), 'users/a/tracking'), orderBy('startedAtMillis', 'desc'), orderBy('__name__'), limit(25))));
  await assertFails(setDoc(doc(db('a'), 'users/a/tracking/fake'), { ownerUid: 'a', metrics: 'secret' }));
  await assertFails(updateDoc(doc(db('a'), 'users/a/tracking/PVT_run'), { summaryJson: 'secret' }));
});
test('owner cannot elevate roles or forge ownership, organizations or draft completion', async () => {
  await assertFails(updateDoc(doc(db('a'), 'users/a'), { role: 'ADMIN' }));
  await assertFails(setDoc(doc(db('a'), resultPath), result({ ownerUid: 'b' })));
  await assertFails(setDoc(doc(db('a'), resultPath), result({ organizationId: 'other' })));
  await assertFails(setDoc(doc(db('a'), resultPath), result({ complete: true })));
  await assertFails(setDoc(doc(db('b'), resultPath), result()));
  await assertFails(setDoc(doc(db('a'), resultPath), result({ extra: 'unexpected' })));
});
test('immutable payload and indexed chunks make retries safe', async () => {
  await draft(); await draft();
  await assertFails(setDoc(doc(db('a'), `${resultPath}/chunks/1`), { index: 1, json: '[]' }));
  await assertFails(setDoc(doc(db('a'), `${resultPath}/chunks/0`), { index: 0, json: '[]', extra: true }));
  await finalize();
  await assertSucceeds(setDoc(doc(db('a'), `${resultPath}/chunks/0`), { index: 0, json: '[{"index":1}]' }));
  await assertFails(updateDoc(doc(db('a'), resultPath), { summaryJson: '{}' }));
  await assertFails(updateDoc(doc(db('a'), resultPath), { complete: false }));
  await assertFails(deleteDoc(doc(db('a'), resultPath)));
});
test('all direct account mutations are denied including operational fields', async () => {
  await assertFails(updateDoc(doc(db('admin'), 'users/a'), { name: 'Nombre nuevo', area: 'Otra área', active: false, wellbeingUid: null }));
  for (const data of [{ role: 'ADMIN' }, { uid: 'other' }, { organizationId: 'other' }, { extra: true }, { name: '' }, { active: 'true' }, { wellbeingUid: 'foreign' }, { wellbeingUid: 'admin' }])
    await assertFails(updateDoc(doc(db('admin'), 'users/b'), data));
  await assertFails(updateDoc(doc(db('admin'), 'users/admin'), { active: false }));
  await assertFails(updateDoc(doc(db('well'), 'users/a'), { active: true }));
});
test('direct user lists cannot bypass the audited service', async () => {
  const workers = client => query(collection(client, 'users'), where('organizationId', '==', 'mine-a'), where('role', '==', 'WORKER'), orderBy('__name__'), limit(25));
  await assertFails(getDocs(workers(db('admin'))));
  await assertFails(getDocs(workers(db('well'))));
  await assertFails(getDocs(query(collection(db('well'), 'users'), where('organizationId', '==', 'mine-a'), where('role', '==', 'WORKER'), where('active', '==', true), where('wellbeingUid', '==', 'well'), orderBy('__name__'), limit(25))));
  await assertSucceeds(getDocs(query(collection(db('admin'), 'users'), where('organizationId', '==', 'mine-a'), where('role', '==', 'WELLBEING'), where('active', '==', true), limit(50))));
  await assertFails(getDocs(query(collection(db('admin'), 'users'), where('role', '==', 'WORKER'), limit(25))));
  await assertFails(getDocs(query(collection(db('admin'), 'users'), where('organizationId', '==', 'mine-a'), where('role', '==', 'WORKER'))));
});
test('revoking assignment or disabling owner immediately blocks remote access', async () => {
  await draft(); await finalize();
  await env.withSecurityRulesDisabled(ctx => updateDoc(doc(ctx.firestore(), 'users/a'), { wellbeingUids: [] }));
  await assertFails(getDoc(doc(db('well'), resultPath)));
  await env.withSecurityRulesDisabled(ctx => updateDoc(doc(ctx.firestore(), 'users/a'), { active: false }));
  await assertFails(getDoc(doc(db('a'), resultPath)));
  await assertFails(setDoc(doc(db('a'), 'users/a/results/PVT_new'), result()));
  await assertFails(getDoc(doc(db('admin'), 'users/a/tracking/PVT_run')));
});
test('larger deliveries use bounded write batches and cannot close without tracking', async () => {
  const client = db('a');
  await assertSucceeds(setDoc(doc(client, resultPath), result({ chunkCount: 13 })));
  await assertFails(updateDoc(doc(client, resultPath), { complete: true }));
  for (let start = 0; start < 13; start += 5) {
    const batch = writeBatch(client);
    for (let index = start; index < Math.min(start + 5, 13); index++) batch.set(doc(client, `${resultPath}/chunks/${index}`), { index, json: '[]' });
    await assertSucceeds(batch.commit());
  }
  const complete = writeBatch(client);
  complete.update(doc(client, resultPath), { complete: true });
  complete.set(doc(client, 'users/a/tracking/PVT_run'), { ownerUid: 'a', organizationId: 'mine-a', kind: 'PVT', status: 'COMPLETED', startedAtMillis: 100, receivedAt: serverTimestamp() });
  await assertSucceeds(complete.commit());
  await assertSucceeds(getDocs(query(collection(db('well'), `${resultPath}/chunks`), orderBy('index'), limit(100))));
});


test('multiple assignments support revocation watches; empty list overrides stale legacy field', async () => {
  await env.withSecurityRulesDisabled(ctx => updateDoc(doc(ctx.firestore(), 'users/a'), { wellbeingUids: ['well', 'other-well'] }));
  for (const uid of ['well','other-well']) await assertSucceeds(getDoc(doc(db(uid), 'users/a')));
  await assertFails(getDoc(doc(db('foreign'), 'users/a')));
  await env.withSecurityRulesDisabled(ctx => updateDoc(doc(ctx.firestore(), 'users/a'), { wellbeingUids: ['other-well'] }));
  await assertFails(getDoc(doc(db('well'), 'users/a')));
  await assertSucceeds(getDoc(doc(db('other-well'), 'users/a')));
  await env.withSecurityRulesDisabled(ctx => updateDoc(doc(ctx.firestore(), 'users/a'), { wellbeingUids: [] }));
  await assertFails(getDoc(doc(db('well'), 'users/a')));
  await assertFails(getDoc(doc(db('other-well'), 'users/a')));
});
test('followups and audit cannot be read or forged directly by any role', async () => {
  for (const uid of ['a','well','admin','foreign']) {
    for (const path of ['users/a/followups/fake', 'organizations/mine-a/audit/fake']) {
      if (uid === 'well' && path.startsWith('users/')) await assertSucceeds(getDoc(doc(db(uid), path)));
      else await assertFails(getDoc(doc(db(uid), path)));
      await assertFails(setDoc(doc(db(uid), path), { text: 'forged', authorUid: uid }));
    }
  }
});

test('Spark directory is bounded and scoped to active assigned workers', async () => {
  await env.withSecurityRulesDisabled(ctx => updateDoc(doc(ctx.firestore(), 'users/a'), {wellbeingUids:['well']}));
  const directory = client => query(collection(client,'users'),where('organizationId','==','mine-a'),where('role','==','WORKER'),where('active','==',true),where('wellbeingUids','array-contains','well'),orderBy('__name__'),limit(25));
  await assertSucceeds(getDocs(directory(db('well'))));
  await assertFails(getDocs(directory(db('other-well'))));
  await assertFails(getDocs(directory(db('foreign'))));
  await assertSucceeds(getDocs(query(collection(db('admin'),'users'),where('organizationId','==','mine-a'),where('role','==','WORKER'),where('active','==',true),orderBy('__name__'),limit(25))));
});
test('Spark followups preserve author and cannot be edited, forged or read after revocation', async () => {
  const path='users/a/followups/well_123';
  const data={authorUid:'well',authorName:'well',workerUid:'a',text:'Seguimiento',createdAtMillis:Date.now(),createdAt:serverTimestamp()};
  await assertSucceeds(setDoc(doc(db('well'),path),data));
  await assertSucceeds(getDoc(doc(db('well'),path)));
  await assertSucceeds(getDocs(query(collection(db('well'),'users/a/followups'),orderBy('createdAtMillis','desc'),orderBy('__name__'),limit(25))));
  for(const uid of ['a','admin','foreign','other-well']) await assertFails(getDoc(doc(db(uid),path)));
  await assertFails(updateDoc(doc(db('well'),path),{text:'Changed'}));
  await assertFails(deleteDoc(doc(db('well'),path)));
  for(const extra of [{authorUid:'admin'},{authorName:'Forged'},{workerUid:'b'},{text:''},{createdAtMillis:0},{extra:true}])
    await assertFails(setDoc(doc(db('well'),'users/a/followups/well_456'),{...data,...extra}));
  await env.withSecurityRulesDisabled(ctx => updateDoc(doc(ctx.firestore(),'users/a'),{wellbeingUids:[]}));
  await assertFails(getDoc(doc(db('well'),path)));
  await assertFails(setDoc(doc(db('well'),'users/a/followups/well_789'),data));
});

test('sync telemetry: only the owner phone writes numeric counters; nobody reads it directly', async () => {
  const report = (extra = {}) => ({ ownerUid: 'a', organizationId: 'mine-a', appVersionCode: 3, pending: 2, attention: 1, rejected: 0,
    oldestPendingAgeMs: 60000, windowDelivered: 4, windowAttempts: 5, latencyAvgMs: 1000, latencyMaxMs: 5000, reportedAt: serverTimestamp(), ...extra });
  const path = 'users/a/telemetry/sync';
  await assertSucceeds(setDoc(doc(db('a'), path), report()));
  await assertSucceeds(setDoc(doc(db('a'), path), report({ pending: 0, attention: 0 })));
  // Other users, other documents and forged ownership or organization are rejected.
  for (const uid of ['b', 'well', 'admin']) await assertFails(setDoc(doc(db(uid), path), report()));
  await assertFails(setDoc(doc(db('a'), 'users/a/telemetry/other'), report()));
  await assertFails(setDoc(doc(db('a'), 'users/b/telemetry/sync'), report()));
  await assertFails(setDoc(doc(db('a'), path), report({ organizationId: 'other' })));
  // No extra fields (results or metrics can never travel in telemetry) and coherent counters.
  await assertFails(setDoc(doc(db('a'), path), report({ metrics: '{"rt":300}' })));
  await assertFails(setDoc(doc(db('a'), path), report({ attention: 2, rejected: 1 })));
  await assertFails(setDoc(doc(db('a'), path), report({ windowDelivered: 6 })));
  await assertFails(setDoc(doc(db('a'), path), report({ latencyAvgMs: -1 })));
  await assertFails(setDoc(doc(db('a'), path), report({ reportedAt: 123 })));
  for (const uid of ['a', 'well', 'admin']) await assertFails(getDoc(doc(db(uid), path)));
});
