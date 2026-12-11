import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { openSquadPolicy } from '../dist/plugins/hoshino-squad/index.js';

const one='a4004212-f92a-4e85-823d-cf7c342ee962';
const two='e54a8313-724c-4fa0-97f0-5db339c78a72';
test('member locks are one-way, survive app recovery, and do not change ordinary sessions',async()=>{
 const dir=await mkdtemp(join(tmpdir(),'hh-member-lock-')); const f=join(dir,'sessions.json');
 try {
   const p=await openSquadPolicy(f);
   assert.equal(p.locked(one),false);
   await Promise.all([p.lock(one),p.lock(two),p.lock(one)]);
   assert.deepEqual(JSON.parse(await readFile(f,'utf8')),[one,two]);
   const restored=await openSquadPolicy(f);
   assert.equal(restored.locked(one),true);
   assert.equal(restored.locked(two),true);
   assert.equal(restored.locked(undefined),false);
   assert.equal(restored.locked('ordinary'),false);
   await assert.rejects(restored.lock('../other'),/policy/);
 } finally { await rm(dir,{recursive:true,force:true}); }
});
test('corrupt member registry cannot silently reopen privileged tool access',async()=>{
 const dir=await mkdtemp(join(tmpdir(),'hh-member-corrupt-')); const f=join(dir,'sessions.json');
 try {
   await writeFile(f,'not JSON');
   const p=await openSquadPolicy(f);
   assert.equal(p.locked(one),true);
   await assert.rejects(p.lock(one),/policy/);
   assert.equal(await readFile(f,'utf8'),'not JSON');
 } finally { await rm(dir,{recursive:true,force:true}); }
});

test('A member and inherited child are denied before any tool body runs',async()=>{
 const {apply}=await import('../dist/plugins/hoshino-squad/index.js');
 const dir=await mkdtemp(join(tmpdir(),'hh-member-tool-deny-'));
 let handler, policy;
 const ctx={
   androidBridge:{bootstrap:{selfHome:dir}},
   agents:{get:()=>undefined},
   provide(name,value){ if(name==='hoshinoSquadPolicy')policy=value; },
   hoshinoUnified:{tap(_ctx,seam,fn){assert.equal(seam,'tools/pre-execute');handler=fn;}},
 };
 try{
   await apply(ctx);
   await policy.lock(one);
   let toolCalls=0;
   const next=async()=>{toolCalls++;return {kind:'continue'};};
   assert.equal((await handler({agent:{id:one,session:{header:{}}}},next)).kind,'deny');
   assert.equal((await handler({agent:{id:two,session:{header:{parentSession:one}}}},next)).kind,'deny');
   assert.equal(toolCalls,0);
   assert.equal((await handler({agent:{id:two,session:{header:{}}}},next)).kind,'continue');
   assert.equal(toolCalls,1);
 } finally {await rm(dir,{recursive:true,force:true})}
});
