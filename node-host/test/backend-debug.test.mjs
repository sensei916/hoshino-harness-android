import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,writeFile,rm} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {Backend} from '../dist/plugins/hoshino-backend-debug/runner.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {redact} from '../dist/plugins/hoshino-token-diet/rtk.js';
const entry=`
import {createServer} from 'node:http';
import {spawn} from 'node:child_process';
const worker=spawn(process.execPath,['-e','setInterval(()=>{},2000)'],{stdio:'ignore'});
worker.once('exit',()=>process.exit());
process.on('SIGTERM',()=>worker.kill());
const server=createServer((req,res)=>{
  const u=new URL(req.url,'http://localhost');
  const n=Number(u.searchParams.get('value'));
  const valid=n>=0&&n<=8;
  res.writeHead(valid?200:422,{'Content-Type':'application/json'});
  res.end(JSON.stringify(valid?{total:n*2}:{error:'range'}));
});
server.listen(Number(process.env.PORT),process.env.HOST,()=>console.log('ready; password=fixture-hidden'));
`;
const ok=JSON.stringify({type:'object',required:['total'],properties:{total:{type:'integer',minimum:0,maximum:16}}});
const cases=[
  {kind:'normal',path:'/double?value=3',status:200,schema:ok},
  {kind:'invalid',path:'/double?value=12',status:422,schema:'{"type":"object","required":["error"],"properties":{"error":{"const":"range"}}}'},
  {kind:'boundary',path:'/double?value=8',status:200,schema:'{"type":"object","required":["total"],"properties":{"total":{"const":16}}}'}
];
async function setup(t){
  const root=await mkdtemp(join(tmpdir(),'dev-server-'));
  const svc=new Backend(new StudioRuntime(),redact);
  t.after(async()=>{await svc.dispose();await rm(root,{recursive:true,force:true});});
  await writeFile(join(root,'first.mjs'),entry);
  return {svc,root};
}
test('isolated app lifecycle, JSON status contracts, bounded seeded runs and complete process-tree cleanup',{timeout:50000},async t=>{
  const {svc,root}=await setup(t);
  const r=await svc.launch(root,'a',{entry:'first.mjs'});
  const {id}=r;
  assert.ok(r.pgid>1&&r.port>0&&r.health.pass);
  assert.throws(()=>svc.logs('b',id));
  for(const item of cases){
    const result=await svc.probe('a',id,item);assert.ok(result.pass&&result.valid);
  }
  assert.ok(!(await svc.probe('a',id,{...cases[2],schema:'{"const":true}'})).pass);
  for(const path of ['//localhost:1','https://example.invalid','/\\\\bad']){
    await assert.rejects(svc.probe('a',id,{path}));
  }
  const tail=svc.logs('a',id);
  assert.ok(tail.text.includes('ready')&&!tail.text.includes('fixture-hidden'));
  assert.equal(svc.logs('a',id,tail.cursor).text,'');
  const bench=await svc.bench('a',id,cases,[23,51,87],18,2);
  assert.ok(bench.pass);
  for(const row of bench.results){
    assert.deepEqual(row.caseCounts,[6,6,6]);
    assert.deepEqual(row.statuses,{200:12,422:6});
  }
  const done=await svc.stop('a',id);
  console.log(JSON.stringify({coldStartMs:r.coldStartMs,serviceBench:bench,cleanup:done}));
  assert.ok(done.groupGone&&done.portFree);
  assert.throws(()=>svc.logs('a',id));
});
test('a rejected or cancelled launch leaves no live service',async t=>{
  const {svc,root}=await setup(t);
  await assert.rejects(svc.launch(root,'other',{entry:'../other.mjs'}));
  await assert.rejects(svc.launch(root,'other',{entry:'first.mjs',health:'/double?value=9',timeoutMs:800}));
  assert.deepEqual(await svc.dispose(),[]);
});
