import test from 'node:test';
import assert from 'node:assert/strict';
import {createInterface} from 'node:readline';
import {spawn,execFileSync,spawnSync} from 'node:child_process';
import {once} from 'node:events';
import {mkdtemp,mkdir,writeFile,readFile,rm} from 'node:fs/promises';
import {fileURLToPath} from 'node:url';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {startWorker} from '../dist/plugins/hoshino-mesh/worker.js';
import {dial,newIdentity} from '../dist/plugins/hoshino-mesh/transport.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {Scheduler} from '../dist/plugins/hoshino-mesh/scheduler.js';

test('自有私网固定中继只承载配对协议，端点实际核验身份，传回 Git 符号索引',{timeout:45000},async t=>{
  const dir=await mkdtemp(join(tmpdir(),'hh-local-hop-')),repo=join(dir,'source'),relay=join(dir,'relay');
  t.after(()=>rm(dir,{recursive:true,force:true}));
  const src=fileURLToPath(new URL('../../worker-cli/relay/hoshino-relay.c',import.meta.url));
  execFileSync('cc',['-O2','-std=c11','-Wall','-Wextra','-Werror','-pthread',src,'-o',relay]);
  const ip='127.0.0.1';
  for(const arg of [['0.0.0.0',ip,ip,'worker'],[ip,ip,'example.invalid','worker'],[ip,ip,ip,'http']])
    assert.equal(spawnSync(relay,arg).status,2);
  await mkdir(repo);
  const git=(...args)=>execFileSync('git',['-c','user.name=Case','-c','user.email=case@localhost',...args],{cwd:repo,encoding:'utf8'}).trim();
  git('init','-q');
  await writeFile(join(repo,'hello.kt'),'package sample\nfun welcome() = "do-not-copy-body"\n');
  await writeFile(join(repo,'model.ts'),'export type Point = {x:number};\nexport function square() {return 42}\n');
  git('add','.');git('commit','-qm','seed');
  const k=newIdentity();
  const server=await startWorker(join(dir,'pc'),ip,17732,[k.publicKey.toString('hex')],{indexProject:repo});
  t.after(()=>server.close());
  const p=spawn(relay,[ip,ip,ip,'worker'],{stdio:['ignore','pipe','ignore']});
  t.after(async()=>{if(p.exitCode===null&&p.signalCode===null){const end=once(p,'exit');p.kill();await end;}});
  let ready=false;
  for await(const line of createInterface({input:p.stdout})){ready=line.includes('17734');break;}
  assert.equal(ready,true,'端口 17734 需要可用');
  const card={...server.peer,port:17734};
  await assert.rejects(dial({...card,pin:'9'.repeat(64)},k));
  const link=await dial(card,k);
  try{
    const status=await link.ask({op:'status'});assert.equal(status.version,2);
    assert.equal(status.role,'worker');assert.ok(status.tasks.includes('index'));
  }finally{link.close();}
  const client=new Scheduler(join(dir,'phone'),new StudioRuntime(),async()=>k);
  await client.control({action:'pair',contact:JSON.stringify(card)});
  const result=await client.submit('sid',dir,{task:'index',output:'symbols'},AbortSignal.timeout(12000));
  assert.equal(result.location,'worker');
  const text=await readFile(join(dir,'symbols/index.json'),'utf8'),doc=JSON.parse(text);
  assert.equal(doc.commit,git('rev-parse','HEAD'));assert.equal(doc.symbols,3);
  assert.ok(text.includes('welcome')&&text.includes('square')&&!text.includes('do-not-copy-body'));
  t.diagnostic(JSON.stringify({verified:result.files.length,symbols:doc.symbols,received:result.received}));
});
