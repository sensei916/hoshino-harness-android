import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {ContextPreferences} from '../dist/plugins/hoshino-context/preferences.js';
import {redact} from '../dist/plugins/hoshino-token-diet/rtk.js';
test('pinned user requirement survives a restart, old receipts can be omitted without modifying source history',async t=>{
  const dir=await mkdtemp(join(tmpdir(),'context-prefs-'));t.after(()=>rm(dir,{recursive:true,force:true}));
  const p=new ContextPreferences(dir,redact);
  await p.save('test',{pin:'输出必须使用中文',trim:true});
  await assert.rejects(p.save('test',{pin:'Bearer '+'Q'.repeat(30)}),/敏感/);
  const q=new ContextPreferences(dir,redact);
  const long='老日志'.repeat(2000);
  const msgs=[{role:'tool',content:[{type:'text',text:long}]},{role:'assistant',content:'ok'},
    {role:'user',content:'开始'},{role:'tool',content:long}];
  const r=q.project('test',msgs);
  assert.equal(msgs[0].content[0].text,long);
  assert.ok(r[0].content[0].text.length<100);
  assert.match(r[2].content,/输出必须使用中文/);assert.equal(r[3].content,long);
  assert.ok(q.status('test').omittedBytes>9000);
  assert.equal(q.status('other').pin,'');
  await q.forget('test');assert.deepEqual(q.project('test',msgs),msgs);
});
