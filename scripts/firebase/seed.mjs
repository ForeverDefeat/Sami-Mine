import { initializeApp, applicationDefault } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { getFirestore } from 'firebase-admin/firestore';
import { randomBytes } from 'node:crypto';
import { writeFile, mkdir } from 'node:fs/promises';
import { resolve } from 'node:path';

const emulator = process.argv.includes('--emulator');
const resetDemoCredentials = process.argv.includes('--reset-demo-credentials');
const project = emulator ? 'demo-samimine' : process.argv[process.argv.indexOf('--project') + 1];
if (project !== (emulator ? 'demo-samimine' : 'samimine-dev')) throw Error('Only the approved development project is allowed.');
if (resetDemoCredentials && (emulator || project !== 'samimine-dev')) throw Error('Credential reset requires the explicit samimine-dev project.');
if (emulator) {
  process.env.FIREBASE_AUTH_EMULATOR_HOST = '127.0.0.1:9099';
  process.env.FIRESTORE_EMULATOR_HOST = '127.0.0.1:8080';
} else {
  if (process.env.FIREBASE_AUTH_EMULATOR_HOST || process.env.FIRESTORE_EMULATOR_HOST) throw Error('Remove emulator environment variables for development provisioning.');
}
initializeApp({ projectId: project, ...(emulator ? {} : { credential: applicationDefault() }) });
const auth = getAuth();
const db = getFirestore();
const fixtures = [
  { uid: 'pilot-wellbeing', name: 'Bienestar de prueba', role: 'WELLBEING', wellbeingUid: null },
  { uid: 'pilot-admin', name: 'Administración de prueba', role: 'ADMIN', wellbeingUid: null },
  { uid: 'pilot-worker-a', name: 'Trabajador A', role: 'WORKER', wellbeingUid: 'pilot-wellbeing' },
  { uid: 'pilot-worker-b', name: 'Trabajador B', role: 'WORKER', wellbeingUid: 'pilot-wellbeing' },
  { uid: 'pilot-worker-c', name: 'Trabajador C', role: 'WORKER', wellbeingUid: null },
];
const demoCredentials = {
  'pilot-wellbeing': { email: 'health@demo.test', password: 'Demo123!' },
  'pilot-admin': { email: 'admin@demo.test', password: 'Demo123!' },
  'pilot-worker-a': { email: 'worker.a@demo.test', password: 'Demo123!' },
  'pilot-worker-b': { email: 'worker.b@demo.test', password: 'Demo123!' },
  'pilot-worker-c': { email: 'worker.c@demo.test', password: 'Demo123!' },
};
const credentials = [];
if (resetDemoCredentials) {
  // Preflight every target before changing any live Auth account.
  const targets = await Promise.all(fixtures.map(async fixture => {
    const account = await auth.getUser(fixture.uid);
    const profile = await db.doc(`users/${fixture.uid}`).get();
    if (!profile.exists || profile.get('uid') !== fixture.uid || profile.get('role') !== fixture.role ||
        profile.get('organizationId') !== 'pilot-mine' || account.email !== `${fixture.uid}@samimine.example`) {
      throw Error(`Refusing to change unexpected account/profile ${fixture.uid}.`);
    }
    return { fixture, target: demoCredentials[fixture.uid] };
  }));
  for (const { fixture, target } of targets) {
    await auth.updateUser(fixture.uid, { email: target.email, password: target.password, displayName: fixture.name });
    credentials.push({ uid: fixture.uid, ...target });
  }
} else for (const fixture of fixtures) {
  const email = emulator ? demoCredentials[fixture.uid].email : `${fixture.uid}@samimine.example`;
  const password = emulator ? demoCredentials[fixture.uid].password : null;
  let account;
  try { account = await auth.getUser(fixture.uid); }
  catch (error) { if (error.code !== 'auth/user-not-found') throw error; }
  if (!account) {
    const initialPassword = password ?? randomBytes(24).toString('base64url') + '!1aA';
    await auth.createUser({ uid: fixture.uid, email, password: initialPassword, displayName: fixture.name, emailVerified: false });
    credentials.push({ uid: fixture.uid, email, password: initialPassword });
  } else if (emulator) {
    // The emulator is disposable test data; keep its credentials predictable across reseeds.
    await auth.updateUser(fixture.uid, { email, password, displayName: fixture.name });
    credentials.push({ uid: fixture.uid, email, password });
  }
  // Do not overwrite assignments or reactivate accounts on a rerun.
  const profile = db.doc(`users/${fixture.uid}`);
  if (!(await profile.get()).exists) await profile.create({ ...fixture, wellbeingUids: fixture.wellbeingUid ? [fixture.wellbeingUid] : [], revision: 0, shift: '', organizationId: 'pilot-mine', active: true, area: 'Área de prueba', employment: 'Demostración' });
}
await mkdir('.local', { recursive: true });
if (credentials.length) {
  const file = resolve('.local', `pilot-accounts-${Date.now()}.json`);
  await writeFile(file, JSON.stringify({ project, accounts: credentials }, null, 2), { flag: 'wx', mode: 0o600 });
  console.log(`Created ${credentials.length} accounts. Credentials saved locally in ${file}; never commit or paste this file into logs.`);
} else console.log('Accounts already exist; no passwords or assignments were changed.');
