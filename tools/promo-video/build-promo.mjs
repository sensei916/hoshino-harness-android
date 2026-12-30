#!/usr/bin/env node
import {spawnSync} from 'node:child_process';
import {existsSync,readFileSync,mkdirSync,copyFileSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import {dirname,join,resolve} from 'node:path';
import {createHash} from 'node:crypto';
const tool=dirname(fileURLToPath(import.meta.url)),root=resolve(tool,'../..');
const argv=process.argv.slice(2);
const arg=(flag,def)=>argv.includes(flag)?argv[argv.indexOf(flag)+1]:def;
const out=resolve(arg('--out-dir',join(root,'dist/delivery')));
const ui=resolve(arg('--ui-dir',join(root,'dist/checks/ui')));
const report=resolve(arg('--verification',join(out,'VERIFICATION.json')));
const checks=resolve(arg('--checks',dirname(ui)));
const src=JSON.parse(readFileSync(report,'utf8'));
const facts=src.promoFacts;
if(!(facts?.token?.before&&facts?.serviceBench?.results?.length===3&&facts?.mesh?.faces))throw Error('Missing measured campaign inputs');
const fileHash=file=>createHash('sha256').update(readFileSync(file)).digest('hex');
const env={...process.env,PYTHONUNBUFFERED:'1',OPENBLAS_NUM_THREADS:'1',OMP_NUM_THREADS:'1'};
function run(command,args){
 const r=spawnSync(command,args,{cwd:root,stdio:'inherit',env});
 if(r.error)throw r.error;
 if(r.status!==0)throw Error('Failed '+args[0]+' '+r.status);
}
const python=(name,...args)=>run('python3',[join(tool,name+'.py'),...args]);
mkdirSync(out,{recursive:true});
if(!argv.includes('--layout-only')){
 const packagePath=resolve(arg('--apk',join(out,'Hoshino-Harness-'+facts.version+'-arm64-v8a.apk')));
 if(!src.apk?.sha256||fileHash(packagePath)!==src.apk.sha256)throw Error('Re-verify the signed APK before rendering');
}
const spin=join(checks,'3d/blender');
if(!existsSync(join(spin,'0600.png'))){
 mkdirSync(spin,{recursive:true});
 run('blender',['-b','--factory-startup','--disable-autoexec','-t','4','--python-exit-code','1',
  '--python',join(root,'plugins/hoshino-studio-3d/blender.py'),'--',join(checks,'3d/gyroscope.glb'),spin,'600']);
}
for(let i=1;i<=600;i++)if(!existsSync(join(spin,String(i).padStart(4,'0')+'.png')))throw Error('Missing render '+i);
if(!existsSync(join(checks,'flight/viewport-report.json')))run(process.execPath,[join(tool,'web-lab.mjs'),checks]);
const audio=join(checks,'audio'),mix=join(audio,'master.m4a'),meta=join(audio,'master.json');
if(argv.includes('--rebuild-audio')||!existsSync(meta)||!existsSync(mix)){
 python('voiceover',audio,'--speed','.96');
 python('synth-audio',audio);
 python('master',audio);
}
const record=JSON.parse(readFileSync(meta,'utf8'));
if(!record.passed||fileHash(mix)!==record.sha256)throw Error('Unverified soundtrack');
python('captions',out);
const ratio=arg('--ratio','both');
const variants=ratio==='both'?['9x16','16x9']:[ratio];
for(const id of variants){
 if(!['9x16','16x9'].includes(id))throw Error('Bad aspect');
 const base=['--ratio',id,'--verification',report,'--ui',ui,'--checks',checks];
 const layout=join(checks,'layout');
 python('render',...base,'--out',layout,'--contacts');
 if(argv.includes('--layout-only'))continue;
 const name='Hoshino-Harness-M4-Promo-'+id+'.mp4';
 run(process.execPath,[join(tool,'render-frames.mjs'),...base,'--out',join(out,name),'--threads',arg('--threads','5')]);
}
if(!argv.includes('--layout-only')){
 copyFileSync(meta,join(out,'promo-audio-analysis.json'));
 if(variants.length===2&&!argv.includes('--separate-qa'))run(process.execPath,[join(tool,'verify-promo.mjs'),
  ...variants.map(id=>join(out,'Hoshino-Harness-M4-Promo-'+id+'.mp4'))]);
}
