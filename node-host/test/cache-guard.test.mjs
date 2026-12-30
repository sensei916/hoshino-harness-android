import {test} from 'node:test';
import assert from 'node:assert/strict';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {mkdtemp,readFile,rm} from 'node:fs/promises';
import {CacheGuard,AuditOnly} from '../dist/plugins/hoshino-context/cache-guard.js';
import {slices} from '../dist/plugins/hoshino-context/lens.js';
test('prefix lock detects even byte-order changes and invalidates only the affected key',()=>{
  const g=new CacheGuard(),a=g.observe('a','m','hi',[{x:1,y:2}]);
  assert.equal(g.observe('a','m','hi',[{x:1,y:2}]).key,a.key);
  assert.notEqual(g.observe('b','m','hi',[{x:1,y:2}]).key,a.key);
  const changed=g.observe('a','m','hi',[{y:2,x:1}]);
  assert.equal(changed.reason,'tools');assert.notEqual(a.key,changed.key);
  assert.equal(g.observe('a','m','hi ',[]).reason,'system');assert.equal(g.status('a').breaks,2);
  const buckets=slices({messages:[{role:'user',content:'启用'}]});assert.equal(buckets.user,8);
});
test('taint audit stores counts and irreversible IDs only',async t=>{
  const dir=await mkdtemp(join(tmpdir(),'audit-'));t.after(()=>rm(dir,{recursive:true,force:true}));
  const audit=new AuditOnly(dir);
  await audit.record('sample-session','fixture-name',7);
  const text=await readFile(join(dir,'untrusted.jsonl'),'utf8');
  assert.doesNotMatch(text,/sample-session|fixture-name/);
  assert.equal(JSON.parse(text).action,'audit-only');
});
