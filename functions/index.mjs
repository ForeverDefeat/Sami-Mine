import { initializeApp } from 'firebase-admin/app';
import { getFirestore } from 'firebase-admin/firestore';
import { getAuth } from 'firebase-admin/auth';
import { onRequest } from 'firebase-functions/v2/https';
import { onDocumentWritten } from 'firebase-functions/v2/firestore';
import { ensureAlerts } from './alerts.mjs';
import { createManagementService, ServiceError } from './service.mjs';

initializeApp();
const execute = createManagementService(getFirestore(), getAuth());
export const evaluatePreventiveAlerts = onDocumentWritten({ document: 'users/{workerUid}/results/{runId}', region: 'southamerica-east1', retry: true }, async event => {
  if (event.data?.after?.get('complete') === true && event.data.before?.get('complete') !== true) {
    await ensureAlerts(getFirestore(), event.params.workerUid, event.params.runId);
  }
});
export const management = onRequest({ region: 'southamerica-east1', invoker: 'public', timeoutSeconds: 120, memory: '512MiB', maxInstances: 10 }, async (req, res) => {
  res.set('Cache-Control', 'no-store');
  if (req.method !== 'POST') return res.status(405).json({ error: 'Método no permitido' });
  if (Number(req.headers['content-length'] ?? 0) > 65536) return res.status(413).json({ error: 'Solicitud demasiado grande' });
  try {
    if (Buffer.byteLength(JSON.stringify(req.body ?? {}), 'utf8') > 65536) throw new ServiceError(413, 'Solicitud demasiado grande.');
    const token = /^Bearer (.+)$/.exec(req.headers.authorization ?? '')?.[1];
    if (!token) throw new ServiceError(401, 'Inicia sesión nuevamente.');
    let identity;
    try { identity = await getAuth().verifyIdToken(token, true); }
    catch { throw new ServiceError(401, 'Sesión no válida. Vuelve a ingresar.'); }
    res.json(await execute(identity.uid, req.body));
  } catch (error) {
    if (['auth/email-already-exists', 'auth/invalid-email', 'auth/invalid-password'].includes(error.code)) {
      return res.status(400).json({ error: 'El correo ya existe o las credenciales iniciales no son válidas.' });
    }
    // Never log request bodies: account creation carries a temporary password.
    if (!(error instanceof ServiceError)) console.error('Management operation failed', error.code ?? error.name);
    res.status(error instanceof ServiceError ? error.status : 503).json({ error: error instanceof ServiceError ? error.message : 'No se pudo completar la operación. Reintenta con la misma solicitud.' });
  }
});
