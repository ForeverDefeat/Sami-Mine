import { before, beforeEach, after, test } from 'node:test';
import assert from 'node:assert/strict';
import { initializeApp, deleteApp } from 'firebase-admin/app';
import { getFirestore } from 'firebase-admin/firestore';
import { getAuth } from 'firebase-admin/auth';
import { createManagementService, validateAccount, assignedIds, filteredDashboard } from '../service.mjs';
import { evaluateStoredResult } from '../alerts.mjs';

const emulator = !!process.env.FIRESTORE_EMULATOR_HOST;
let app, db, auth, execute;
before(async () => {
  if (!emulator) return;
  assert.equal(process.env.GCLOUD_PROJECT, 'demo-samimine', 'Tests may only use the demo project');
  app = initializeApp({ projectId: 'demo-samimine' }, 'management-tests'); db = getFirestore(app); auth = getAuth(app);
  execute = createManagementService(db, auth);
});
after(async () => { if (app) await deleteApp(app); });
const p = (uid, role = 'WORKER', extra = {}) => ({ uid, name: uid, role, organizationId: 'mine-a', active: true, area: 'Mina', employment: 'Personal', shift: 'DAY', wellbeingUids: role === 'WORKER' ? ['well','well2'] : [], revision: 0, ...extra });
beforeEach(async () => {
  if (!emulator) return;
  await fetch(`http://${process.env.FIRESTORE_EMULATOR_HOST}/emulator/v1/projects/demo-samimine/databases/(default)/documents`, { method: 'DELETE' });
  const old = await auth.listUsers(); if (old.users.length) await auth.deleteUsers(old.users.map(u => u.uid));
  for (const row of [p('admin','ADMIN'),p('admin2','ADMIN'),p('well','WELLBEING'),p('well2','WELLBEING'),p('unassigned','WELLBEING'),p('worker'),p('foreign','ADMIN',{ organizationId:'mine-b' })]) {
    await auth.createUser({ uid: row.uid, email: `${row.uid}@demo.test`, password: 'Demo123456789!' });
    await db.doc('users/' + row.uid).set(row);
  }
  await db.doc('users/worker/results/PVT_old').set({ ownerUid:'worker', organizationId:'mine-a', complete:true, kind:'PVT', status:'COMPLETED', startedAtMillis:1, summaryJson:'{"metrics":{"responses":3}}', chunkCount:1 });
  await db.doc('users/worker/results/PVT_old/chunks/0').set({ index:0, json:'[]' });
  await db.doc('users/worker/tracking/PVT_old').set({ ownerUid:'worker', organizationId:'mine-a', kind:'PVT', status:'COMPLETED', startedAtMillis:1 });
});
const integration = (name, fn) => test(name, { skip: !emulator }, fn);
const denied = promise => assert.rejects(promise, e => e.status === 403);
const update = (current, extra = {}) => ({ action:'users.update', ...current, revision:current.revision ?? 0, operationId:crypto.randomUUID(), ...extra });

test('explicit empty assignment overrides a stale legacy UID', () => {
  assert.deepEqual(assignedIds({ wellbeingUid:'old',wellbeingUids:[] }), []);
  assert.deepEqual(assignedIds({ wellbeingUid:'old' }), ['old']);
});
test('validation rejects malformed or cross-role assignment shapes', () => {
  for (const extra of [{wellbeingUids:['x','x']},{wellbeingUids:['bad/path']},{wellbeingUids:Array(51).fill('x')},{role:'ROOT'},{active:'true'},{role:'ADMIN',wellbeingUids:['well']},{shift:'RANDOM'}]) assert.throws(() => validateAccount({...p('x'),...extra}));
});
test('dashboard counts full population and filters dates, current roster shift, area and preventive state', () => {
  const workers = Array.from({length:60}, (_,i)=>p('w'+i));
  const entries = workers.map(p=>({id:'r',ownerUid:p.uid,status:'COMPLETED',startedAtMillis:100}));
  const alerts = [{workerUid:'w1',runId:'r',observedValue:999}];
  const result = filteredDashboard(workers,entries,alerts,{});
  assert.equal(result.evaluated,60); assert.equal(result.alerts,1); assert.ok(!JSON.stringify(result).includes('observedValue'));
  assert.equal(filteredDashboard(workers,entries,alerts,{status:'ALERT'}).workers,1);
  assert.equal(filteredDashboard(workers,entries,alerts,{fromMillis:101}).evaluated,0);
  assert.equal(filteredDashboard(workers,entries,alerts,{shift:'NIGHT'}).workers,0);
  assert.throws(()=>filteredDashboard(workers,entries,alerts,{fromMillis:10,toMillis:5}));
});
test('preventive metrics are recomputed from stored completed data and exclude missing values', () => {
  const rule = {metricKey:'responses',operator:'ABOVE',value:2};
  assert.equal(evaluateStoredResult({complete:true,status:'COMPLETED',summaryJson:'{"metrics":{"responses":3}}'},[rule]).length,1);
  for(const summaryJson of ['{}','{"metrics":{"responses":null}}','{"metrics":{"responses":"100"}}']) assert.equal(evaluateStoredResult({complete:true,status:'COMPLETED',summaryJson},[rule]).length,0);
});

integration('both assigned caregivers see all previous history; unassigned and foreign are denied', async () => {
  for (const uid of ['well','well2']) {
    const value = await execute(uid,{action:'runs.detail',workerUid:'worker',runId:'PVT_old'});
    assert.equal(value.run.startedAtMillis,1); assert.deepEqual(value.chunks,['[]']);
  }
  for (const uid of ['unassigned','foreign','admin','worker']) await denied(execute(uid,{action:'runs.detail',workerUid:'worker',runId:'PVT_old'}));
  assert.ok((await db.collection('organizations/mine-a/audit').get()).size >= 3);
});
integration('removing A revokes only A and does not revive legacy access', async () => {
  await db.doc('users/worker').update({wellbeingUid:'well'});
  await execute('admin',update(p('worker'),{wellbeingUids:['well2']}));
  await denied(execute('well',{action:'runs.list',workerUid:'worker'}));
  assert.equal((await execute('well2',{action:'runs.list',workerUid:'worker'})).runs.length,1);
  assert.equal((await execute('well',{action:'users.list'})).users.length,0);
});
integration('accounts require admin, valid responsible users and optimistic revision', async () => {
  await denied(execute('well',update(p('worker'))));
  await denied(execute('foreign',update(p('worker'))));
  await assert.rejects(execute('admin',update(p('worker'),{wellbeingUids:['foreign']})),e=>e.status===400);
  await assert.rejects(execute('admin',update(p('worker'),{wellbeingUids:['admin']})),e=>e.status===400);
  await execute('admin',update(p('worker'),{area:'Otra'}));
  await assert.rejects(execute('admin',update(p('worker'),{area:'Obsoleta'})),e=>e.status===409);
});
integration('create is idempotent across Auth/profile; disabling preserves history and removes assignments', async () => {
  const payload={action:'users.create',...p('ignored','WELLBEING'),email:'new@demo.test',password:'StrongInitial123!',operationId:'new-caregiver'};
  const first = await execute('admin',payload), second = await execute('admin',payload);
  assert.equal(first.user.uid,second.user.uid);
  assert.equal((await auth.getUser(first.user.uid)).disabled,false);
  await execute('admin',update(p('well','WELLBEING'),{active:false}));
  assert.equal((await auth.getUser('well')).disabled,true);
  assert.deepEqual((await db.doc('users/worker').get()).get('wellbeingUids'),['well2']);
  assert.equal((await db.doc('users/worker/results/PVT_old').get()).exists,true);
  await denied(execute('well',{action:'runs.list',workerUid:'worker'}));
});
integration('self administration is prohibited and a stale concurrent edit cannot replace newer assignments', async () => {
  await assert.rejects(execute('admin',update(p('admin','ADMIN'),{active:false})),e=>e.status===400);
  const writes = await Promise.allSettled([execute('admin',update(p('worker'),{wellbeingUids:['well']})),execute('admin2',update(p('worker'),{wellbeingUids:['well2']}))]);
  assert.equal(writes.filter(x=>x.status==='fulfilled').length,1);
  assert.equal((await db.doc('users/worker').get()).get('revision'),1);
});
integration('caregivers append separate authored followups; forged author ignored, retries do not duplicate', async () => {
  const input={action:'followups.add',workerUid:'worker',text:'Observación propia',operationId:'followup-1',authorUid:'admin'};
  await execute('well',input); await execute('well',input); await execute('well2',{...input,text:'Segunda observación'});
  const entries=(await execute('well',{action:'followups.list',workerUid:'worker'})).followups;
  assert.equal(entries.length,2); assert.deepEqual(new Set(entries.map(x=>x.authorUid)),new Set(['well','well2']));
  await denied(execute('admin',{action:'followups.list',workerUid:'worker'}));
  await denied(execute('unassigned',input));
  await execute('admin',update(p('worker'),{wellbeingUids:['well2']}));
  await denied(execute('well',{...input,operationId:'after-revocation'}));
});
integration('administration dashboard exposes operational data only; audit is org scoped', async () => {
  await db.doc('users/worker/alerts/PVT_old_responses').set({workerUid:'worker',runId:'PVT_old',organizationId:'mine-a',observedValue:999});
  const value=await execute('admin',{action:'dashboard'});
  assert.equal(value.alerts,1); assert.equal(value.evaluated,1);
  const json=JSON.stringify(value); for(const key of ['summaryJson','responses','observedValue','thresholdValue']) assert.ok(!json.includes(key));
  const events=await execute('admin',{action:'audit.list'}); assert.ok(events.entries.some(x=>x.action==='dashboard'));
  await denied(execute('well',{action:'audit.list'}));
  assert.equal((await execute('foreign',{action:'dashboard'})).workers,0);
});
integration('partial Auth failure stays fail closed and identical retry recovers', async () => {
  let failedDisable=false, failedEnable=false;
  const wrapped={getUser:(...a)=>auth.getUser(...a),createUser:(...a)=>auth.createUser(...a),revokeRefreshTokens:(...a)=>auth.revokeRefreshTokens(...a),updateUser:async(uid,value)=>{
    if(uid==='worker' && value.disabled===true && !failedDisable){failedDisable=true;throw new Error('transient Auth disable failure');}
    if(uid==='worker' && value.disabled===false && !failedEnable){failedEnable=true;throw new Error('transient Auth enable failure');}
    return auth.updateUser(uid,value);
  }};
  const service=createManagementService(db,wrapped), request=update(p('worker'),{area:'Recuperada',role:'WELLBEING',wellbeingUids:[]});
  await assert.rejects(service('admin',request));
  assert.equal((await db.doc('users/worker').get()).get('active'),false);
  assert.equal((await service('admin',{action:'operations.list'})).operations.length,1);
  await assert.rejects(service('admin',{action:'users.resume',operationId:request.operationId}));
  assert.equal((await db.doc('users/worker').get()).get('active'),false);
  const recovered=await service('admin',{action:'users.resume',operationId:request.operationId});
  assert.equal(recovered.user.active,true); assert.equal(recovered.user.area,'Recuperada'); assert.equal(recovered.user.revision,1);
});
integration('HTTP rejects missing tokens and verifies a real emulator ID token', async () => {
  const url='http://127.0.0.1:15001/demo-samimine/southamerica-east1/management';
  assert.equal((await fetch(url,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({action:'users.list'})})).status,401);
  const signed=await fetch(`http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo`,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email:'admin@demo.test',password:'Demo123456789!',returnSecureToken:true})});
  const token=(await signed.json()).idToken; assert.ok(token);
  const response=await fetch(url,{method:'POST',headers:{'Content-Type':'application/json',Authorization:'Bearer '+token},body:JSON.stringify({action:'users.list'})});
  assert.equal(response.status,200); assert.ok((await response.json()).users.length>0);
});
integration('battery edits and publication are audited, revision checked, atomic and safe to retry', async () => {
  const draft={action:'battery.save',name:'Batería de prueba',modules:['KSS','PVT'],revision:0};
  await denied(execute('well',draft));
  await denied(execute('worker',draft));
  const saved=await execute('admin',draft);
  assert.equal(saved.draft.revision,1);
  assert.equal((await execute('admin',draft)).draft.revision,1);
  await assert.rejects(execute('admin',{...draft,name:'Obsoleta'}),e=>e.status===409);
  await assert.rejects(execute('admin',{...draft,modules:['ROOT']}),e=>e.status===400);
  const publish={...saved.draft,action:'battery.publish'};
  const first=await execute('admin',publish), second=await execute('admin',publish);
  assert.equal(first.definition.version,1); assert.equal(second.definition.version,1);
  assert.equal((await db.collection('organizations/mine-a/batteryVersions').get()).size,1);
  assert.ok((await execute('admin',{action:'audit.list'})).entries.some(x=>x.action==='battery.publish'));
});

integration('sync telemetry is admin-only, audited, scoped to the organization and free of results', async () => {
  const { Timestamp } = await import('firebase-admin/firestore');
  const report = (uid, organizationId, extra = {}) => db.doc(`users/${uid}/telemetry/sync`).set({ ownerUid: uid, organizationId, appVersionCode: 3,
    pending: 2, attention: 1, rejected: 0, oldestPendingAgeMs: 60000, windowDelivered: 4, windowAttempts: 5, latencyAvgMs: 1000, latencyMaxMs: 3000,
    reportedAt: Timestamp.now(), ...extra });
  await report('worker', 'mine-a');
  await report('foreign', 'mine-b', { pending: 50 });
  const value = await execute('admin', { action: 'sync.telemetry' });
  assert.equal(value.summary.workers, 1);
  assert.equal(value.summary.pending, 2);
  assert.equal(value.summary.successRate, 0.8);
  assert.deepEqual(value.rows.map(r => [r.uid, r.state]), [['worker', 'ATTENTION']]);
  const json = JSON.stringify(value); for (const key of ['summaryJson', 'responses', 'metrics']) assert.ok(!json.includes(key));
  assert.ok((await execute('admin', { action: 'audit.list' })).entries.some(x => x.action === 'sync.telemetry'));
  await denied(execute('well', { action: 'sync.telemetry' }));
  await denied(execute('worker', { action: 'sync.telemetry' }));
  assert.equal((await execute('foreign', { action: 'sync.telemetry' })).summary.workers, 0);
});
