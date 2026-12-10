import { createHash, randomUUID } from 'node:crypto';

/**
 * Public credential requests from the SamiMine download site (web/).
 * Requests never create accounts: an administrator reviews them in the Android
 * administration panel and creates the account with the audited management service.
 * This module has no Firebase imports so the web dev server can reuse the validator.
 */
export class RequestError extends Error { constructor(status, message) { super(message); this.status = status; } }
const fail = (status, message) => { throw new RequestError(status, message); };

export const REASONS = ['NEW_ACCOUNT', 'FORGOT_PASSWORD', 'ACCOUNT_LOCKED'];
export const ROLES = ['WORKER', 'WELLBEING'];
export const STATUSES = ['PENDING', 'ATTENDED', 'REJECTED'];
export const LIMITS = { perIpPerHour: 5, perEmailPerDay: 3, globalPerHour: 200 };
const EMAIL = /^[^\s@<>"]+@[^\s@<>"]+\.[^\s@<>"]{2,}$/;
// Letters (any script), spaces, apostrophes, dots and hyphens. Rejects markup and control characters.
const NAME = /^[\p{L}][\p{L}\p{M} .'-]*$/u;
const PLAIN = /^[^<>\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]*$/u;

const field = (value, min, max, label, pattern = PLAIN) => {
  if (value == null) value = '';
  if (typeof value !== 'string') fail(400, `${label} no es válido.`);
  const clean = value.normalize('NFC').replace(/\s+/g, ' ').trim();
  if (clean.length < min || clean.length > max || !pattern.test(clean)) fail(400, `${label} no es válido.`);
  return clean;
};

export function validateAccessRequest(input) {
  if (!input || typeof input !== 'object' || Array.isArray(input)) fail(400, 'Solicitud no válida.');
  // Honeypot: people never see this field; bots that fill it get a silent, fake success.
  if (typeof input.website === 'string' && input.website.trim()) return { spam: true };
  const request = {
    name: field(input.name, 3, 100, 'El nombre', NAME),
    email: field(input.email, 6, 254, 'El correo').toLowerCase(),
    documentId: field(input.documentId, 0, 20, 'El documento de identidad', /^[A-Za-z0-9-]*$/),
    area: field(input.area, 0, 100, 'El área'),
    position: field(input.position, 0, 100, 'El cargo'),
    role: input.role ?? 'WORKER',
    reason: input.reason ?? 'NEW_ACCOUNT',
    message: field(input.message, 0, 500, 'El mensaje'),
  };
  if (!EMAIL.test(request.email)) fail(400, 'El correo no es válido.');
  if (!ROLES.includes(request.role)) fail(400, 'El perfil solicitado no es válido.');
  if (!REASONS.includes(request.reason)) fail(400, 'El motivo no es válido.');
  if (input.consent !== true) fail(400, 'Debes aceptar el uso de tus datos para gestionar el acceso.');
  return request;
}

export const hashOf = (salt, value) => createHash('sha256').update(`${salt}:${value}`).digest('hex').slice(0, 40);

/** Short reference people can quote to the administrator. Not guessable, not an identifier of the person. */
const referenceCode = () => randomUUID().replace(/-/g, '').slice(0, 8).toUpperCase();

export function createAccessRequestHandler(db, { organizationId, now = () => Date.now() }) {
  if (!/^[A-Za-z0-9_-]{1,100}$/.test(organizationId ?? '')) throw Error('organizationId no válido');
  const org = db.collection('organizations').doc(organizationId);
  return async function submit(input, clientAddress) {
    const request = validateAccessRequest(input);
    if (request.spam) return { ok: true, reference: referenceCode() };
    const time = now();
    const ipKey = hashOf(organizationId, `ip:${clientAddress ?? 'unknown'}`);
    const emailKey = hashOf(organizationId, `email:${request.email}`);
    const limits = org.collection('_accessRequestLimits');
    const requests = org.collection('accessRequests');
    const result = await db.runTransaction(async tx => {
      // The forwarded address can be forged, so a global hourly cap bounds the worst case.
      const globalRef = limits.doc(`global-${Math.floor(time / 3600_000)}`);
      const [ipSnap, emailSnap, globalSnap] = await Promise.all([tx.get(limits.doc(ipKey)), tx.get(limits.doc(emailKey)), tx.get(globalRef)]);
      const recent = (snap, window) => (snap.get('times') ?? []).filter(t => typeof t === 'number' && time - t < window);
      const ipTimes = recent(ipSnap, 3600_000), emailTimes = recent(emailSnap, 86_400_000);
      const openId = emailSnap.get('openRequestId');
      const openSnap = openId ? await tx.get(requests.doc(openId)) : null; // all reads precede writes
      if (ipTimes.length >= LIMITS.perIpPerHour) fail(429, 'Recibimos demasiadas solicitudes desde tu conexión. Inténtalo en una hora.');
      if ((globalSnap.get('count') ?? 0) >= LIMITS.globalPerHour) fail(429, 'El registro de solicitudes está saturado. Inténtalo en una hora.');
      tx.set(globalRef, { count: (globalSnap.get('count') ?? 0) + 1, expiresAt: new Date(time + 7_200_000) });
      tx.set(limits.doc(ipKey), { times: [...ipTimes, time], expiresAt: new Date(time + 3600_000) });
      // Every submission gets its own code. Codes are never returned for an existing request, so
      // typing someone else's email reveals nothing and cannot be used to impersonate them.
      const reference = referenceCode();
      // Same email: keep one open request (extra codes are attached to it) and answer exactly as if
      // it were new, so the form never reveals whether someone already asked for access.
      if (openSnap?.exists && openSnap.get('status') === 'PENDING') {
        tx.update(requests.doc(openId), { otherReferences: [...(openSnap.get('otherReferences') ?? []), reference].slice(-10), updatedAt: new Date(time) });
        tx.set(limits.doc(emailKey), { times: [...emailTimes, time].slice(-10), openRequestId: openId, expiresAt: new Date(time + 86_400_000) });
        return { reference, created: false };
      }
      if (emailTimes.length >= LIMITS.perEmailPerDay) return { reference, created: false };
      const ref = requests.doc();
      tx.create(ref, { ...request, reference, otherReferences: [], status: 'PENDING', organizationId, createdAt: new Date(time), updatedAt: new Date(time), emailKey });
      tx.set(limits.doc(emailKey), { times: [...emailTimes, time], openRequestId: ref.id, expiresAt: new Date(time + 86_400_000) });
      return { reference, created: true };
    });
    return { ok: true, reference: result.reference };
  };
}

/** Administrator actions, called from service.mjs so they share its audit and authorization. */
export async function listAccessRequests(db, organizationId, { status = 'PENDING', after } = {}) {
  if (!STATUSES.includes(status)) fail(400, 'Estado no válido.');
  const collection = db.collection('organizations').doc(organizationId).collection('accessRequests');
  let q = collection.where('status', '==', status).orderBy('createdAt', 'desc').limit(25);
  if (after) {
    if (typeof after !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(after)) fail(400, 'Cursor no válido.');
    const cursor = await collection.doc(after).get();
    if (!cursor.exists) fail(400, 'Cursor no válido.');
    q = q.startAfter(cursor);
  }
  const page = await q.get();
  return { requests: page.docs.map(d => ({ id: d.id, reference: d.get('reference'), name: d.get('name'), email: d.get('email'),
    documentId: d.get('documentId') ?? '', area: d.get('area') ?? '', position: d.get('position') ?? '', role: d.get('role'),
    reason: d.get('reason'), message: d.get('message') ?? '', status: d.get('status'), otherReferences: d.get('otherReferences') ?? [],
    createdAtMillis: d.get('createdAt')?.toMillis?.() ?? 0 })), more: page.size === 25 };
}

export async function resolveAccessRequest(db, organizationId, actorUid, { requestId, status, note }) {
  if (typeof requestId !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(requestId)) fail(400, 'Solicitud no válida.');
  if (!['ATTENDED', 'REJECTED'].includes(status)) fail(400, 'Estado no válido.');
  const cleanNote = field(note, 0, 300, 'La nota');
  const org = db.collection('organizations').doc(organizationId);
  const ref = org.collection('accessRequests').doc(requestId);
  return db.runTransaction(async tx => {
    const snap = await tx.get(ref);
    if (!snap.exists) fail(404, 'La solicitud no existe.');
    if (snap.get('status') !== 'PENDING') fail(409, 'La solicitud ya fue atendida.');
    const emailRef = snap.get('emailKey') ? org.collection('_accessRequestLimits').doc(snap.get('emailKey')) : null;
    const emailSnap = emailRef ? await tx.get(emailRef) : null;
    tx.update(ref, { status, resolvedBy: actorUid, resolutionNote: cleanNote, updatedAt: new Date() });
    // Closing the request lets the same person ask again later.
    if (emailSnap?.exists && emailSnap.get('openRequestId') === requestId) tx.update(emailRef, { openRequestId: null });
    return { id: requestId, status };
  });
}
