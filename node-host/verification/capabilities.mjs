import {readFileSync,writeFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
import assert from 'node:assert/strict';
import {modes,defaults} from '../dist/plugins/hoshino-m2/config.js';
import {sessionToolDeny} from '../dist/plugins/hoshino-m2/tool-mask.js';
import {tierGate} from '../dist/plugins/android-policy/tier.js';
import {allowedForDriver} from '../dist/plugins/hoshino-unified/codex.js';
const dir='../docs/verification/kernel-comparison/';
const read=file=>JSON.parse(readFileSync(file));
const save=(name,data)=>writeFileSync(dir+name+'.json',JSON.stringify(data,null,1)+'\n');
const a=read('dist/generated-self-root/self/manifest.json');
const base=read(process.argv[2]??dir+'291-schema.json');
const names=a.tools.map(t=>t.name);
assert.deepEqual(a.tools,base.tools);
save('291-schema',{commit:base.commit,appVersion:base.appVersion,dshVersion:base.dshVersion,tools:base.tools});
const matrix={};
for(const mode of modes){
  const tier=mode.readOnly?'read-only':'workspace-write';
  const deny=new Set(sessionToolDeny(names,mode,tier));
  const visible=names.filter(n=>!deny.has(n));
  const admitted=visible.filter(n=>tierGate(tier,mode.id==='plan',n).kind!=='deny');
  matrix[mode.id]={tier,visibleByMask:visible,admittedByTier:admitted,
    excludedInLabB:visible.filter(n=>!allowedForDriver(n))};
}
const prompts={};
for(const id of ['collapsed','phone','web','all']){
  const path='test/prompt-surface/'+id+'.json';
  const {tools}=read(path);
  prompts[id]={path,sha256:createHash('sha256').update(readFileSync(path)).digest('hex'),count:tools.length,
    visible:tools.map(t=>t.name)};
}
save('matrix',{base:base.commit,version:a.appVersion,dsh:a.dshVersion,registered:names.length,
  approval:defaults['approval.json'],providers:defaults['routing.json'],schemaDelta:[],prompts,matrix,
  labDriverExcluded:names.filter(n=>!allowedForDriver(n))});
console.log(a.appVersion,names.length,names.filter(n=>!allowedForDriver(n)));
