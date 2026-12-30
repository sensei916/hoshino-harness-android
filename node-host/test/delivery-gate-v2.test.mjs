import test from 'node:test';
import assert from 'node:assert/strict';
import {join} from 'node:path';
import {mkdtemp,rm,writeFile} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {matrix,DeliveryLedger,domainsFor,rootCause} from '../dist/plugins/hoshino-delivery-gate/engine.js';
import {StudioReceipts} from '../dist/plugins/hoshino-delivery-gate/receipts.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {scriptCheck} from '../dist/plugins/hoshino-delivery-gate/script.js';
import {meshTask} from '../dist/plugins/hoshino-studio-3d/mesh-qa.js';
import {QuotaRouter} from '../dist/plugins/hoshino-quota-router/index.js';
import {verify} from '../dist/plugins/hoshino-browser-cdp/verify.js';
import {BrowserPool} from '../dist/plugins/hoshino-browser-cdp/pool.js';
import {project,tap} from '../bench/browser-fixture.mjs';
const rt=new StudioRuntime();
async function workspace(t){
  const root=await mkdtemp(join(tmpdir(),'m4-gate-'));
  t.after(()=>rm(root,{recursive:true,force:true}));
  return root;
}
test('8 domains reject assertions without observations, scope receipts to turn and detect repeated diagnoses',()=>{
  const l=new DeliveryLedger();
  assert.equal(Object.keys(matrix).length,8);
  assert.equal(new Set(Object.values(matrix).flat()).size,37);
  assert.deepEqual(domainsFor('生成三维模型和一段视频',[]),['3d','media']);
  assert.ok(domainsFor('完成跨 App 任务',[]).includes('cross_app'));
  for(const [domain,checks] of Object.entries(matrix)){
    const t=l.begin(domain,2,'/test','/test/sample');
    assert.equal(l.record({...t},checks[0],true,'model says passed'),false);
    assert.equal(l.decide(domain,2,[domain]).state,'REPAIR');
    const r=l.decide(domain,2,[domain]);
    assert.equal(r.tier,'Pro');assert.ok(r.changeStrategy);
    assert.equal(r.issues.length,checks.length);
  }
  assert.equal(rootCause(['X 21 ms']),rootCause(['X 5.7ms']));
  const pool=new QuotaRouter();
  pool.escalate('a');
  assert.equal(pool.resolveTier('b','base',['base','model-pro']),'base');
  assert.equal(pool.resolveTier('a','base',['base','model-pro']),'model-pro');
  assert.equal(pool.resolveTier('a','base',['base','model-pro']),'base');
});
test('script repeat compares output and actual filesystem, without writing into the source project',async t=>{
  const root=await workspace(t);
  const run=async source=>{
    await writeFile(join(root,'check.mjs'),source);
    return scriptCheck(rt,root,'check.mjs',AbortSignal.timeout(15000),'s');
  };
  const good=await run("import {writeFileSync} from 'node:fs';writeFileSync('note','once');");
  const bad=await run("import {appendFileSync} from 'node:fs';appendFileSync('note','again');");
  assert.ok(good.idempotent&&!bad.idempotent);
  await assert.rejects(rt.file(root,'note'));
});
test('a real mesh turntable seals current file hash, edits without tool events still invalidate evidence',async t=>{
  const root=await workspace(t),l=new DeliveryLedger(),sink=new StudioReceipts(l);
  const a={path:'shape.glb',shape:'box',plate:'four.jpg'};
  const ticket=l.begin('3d',2,root);
  await sink.accept(rt,ticket,'model3d_build',a,await meshTask(rt,root,a,'build'));
  assert.equal(l.decide('3d',2,['3d']).state,'PASS');
  await writeFile(join(root,a.path),'replaced');
  await sink.checkFiles(rt,ticket);
  assert.equal(l.decide('3d',2,['3d']).state,'REPAIR');
});
test('real visual proof needs the correct local file and all three animated touch views',async t=>{
  const root=await workspace(t),l=new DeliveryLedger(),sink=new StudioReceipts(l),pool=new BrowserPool(rt);
  t.after(()=>pool.dispose());
  const path='index.html',p=join(root,path);
  await writeFile(p,project);
  const ticket=l.begin('web',4,root,p);l.expected('web',4,p);
  const result=await verify(pool,rt,root,'web',{html:project,out:'frames',actions:[tap],expect:'完成 1'});
  await sink.accept(rt,ticket,'browser_verify',{path},{...result,entrySha256:await rt.hash(p)});
  assert.equal(l.decide('web',4,['web']).issues.length,2);
  const snapshot=l.snapshot('web',4);
  assert.ok(snapshot.proof.anim_multiframe.ok&&snapshot.proof.interaction_live.ok);
  l.expected('web',4,join(root,'other.html'));
  assert.equal(l.snapshot('web',4).proof.viewport_844,undefined);
});

test('a host-observed P1 from a review can reopen a complete matrix, not survive an edit',()=>{
  const l=new DeliveryLedger(),t=l.begin('code',8,'/fixture');
  for(const key of matrix.script)assert.ok(l.record(t,key,true,'tested'));
  assert.equal(l.decide('code',8,['script']).state,'PASS');
  assert.ok(l.record(t,'codex_review',false,'[P1] bounded retries missing'));
  const d=l.decide('code',8,['script']);
  assert.equal(d.state,'REPAIR');assert.match(d.issues[0],/P1/);
  l.dirty();assert.equal(l.snapshot('code',8).proof.codex_review,undefined);
});
