import { spawnSync } from 'node:child_process';
import { join } from 'node:path';
for (const args of [['--test', 'scripts/firebase/rules.test.mjs'], ['--test', 'functions/test/service.test.mjs']]) {
  const result = spawnSync(process.execPath, args, { stdio: 'inherit', env: { ...process.env, GCLOUD_PROJECT: 'demo-samimine' } });
  if (result.status !== 0) process.exit(result.status ?? 1);
}
if (process.argv.includes('--android')) {
  const adb = join(process.env.LOCALAPPDATA, 'Android', 'Sdk', 'platform-tools', 'adb.exe');
  const checked = (command,args,options={}) => {
    const result=spawnSync(command,args,{stdio:'inherit',...options});
    if(result.status!==0) throw Error('Acceptance command failed: '+command);
    return result;
  };
  try {
    for(const port of [19099,15001]) checked(adb,['reverse','tcp:'+port,'tcp:'+port]);
    checked(process.env.ComSpec ?? 'cmd.exe',['/d','/c','gradlew.bat',':app:assembleDebug',':app:assembleDebugAndroidTest','--console=plain']);
    for(const apk of ['app/build/outputs/apk/debug/app-debug.apk','app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']) checked(adb,['install','-r','-t',apk]);
    const result=checked(adb,['shell','am','instrument','-w','-e','class','dev.studios.samimine.ui.ManagementServiceAndroidTest','-e','managementService','true','dev.studios.samimine.test/dev.studios.samimine.SamiMineTestRunner'],{stdio:'pipe',encoding:'utf8',maxBuffer:4000000});
    console.log(result.stdout);
    if(!/OK \(1 test\)/.test(result.stdout)) throw Error('Android acceptance did not pass.');
    for(const name of ['management-dashboard.png','management-audit.png']) checked(adb,['pull','/sdcard/Android/data/dev.studios.samimine/files/'+name,'.local/'+name]);
  } finally {
    for(const port of [19099,15001]) spawnSync(adb,['reverse','--remove','tcp:'+port],{stdio:'inherit'});
  }
}
