import test from 'node:test';
import assert from 'node:assert/strict';
import {QuotaRouter} from '../dist/plugins/hoshino-quota-router/index.js';
import {AccountPool} from '../dist/plugins/hoshino-quota-router/pool.js';
const rows=['a','b','foreign'].map(id=>({id,models:['m'],type:'openai-compatible',baseURL:id==='foreign'?'https://else.invalid':'https://example.invalid'}));
test('429 / 5h + 402 respect Retry-After and never move data to another origin',async()=>{
  let now=0;
  const p=new AccountPool(()=>now);
  assert.equal(p.report('a',429,new Headers({'retry-after':'18000'})),true);
  assert.deepEqual(p.candidates(rows,'a','m').map(x=>x.id),['b']);
  p.report('b',402);assert.equal(p.entry('b').state,'EXHAUSTED');
  assert.deepEqual(p.candidates(rows,'a','m'),[]);
  now+=18000001;assert.equal(p.entry('a').state,'HEALTHY');
  assert.equal(p.report('a',401),false);assert.equal(p.entry('a').state,'AUTH_BROKEN');
});
test('same-family switch happens before a frame, committed failure is never replayed',async()=>{
  const q=new QuotaRouter(), sent=[];
  await q.dispatch(rows,'a','m',async p=>({status:p.id==='b'?200:429,commit:async()=>sent.push(p.id)}),new AbortController().signal);
  assert.deepEqual(sent,['b']);
  await assert.rejects(new QuotaRouter().dispatch(rows,'a','m',async p=>({status:200,commit:async()=>{sent.push(p.id);throw Error('stream cut');}}),new AbortController().signal));
  assert.deepEqual(sent,['b','a']);
  let count=0;await Promise.all([1,2,3].map(()=>q.ledger.once('same',async()=>++count)));assert.equal(count,1);
  assert.equal(q.tier({failed:3}),'Pro');
  const memo=q.handoff({goal:'run',facts:['token=foo'],changed_files_sha:{'.env':'1'.repeat(64)},current_step:'x',next_action:'y'});
  assert.equal(Object.keys(memo).length,5);assert.doesNotMatch(JSON.stringify(memo),/foo|\.env/);
});
