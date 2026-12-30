import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,rm,writeFile,stat} from 'node:fs/promises';
import {Readable} from 'node:stream';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {brief,compress,recall} from '../dist/plugins/hoshino-token-diet/rtk.js';
import {delta,restore} from '../dist/plugins/hoshino-token-diet/delta.js';
const setup=async t=>{const dir=await mkdtemp(join(tmpdir(),'rtk-'));t.after(()=>rm(dir,{force:true,recursive:true}));return dir;};
test('pipe redacts secrets split between chunks, preserves a verifiable paged log',async t=>{
  const dir=await setup(t);
  const input=Readable.from(['Authorization: Bear','er DO_NOT_COPY\r\nX_API_KEY','="INTERNAL VALUE"\n','-----BEGIN PRIVATE KEY-----\nNEVER\n-----END PRIVATE KEY-----\n','中文'.repeat(820),'\nBUILD SUCCESSFUL\n']);
  const report=await compress(dir,input);
  assert.ok(report.text.split('\n').length<=3);
  assert.equal((await stat(join(dir,report.uri.split('/').pop()))).mode&0o777,0o600);
  let text='',offset=0;
  do{const row=await recall(dir,report.uri,offset,311);text+=row.text;offset=row.next;}while(offset!==null);
  assert.ok(text.includes('中文'.repeat(820)));assert.doesNotMatch(text,/DO_NOT_COPY|INTERNAL|NEVER/);
  await assert.rejects(recall(dir,'artifact://log/../s'));
  await writeFile(join(dir,report.uri.split('/').pop()),'tamper');await assert.rejects(recall(dir,report.uri),/校验/);
});
test('failure summary finds root cause, retains CLI exit code and success summary',async t=>{
  const dir=await setup(t),lines='progress 98%\n'.repeat(4200);
  const report=await brief(dir,lines+'e: Job.kt:8:7 Unresolved reference: Init\n'+lines+'BUILD FAILED',1);
  assert.match(report.text,/Job.kt:8:7/);assert.ok(report.text.split('\n').length<=25);
  const cli=fileURLToPath(new URL('../../tools/rtk-brief.mjs',import.meta.url));
  for(const code of [0,7]){
    const r=spawnSync(process.execPath,[cli,'--exit',String(code)],{input:lines,env:{HOSHINO_LOG_DIR:dir},encoding:'utf8'});
    assert.equal(r.status,code);assert.match(r.stdout,/artifact:\/\/log\/[a-f0-9]{64}/);
  }
});
test('structured deltas retain order, reject mismatched or damaged bases',()=>{
  const a=[{id:'1',text:'a'},{id:'2'}],b=[{id:'3'},{id:'1',text:'b'}];
  const d=delta(a,b);assert.deepEqual(restore(a,d),b);
  assert.throws(()=>restore([],d));assert.throws(()=>restore(a,{...d,put:[]}));
  assert.throws(()=>delta(a,a.concat(a)));
});
