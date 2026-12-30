import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash,randomBytes} from 'node:crypto';
import {mkdtemp,rm,readFile,writeFile,stat,symlink} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {startWorker} from '../dist/plugins/hoshino-mesh/worker.js';
import {dial,newIdentity,packIdentity,unpackIdentity,peer} from '../dist/plugins/hoshino-mesh/transport.js';
import {Cas,blockSize,indexFile} from '../dist/plugins/hoshino-mesh/cas-sync.js';
import {Scheduler} from '../dist/plugins/hoshino-mesh/scheduler.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {meshTask} from '../dist/plugins/hoshino-studio-3d/mesh-qa.js';

const temp=async t=>{const dir=await mkdtemp(join(tmpdir(),'hoshino-mesh-'));t.after(()=>rm(dir,{recursive:true,force:true}));return dir;};
const start=async t=>{
  const root=await temp(t),rt=new StudioRuntime(),key=newIdentity();
  const server=await startWorker(join(root,'host'),'127.0.0.1',0,[key.publicKey.toString('hex')]);
  t.after(()=>server.close());
  const service=new Scheduler(join(root,'phone'),rt,async()=>unpackIdentity(packIdentity(key)));
  return {server,root,rt,key,service};
};
test('TLS certificate pin, Noise IK paired initiator, denied unknown peer and scoped block reads',async t=>{
  const {server,key,service,root}=await start(t);
  assert.throws(()=>peer({...server.peer,host:'203.0.113.42'}));
  await assert.rejects(dial({...server.peer,pin:'1'.repeat(64)},key),/指纹/);
  await assert.rejects(dial(server.peer,newIdentity()));
  assert.equal((await service.control({})).paired,false);
  const state=await service.control({action:'pair',contact:JSON.stringify(server.peer)});
  assert.equal(state.online,true);
  assert.equal((await stat(join(root,'host/server.key'))).mode&0o777,0o600);
  const link=await dial(server.peer,key);
  try{await assert.rejects(link.ask({op:'get',id:'b'.repeat(64)}));}finally{link.close();}
  await service.control({action:'forget'});assert.equal((await service.control({})).paired,false);
});
test('1 MiB block sync sends only changed data, no secrets, symlinks or mutable inputs; offline pure render falls back once',async t=>{
  const {server,service,root}=await start(t);
  await service.control({action:'pair',contact:JSON.stringify(server.peer)});
  const b=randomBytes(2*blockSize+18);
  b.write('ftyp',4);
  const path=join(root,'clip.mp4'),submit=()=>service.submit('s',root,{task:'verify',path:'clip.mp4'});
  await writeFile(path,b);
  const first=await submit(),repeat=await submit();
  assert.equal(first.sent,b.length);assert.equal(first.inputSha256,createHash('sha256').update(b).digest('hex'));
  assert.equal(repeat.sent,0);
  b[b.length-1]^=1;await writeFile(path,b);
  const edit=await submit();
  assert.equal(edit.sent,18);assert.notEqual(edit.inputSha256,first.inputSha256);
  await symlink(path,join(root,'link.mp4'));
  for(const path of ['link.mp4','.env','../clip.mp4'])await assert.rejects(service.submit('s',root,{task:'verify',path}));
  await server.close();let calls=0;
  const result=await service.route('s',root,{task:'blender'},undefined,async()=>({calls:++calls}));
  assert.equal(result.calls,1);assert.equal(result.fallback,'local');
  const abort=new AbortController();abort.abort();
  await assert.rejects(service.route('s',root,{task:'blender'},abort.signal,async()=>({calls:++calls})));
  assert.equal(calls,1);
  t.diagnostic(JSON.stringify({firstBytes:first.sent,repeatedBytes:repeat.sent,changedBytes:edit.sent}));
});
test('CAS validates whole image and never publishes partially verified data',async t=>{
  const dir=await temp(t),path=join(dir,'img'),cas=new Cas(join(dir,'objects'));
  await writeFile(path,randomBytes(12999));
  const m=await indexFile(path,cas);
  await assert.rejects(cas.put(m.blocks[0],Buffer.of(1)));
  await assert.rejects(cas.materialize({...m,sha256:'0'.repeat(64)},join(dir,'bad')));
  await assert.rejects(stat(join(dir,'bad')));
  await cas.materialize(m,join(dir,'copy'),true);
  assert.deepEqual(await readFile(path),await readFile(join(dir,'copy')));
});
test('paired Blender renders GLB and streams hash-verified PNG to a fresh phone directory',{timeout:150000},async t=>{
  const {server,service,root,rt}=await start(t);
  if(!server.catalog.tasks.includes('blender'))return t.skip('Blender not installed on this worker');
  await service.control({action:'pair',contact:JSON.stringify(server.peer)});
  await meshTask(rt,root,{shape:'sphere',path:'part.glb'},'build');
  const result=await service.submit('s',root,{task:'blender',path:'part.glb',frames:1,output:'renders'});
  const image=await readFile(join(root,'renders/0001.png'));
  assert.equal(result.first,createHash('sha256').update(image).digest('hex'));
  assert.equal(image.toString('ascii',1,4),'PNG');assert.equal(result.received,image.length);
  t.diagnostic(JSON.stringify({blender:server.catalog.versions.blender,renderMs:result.workerMs,receivedBytes:image.length}));
});
