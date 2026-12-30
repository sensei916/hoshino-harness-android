import {newIdentity,dial} from '../node-host/dist/plugins/hoshino-mesh/transport.js';
import {spawn} from 'node:child_process';
import {mkdtemp,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {once} from 'node:events';
import {createInterface} from 'node:readline';
import {resolve} from 'node:path';
import assert from 'node:assert/strict';
const key=newIdentity(),dir=await mkdtemp(join(tmpdir(),'mesh-cli-'));
const cwd=resolve(process.argv[2]??'dist/checks/worker');
const p=spawn('npx',['--offline','hoshino-worker','up'],{cwd,detached:true,stdio:['ignore','pipe','ignore'],env:{
  HOME:dir,PATH:process.env.PATH,HOSHINO_BIND:'127.0.0.1',HOSHINO_PORT:'0',HOSHINO_PHONE_PUBLIC:key.publicKey.toString('hex')
}});
const stop=()=>{try{process.kill(-p.pid,'SIGTERM');}catch{}};
const timer=setTimeout(stop,60000);
const closed=once(p,'close');
try{
  let paired=false;
  for await (const line of createInterface({input:p.stdout})){
    if(!line.startsWith('{'))continue;
    const link=await dial(JSON.parse(line),key);
    try{
      const r=await link.ask({op:'status'});
      assert.ok(r.tasks.includes('verify'));assert.equal(r.version,2);assert.equal(r.role,'worker');
      console.log(JSON.stringify({entry:'npx --offline hoshino-worker up',paired:true,...r}));
      paired=true;break;
    }finally{link.close();}
  }
  assert.ok(paired,'CLI did not return a usable contact card');
}finally{clearTimeout(timer);stop();await closed;await rm(dir,{recursive:true,force:true});}
