// Preview by default. Run only with an explicit project and --apply after reviewing the counts.
import { initializeApp, applicationDefault } from 'firebase-admin/app';
import { getFirestore, FieldValue } from 'firebase-admin/firestore';
const project = process.argv[process.argv.indexOf('--project') + 1];
const emulator = project === 'demo-samimine';
if (!process.argv.includes('--project') || !['demo-samimine','samimine-dev'].includes(project)) throw Error('Specify --project demo-samimine or --project samimine-dev.');
if (emulator && !process.env.FIRESTORE_EMULATOR_HOST) throw Error('The demo migration requires FIRESTORE_EMULATOR_HOST.');
if (!emulator && process.env.FIRESTORE_EMULATOR_HOST) throw Error('Remove emulator variables for the development project.');
initializeApp({projectId:project,...(emulator?{}:{credential:applicationDefault()})});
const db=getFirestore();
const rows=(await db.collection('users').get()).docs;
const pending=rows.filter(d=>!Array.isArray(d.get('wellbeingUids')));
console.log(JSON.stringify({project,profilesToMigrate:pending.length,apply:process.argv.includes('--apply')}));
if(process.argv.includes('--apply')) {
  for(const row of pending) await db.runTransaction(async tx=>{
    const current=await tx.get(row.ref);
    if(Array.isArray(current.get('wellbeingUids'))) return;
    const legacy=current.get('wellbeingUid');
    const target=legacy?await tx.get(db.doc('users/'+legacy)):null;
    const ids=current.get('role')==='WORKER' && target?.get('role')==='WELLBEING' && target.get('active') && target.get('organizationId')===current.get('organizationId')?[legacy]:[];
    tx.update(row.ref,{wellbeingUids:ids,wellbeingUid:FieldValue.delete(),revision:(current.get('revision')??0)+1});
    tx.create(db.collection('organizations').doc(current.get('organizationId')).collection('audit').doc(),{actorUid:'migration',action:'assignments.migrate',target:row.id,result:'OK',at:FieldValue.serverTimestamp()});
  });
  console.log('Migration completed. Existing explicit lists were preserved.');
}
