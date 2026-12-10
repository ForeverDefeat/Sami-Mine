import { createHash, randomUUID } from 'node:crypto';
import { FieldValue, FieldPath } from 'firebase-admin/firestore';
import { ensureAlerts } from './alerts.mjs';
import { listAccessRequests, resolveAccessRequest, RequestError } from './access-requests.mjs';
import { ServiceError } from './service-error.mjs';
import { summarizeSyncTelemetry } from './telemetry.mjs';

export { ServiceError };
const fail = (status, message) => { throw new ServiceError(status, message); };
const roles = ['WORKER', 'WELLBEING', 'ADMIN'];
const id = value => typeof value === 'string' && /^[A-Za-z0-9_-]{1,128}$/.test(value);
const text = (v, min, max, label) => {
  if (typeof v !== 'string' || v.trim().length < min || v.length > max) fail(400, `${label} no válido.`);
  return v.trim();
};
export const assignedIds = p => Array.isArray(p.wellbeingUids) ? p.wellbeingUids : p.wellbeingUid ? [p.wellbeingUid] : [];
const publicProfile = p => ({ uid: p.uid, name: p.name, organizationId: p.organizationId, role: p.role, active: p.active,
  area: p.area ?? '', employment: p.employment ?? '', shift: p.shift ?? '', wellbeingUids: assignedIds(p), revision: p.revision ?? 0 });
export function validateAccount(input) {
  const p = { name: text(input.name, 1, 100, 'Nombre'), area: text(input.area ?? '', 0, 100, 'Área'),
    employment: text(input.employment ?? '', 0, 100, 'Vínculo laboral'), shift: input.shift ?? '', role: input.role, active: input.active,
    wellbeingUids: input.wellbeingUids ?? [] };
  if (!roles.includes(p.role) || typeof p.active !== 'boolean' || !['', 'DAY', 'NIGHT'].includes(p.shift)) fail(400, 'Rol, turno o estado no válido.');
  if (!Array.isArray(p.wellbeingUids) || p.wellbeingUids.length > 50 || p.wellbeingUids.some(x => !id(x)) || new Set(p.wellbeingUids).size !== p.wellbeingUids.length) fail(400, 'Responsables no válidos.');
  if (p.role !== 'WORKER' && p.wellbeingUids.length) fail(400, 'Solo un trabajador puede tener responsables.');
  return p;
}
export function filteredDashboard(workers, entries, alerts, filters = {}) {
  const from = filters.fromMillis ?? 0, to = filters.toMillis ?? 8640000000000000;
  if (!Number.isSafeInteger(from) || !Number.isSafeInteger(to) || from < 0 || to < from) fail(400, 'Rango de fechas no válido.');
  for (const k of ['area', 'shift', 'status']) if (filters[k] != null && (typeof filters[k] !== 'string' || filters[k].length > 100)) fail(400, 'Filtro no válido.');
  const eligible = workers.filter(p => p.role === 'WORKER' && p.active && (!filters.area || p.area === filters.area) && (!filters.shift || p.shift === filters.shift));
  const rows = eligible.map(p => {
    const runs = entries.filter(e => e.ownerUid === p.uid && e.startedAtMillis >= from && e.startedAtMillis <= to);
    const runIds = new Set(runs.map(e => e.id));
    const alertCount = alerts.filter(a => a.workerUid === p.uid && runIds.has(a.runId)).length;
    const completed = runs.filter(r => r.status === 'COMPLETED').length;
    // Missing metrics are not interpreted as healthy. Alert-free does not imply clinical fitness.
    const state = alertCount ? 'ALERT' : completed ? 'NO_ALERT' : 'PENDING';
    return { uid: p.uid, name: p.name, area: p.area ?? '', shift: p.shift ?? '', state, evaluations: runs.length, completed, alerts: alertCount };
  }).filter(row => !filters.status || row.state === filters.status);
  return { eligibleWorkers: eligible.length, workers: rows.length, evaluated: rows.filter(r => r.completed > 0).length,
    evaluations: rows.reduce((n, r) => n + r.evaluations, 0), alerts: rows.reduce((n, r) => n + r.alerts, 0), rows };
}

export function createManagementService(db, auth) {
  const userRef = uid => db.collection('users').doc(uid);
  const actorFor = async uid => {
    const p = (await userRef(uid).get()).data();
    if (!p?.active || !roles.includes(p.role)) fail(403, 'Cuenta sin acceso habilitado.');
    return { ...p, uid };
  };
  const admin = p => { if (p.role !== 'ADMIN') fail(403, 'Se requiere Administración.'); };
  const workerFor = async (actor, uid, allowAdmin = false) => {
    if (!id(uid)) fail(400, 'Trabajador no válido.');
    const p = (await userRef(uid).get()).data();
    if (!p || p.organizationId !== actor.organizationId || p.role !== 'WORKER' ||
        !(allowAdmin && actor.role === 'ADMIN') && !(p.active && actor.role === 'WELLBEING' && assignedIds(p).includes(actor.uid))) fail(403, 'Trabajador fuera de tu ámbito autorizado.');
    return p;
  };
  const audit = async (actor, action, target, result = 'OK', extra = {}) => {
    await db.collection('organizations').doc(actor.organizationId).collection('audit').add({ actorUid: actor.uid, action, target,
      result, at: FieldValue.serverTimestamp(), ...extra });
  };
  const audited = async (actor, action, target, read) => {
    // Audit must commit before returning any data. A failure never delivers an unlogged response.
    const value = await read();
    await audit(actor, action, target);
    // Recheck access after potentially long reads and before delivery.
    const current = await actorFor(actor.uid);
    if (current.role !== actor.role || current.organizationId !== actor.organizationId) fail(403, 'Tus permisos cambiaron.');
    return value;
  };
  const listUsers = async actor => (await db.collection('users').where('organizationId', '==', actor.organizationId).get()).docs.map(d => ({ ...d.data(), uid: d.id }));
  const orgLock = async (actor, operation) => {
    const ref = db.collection('organizations').doc(actor.organizationId).collection('_locks').doc('accounts');
    const lease = randomUUID();
    await db.runTransaction(async tx => {
      const snap = await tx.get(ref), current = snap.data();
      if (current?.until > Date.now()) fail(409, 'Otra operación administrativa está en curso. Reintenta.');
      tx.set(ref, { lease, until: Date.now() + 180000 });
    });
    try { return await operation(); }
    finally { await db.runTransaction(async tx => { if ((await tx.get(ref)).get('lease') === lease) tx.delete(ref); }); }
  };

  return async function execute(uid, input) {
    const actor = await actorFor(uid);
    if (!input || typeof input !== 'object' || typeof input.action !== 'string') fail(400, 'Solicitud no válida.');
    const { action } = input;
    try {
      if (action === 'operations.list') {
        admin(actor);
        return audited(actor, action, 'operations', async () => {
          const pending = await db.collection('organizations').doc(actor.organizationId).collection('_operations').where('complete','==',false).get();
          return { operations: pending.docs.map(d=>({ operationId:d.id, uid:d.get('targetUid'), name:d.get('request')?.name ?? d.get('targetUid') })) };
        });
      }
      if (action === 'users.resume') {
        admin(actor);
        if (!id(input.operationId)) fail(400, 'Identificador no válido.');
        const operation = await db.collection('organizations').doc(actor.organizationId).collection('_operations').doc(input.operationId).get();
        if (!operation.exists || !operation.get('request')) fail(404, 'Operación no disponible.');
        if (operation.get('complete')) return { recovered:true };
        // Resume never creates an Auth identity with a replacement password.
        await auth.getUser(operation.get('targetUid'));
        return execute(uid,{...operation.get('request'),password:'ResumeOnly_NotUsed!'});
      }
      if (action === 'users.list') {
        if (!['ADMIN', 'WELLBEING'].includes(actor.role)) fail(403, 'Acceso denegado.');
        const after = input.after ?? '';
        if (after && !id(after)) fail(400, 'Cursor no válido.');
        return audited(actor, action, 'users', async () => {
          let q = db.collection('users').where('organizationId', '==', actor.organizationId);
          if (actor.role === 'WELLBEING') {
            // Transitional lookup supports unmigrated profiles; an explicit list always wins.
            const all = (await q.where('role', '==', 'WORKER').get()).docs;
            const rows = all.map(d => ({ ...d.data(), uid: d.id })).filter(p => p.active && assignedIds(p).includes(uid) && p.uid > after).sort((a,b) => a.uid < b.uid ? -1 : 1).slice(0,25);
            return { users: rows.map(publicProfile), more: rows.length === 25 };
          }
          if (input.workersOnly) q = q.where('role', '==', 'WORKER');
          q = q.orderBy(FieldPath.documentId()).limit(25);
          if (after) q = q.startAfter(after);
          const page = await q.get();
          return { users: page.docs.map(d => publicProfile({ ...d.data(), uid: d.id })), more: page.size === 25 };
        });
      }
      if (action === 'wellbeing.list') {
        admin(actor);
        return audited(actor, action, 'wellbeing', async () => ({ users: (await listUsers(actor)).filter(p => p.role === 'WELLBEING' && p.active).map(publicProfile) }));
      }
      if (action === 'battery.get' || action === 'battery.save' || action === 'battery.publish') {
        admin(actor);
        const org = db.collection('organizations').doc(actor.organizationId);
        const draftRef = org.collection('batteryDrafts').doc('default');
        const pointer = org.collection('batterySettings').doc('active');
        if (action === 'battery.get') return audited(actor, action, 'battery', async () => ({ draft: (await draftRef.get()).data() ?? { name:'Batería SamiMine', modules:['KSS','PVT','FLANKER','GO_NO_GO','VISUAL_SEARCH','DSST','N_BACK','CHALDER'], revision:0 } }));
        const name = text(input.name, 1, 100, 'Nombre');
        const known = { KSS:'trial-kss-v1', PVT:'demo-pvt-v1', FLANKER:'demo-flanker-v2', GO_NO_GO:'demo-gonogo-v2', VISUAL_SEARCH:'demo-visual-search-v1', DSST:'experimental-dsst-v1', N_BACK:'experimental-1back-v1', CHALDER:'trial-chalder-v1' };
        if (!Array.isArray(input.modules) || !input.modules.length || input.modules.length > 8 || new Set(input.modules).size !== input.modules.length || input.modules.some(m => !Object.hasOwn(known,m)) || !Number.isSafeInteger(input.revision) || input.revision < 0) fail(400, 'Batería no válida.');
        return db.runTransaction(async tx => {
          const [a, old, active] = await Promise.all([tx.get(userRef(uid)), tx.get(draftRef), tx.get(pointer)]);
          if (!a.get('active') || a.get('role') !== 'ADMIN' || a.get('organizationId') !== actor.organizationId) fail(403, 'Tus permisos cambiaron.');
          if (action === 'battery.save') {
            const expected = old.get('revision') ?? 0;
            // Identical uncertain save may be retried without creating another revision.
            if (expected === input.revision + 1 && old.get('name') === name && JSON.stringify(old.get('modules')) === JSON.stringify(input.modules)) return { draft:old.data() };
            if (expected !== input.revision) fail(409, 'Otro administrador modificó el borrador. Recarga antes de guardar.');
            const draft = { name, modules:input.modules, revision:input.revision+1, schemaVersion:1 };
            tx.set(draftRef,draft);
            tx.create(org.collection('audit').doc(),{actorUid:uid,action,target:'battery',result:'OK',at:FieldValue.serverTimestamp()});
            return { draft };
          }
          if (!old.exists || old.get('revision') !== input.revision || old.get('name') !== name || JSON.stringify(old.get('modules')) !== JSON.stringify(input.modules)) fail(409, 'Guarda o vuelve a cargar el borrador antes de publicar.');
          const version = active.get('publishedDraftRevision') === input.revision ? active.get('version') : (active.get('version') ?? 0) + 1;
          const definition = { id:'default',name,version,organizationId:actor.organizationId,modules:input.modules,protocols:Object.fromEntries(input.modules.map(m=>[m,known[m]])),schemaVersion:1 };
          if (active.get('publishedDraftRevision') !== input.revision) {
            tx.create(org.collection('batteryVersions').doc(String(version)),definition);
            tx.set(pointer,{version,publishedDraftRevision:input.revision});
            tx.create(org.collection('audit').doc(),{actorUid:uid,action,target:'battery',result:'OK',at:FieldValue.serverTimestamp()});
          }
          return { definition };
        });
      }
      if (action === 'users.create' || action === 'users.update') {
        admin(actor);
        const desired = validateAccount(input);
        if (!id(input.operationId)) fail(400, 'Identificador de operación no válido.');
        return orgLock(actor, async () => {
          // Check authorization again after acquiring the organization lease.
          admin(await actorFor(uid));
          const creating = action === 'users.create';
          const targetUid = creating ? 'managed_' + createHash('sha256').update(actor.organizationId + ':' + input.operationId).digest('hex').slice(0,40) : input.uid;
          if (!id(targetUid) || targetUid === uid) fail(400, 'No puedes modificar tu propia cuenta.');
          const ref = userRef(targetUid), current = (await ref.get()).data();
          const op = db.collection('organizations').doc(actor.organizationId).collection('_operations').doc(input.operationId);
          const prior = (await op.get()).data();
          const fingerprint = createHash('sha256').update(JSON.stringify({ action, targetUid, ...desired, email: creating ? input.email?.trim().toLowerCase() : null, revision: input.revision ?? 0 })).digest('hex');
          if (prior && prior.fingerprint !== fingerprint) fail(409, 'La solicitud ya se utilizó con otros datos.');
          if (prior?.complete) return { user: publicProfile((await ref.get()).data()) };
          if (prior && current?.revision !== prior.revision) fail(409, 'Otra operación reemplazó esta solicitud. Actualiza el perfil.');
          if (!creating && (!current || current.organizationId !== actor.organizationId)) fail(403, 'Cuenta fuera de tu organización.');
          if (!prior && !creating && input.revision !== (current.revision ?? 0)) fail(409, 'El perfil cambió. Actualiza antes de guardar.');
          const accounts = await listUsers(actor);
          for (const responsible of desired.wellbeingUids) {
            const p = accounts.find(p => p.uid === responsible);
            if (!p?.active || p.role !== 'WELLBEING') fail(400, 'Cada responsable debe ser Bienestar activo de tu organización.');
          }
          if (current?.role === 'ADMIN' && current.active && (!desired.active || desired.role !== 'ADMIN') && !accounts.some(p => p.uid !== targetUid && p.role === 'ADMIN' && p.active)) fail(409, 'Debe quedar un administrador activo.');
          const affected = accounts.filter(p => p.role === 'WORKER' && assignedIds(p).includes(targetUid) && (!desired.active || desired.role !== 'WELLBEING'));
          if (affected.length > 400) fail(409, 'La cuenta requiere una migración administrativa por volumen.');
          if (creating) {
            const email = text(input.email, 3, 254, 'Correo').toLowerCase();
            if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) fail(400, 'Correo no válido.');
            text(input.password, 12, 128, 'Contraseña inicial');
            try { await auth.getUser(targetUid); }
            catch (e) { if (e.code !== 'auth/user-not-found') throw e; await auth.createUser({ uid: targetUid, email, password: input.password, displayName: desired.name, disabled: true }); }
          }
          // Permission changes fail closed. Editing an area or an assignment must not sign the worker out.
          const lifecycleChange = creating || prior?.revokeSessions === true || current?.role !== desired.role || current?.active !== desired.active;
          const revision = prior?.revision ?? (current?.revision ?? 0) + 1;
          const next = { ...desired, uid: targetUid, organizationId: actor.organizationId, active: lifecycleChange ? false : desired.active, revision };
          await db.runTransaction(async tx => {
            const a = (await tx.get(userRef(uid))).data();
            if (!a?.active || a.role !== 'ADMIN' || a.organizationId !== actor.organizationId) fail(403, 'Tus permisos cambiaron.');
            tx.set(ref, next);
            affected.forEach(p => tx.update(userRef(p.uid), { wellbeingUids: assignedIds(p).filter(x => x !== targetUid), wellbeingUid: FieldValue.delete(), revision: (p.revision ?? 0) + 1 }));
            tx.set(op, { fingerprint, revision, complete: false, targetUid, revokeSessions:lifecycleChange, request:{action,...desired,uid:targetUid,revision:input.revision??0,email:creating?input.email.trim().toLowerCase():null,operationId:input.operationId} });
            tx.set(db.collection('organizations').doc(actor.organizationId).collection('audit').doc(), { actorUid: uid, action, target: targetUid, at: FieldValue.serverTimestamp(), result: 'PENDING',
              before: current ? publicProfile(current) : null, after: publicProfile({ ...next, active: desired.active }) });
          });
          // Firestore must deny existing tokens before Auth is contacted: an Auth outage cannot leave the old profile active.
          if (lifecycleChange) {
            await auth.updateUser(targetUid, { disabled: true });
            await auth.revokeRefreshTokens(targetUid);
          }
          await auth.updateUser(targetUid, { disabled: !desired.active, displayName: desired.name });
          await db.runTransaction(async tx => {
            tx.update(ref, { active: desired.active }); tx.update(op, { complete: true });
            tx.set(db.collection('organizations').doc(actor.organizationId).collection('audit').doc(), { actorUid: uid, action, target: targetUid, at: FieldValue.serverTimestamp(), result: 'OK' });
          });
          return { user: publicProfile({ ...next, active: desired.active }) };
        });
      }
      if (action === 'runs.list' || action === 'runs.detail') {
        await workerFor(actor, input.workerUid, action === 'runs.list');
        const adminView = actor.role === 'ADMIN';
        if (action === 'runs.detail' && adminView) fail(403, 'Administración no accede a resultados detallados.');
        const value = await audited(actor, action, input.workerUid, async () => {
          const col = userRef(input.workerUid).collection(adminView ? 'tracking' : 'results');
          if (action === 'runs.detail') {
            if (!id(input.runId)) fail(400, 'Evaluación no válida.');
            const snap = await col.doc(input.runId).get();
            if (!snap.exists || !snap.get('complete')) fail(404, 'Evaluación no disponible.');
            const chunks = await snap.ref.collection('chunks').orderBy('index').get();
            if (chunks.size !== snap.get('chunkCount')) fail(409, 'Evaluación incompleta.');
            return { run: { id: snap.id, ...snap.data() }, chunks: chunks.docs.map(d => d.get('json')) };
          }
          let q = adminView ? col : col.where('complete', '==', true);
          q = q.orderBy('startedAtMillis', 'desc').orderBy(FieldPath.documentId()).limit(25);
          if (input.after) q = q.startAfter(input.after.startedAtMillis, input.after.id);
          const page = await q.get();
          return { runs: page.docs.map(d => ({ id: d.id, kind: d.get('kind'), status: d.get('status'), startedAtMillis: d.get('startedAtMillis'),
            ...(adminView ? {} : { summaryJson: d.get('summaryJson'), title: d.get('title') }) })), more: page.size === 25 };
        });
        await workerFor(actor, input.workerUid, action === 'runs.list');
        return value;
      }
      if (action === 'alerts.list' || action === 'alerts.ensure') {
        await workerFor(actor, input.workerUid);
        if (!id(input.runId)) fail(400, 'Evaluación no válida.');
        const value = await audited(actor, action, input.workerUid, async () => {
          await ensureAlerts(db, input.workerUid, input.runId, uid);
          const page = await userRef(input.workerUid).collection('alerts').where('runId', '==', input.runId).get();
          return { alerts: page.docs.map(d => d.data()) };
        });
        await workerFor(actor, input.workerUid); return value;
      }
      if (action === 'followups.list' || action === 'followups.add') {
        await workerFor(actor, input.workerUid);
        const col = userRef(input.workerUid).collection('followups');
        if (action === 'followups.list') {
          const value = await audited(actor, action, input.workerUid, async () => {
            let q = col.orderBy('createdAtMillis', 'desc').orderBy(FieldPath.documentId()).limit(25);
            if (input.after) q = q.startAfter(input.after.createdAtMillis, input.after.id);
            const page = await q.get();
            return { followups: page.docs.map(d => ({ id: d.id, ...d.data() })), more: page.size === 25 };
          });
          await workerFor(actor, input.workerUid); return value;
        }
        const content = text(input.text, 1, 4000, 'Seguimiento');
        if (!id(input.operationId)) fail(400, 'Identificador no válido.');
        const ref = col.doc(uid + '_' + input.operationId);
        await db.runTransaction(async tx => {
          const [a, w, old] = await Promise.all([tx.get(userRef(uid)), tx.get(userRef(input.workerUid)), tx.get(ref)]);
          if (!a.get('active') || a.get('role') !== 'WELLBEING' || !w.get('active') || w.get('role') !== 'WORKER' || a.get('organizationId') !== w.get('organizationId') || !assignedIds(w.data()).includes(uid)) fail(403, 'La asignación cambió.');
          if (old.exists) { if (old.get('text') !== content) fail(409, 'La solicitud ya fue utilizada.'); return; }
          tx.create(ref, { authorUid: uid, authorName: a.get('name'), workerUid: input.workerUid, text: content, createdAtMillis: Date.now() });
          tx.create(db.collection('organizations').doc(actor.organizationId).collection('audit').doc(), { actorUid: uid, action, target: input.workerUid, at: FieldValue.serverTimestamp(), result: 'OK' });
        });
        return { saved: true };
      }
      if (action === 'dashboard') {
        admin(actor);
        return audited(actor, action, 'dashboard', async () => {
          const workers = (await listUsers(actor)).filter(p => p.role === 'WORKER');
          const [tracking, alerts] = await Promise.all([
            db.collectionGroup('tracking').where('organizationId', '==', actor.organizationId).get(),
            db.collectionGroup('alerts').where('organizationId', '==', actor.organizationId).get()]);
          return filteredDashboard(workers, tracking.docs.map(d => ({ id: d.id, ...d.data() })), alerts.docs.map(d => d.data()), input.filters);
        });
      }
      if (action === 'sync.telemetry') {
        admin(actor);
        return audited(actor, action, 'syncTelemetry', async () => {
          const workers = (await listUsers(actor)).filter(p => p.role === 'WORKER' && p.active);
          const reports = await db.collectionGroup('telemetry').where('organizationId', '==', actor.organizationId).get();
          return summarizeSyncTelemetry(workers, reports.docs.filter(d => d.id === 'sync').map(d => ({ ...d.data(),
            reportedAtMillis: d.get('reportedAt')?.toMillis() ?? 0 })));
        });
      }
      if (action === 'accessRequests.list' || action === 'accessRequests.resolve') {
        admin(actor);
        try {
          if (action === 'accessRequests.list') {
            return await audited(actor, action, 'accessRequests', () => listAccessRequests(db, actor.organizationId, { status: input.status ?? 'PENDING', after: input.after }));
          }
          const resolved = await resolveAccessRequest(db, actor.organizationId, uid, input);
          await audit(actor, action, `accessRequests/${resolved.id}`, 'OK', { status: resolved.status });
          return resolved;
        } catch (error) {
          if (error instanceof RequestError) fail(error.status, error.message);
          throw error;
        }
      }
      if (action === 'audit.list') {
        admin(actor);
        return audited(actor, action, 'audit', async () => {
          let q = db.collection('organizations').doc(actor.organizationId).collection('audit').orderBy('at', 'desc').orderBy(FieldPath.documentId()).limit(25);
          if (input.after) {
            if (!id(input.after)) fail(400, 'Cursor no válido.');
            const cursor = await db.collection('organizations').doc(actor.organizationId).collection('audit').doc(input.after).get();
            if (!cursor.exists) fail(400, 'Cursor no válido.');
            q = q.startAfter(cursor);
          }
          const page = await q.get();
          // Snapshots before/after are kept server-side; UI receives operational metadata only.
          return { entries: page.docs.map(d => ({ id: d.id, actorUid: d.get('actorUid'), action: d.get('action'), target: d.get('target'), result: d.get('result'), atMillis: d.get('at')?.toMillis() ?? 0 })), more: page.size === 25 };
        });
      }
      fail(400, 'Acción no válida.');
    } catch (error) {
      if (error instanceof ServiceError && error.status === 403) await audit(actor, action.slice(0,80), 'denied', 'DENIED');
      throw error;
    }
  };
}
