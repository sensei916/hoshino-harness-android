import test from 'node:test';
import assert from 'node:assert/strict';
import {config} from '../dist/plugins/hoshino-codex-native/bootstrap.js';
import {readFile} from 'node:fs/promises';
test('no-approval config is deterministic, telemetry is off and unrelated modes are not escalated',async()=>{
  const opts={workspace:'/root/work"space',model:'example',port:8181};
  const text=config({...opts,policy:'none'});
  assert.match(text,/approval_policy = "never"/);
  assert.match(text,/sandbox_mode = "danger-full-access"/);
  assert.match(text,/check_for_update_on_startup = false/);
  for(const section of ['analytics','feedback'])assert.ok(text.includes('['+section+']\nenabled = false'));
  assert.match(text,/trust_level = "trusted"/);assert.match(text,/wire_api = "responses"/);
  for(const policy of ['read-only','manual']){
    const guarded=config({...opts,policy});
    assert.match(guarded,/sandbox_mode = "read-only"/);
    assert.match(guarded,/approval_policy = "on-request"/);
  }
  assert.throws(()=>config({...opts,model:'bad\nmodel'}));
  assert.match(await readFile(new URL('../../plugins/hoshino-m2/approval.ts',import.meta.url),'utf8'),/isNoApproval/);
});

test('夜间调度继承父会话权限，至多沿用同一授权级别',async()=>{
  const {tierGate}=await import('../dist/plugins/android-policy/tier.js');
  for(const tool of ['mission_plan','mission_start','mission_brief','mission_control']){
    assert.equal(tierGate('workspace-write',false,tool).kind,'continue');
    assert.equal(tierGate('read-only',false,tool).kind,/plan|brief/.test(tool)?'continue':'deny');
  }
});

test('多机协作不添加确认步骤，观察权限无法派发写入',async()=>{
  const {tierGate}=await import('../dist/plugins/android-policy/tier.js');
  for(const tool of ['hive_status','hive_split','hive_think','hive_handset','hive_dispatch']){
    assert.equal(tierGate('workspace-write',false,tool).kind,'continue');
    assert.equal(tierGate('read-only',false,tool).kind,tool==='hive_status'?'continue':'deny');
  }
});

test('本机调试与数据库工具继承当前权限，不为无审批模式额外弹窗',async()=>{
  const {tierGate}=await import('../dist/plugins/android-policy/tier.js');
  for(const tool of ['netlab_status','netlab_mock','netlab_listen','netlab_report','netlab_replay','netlab_close','db_schema','db_explain','db_migration']){
    assert.equal(tierGate('workspace-write',false,tool).kind,'continue');
    const decision=['netlab_status','netlab_report','db_schema','db_explain'].includes(tool)?'continue':'deny';
    assert.equal(tierGate('read-only',false,tool).kind,decision);
    assert.equal(tierGate('workspace-write',true,tool).kind,decision);
  }
});

test('宏与应用直达保持权限档及 no-approval，等待解锁时取消只落到对应的派发',async()=>{
  const {tierGate}=await import('../dist/plugins/android-policy/tier.js');
  const {modeAllows}=await import('../dist/plugins/hoshino-m2/tool-mask.js');
  const {withUnlockWait}=await import('../dist/plugins/android-phone/steps.js');
  for(const name of ['phone_intent_route','macro_studio','macro_trigger','hybrid_locate']){
    assert.equal(tierGate('read-only',false,name).kind,'deny');
    assert.equal(tierGate('workspace-write',false,name).kind,'continue');
    assert.ok(modeAllows({id:'legacy',tools:['read']},name));
    assert.equal(modeAllows({id:'chat',tools:[]},name),false);
  }
  const seen=[],controller=new AbortController();
  const call=withUnlockWait(async(_,v)=>{
    seen.push(v);
    if(v.action==='macro_run'){controller.abort();return {code:'waiting_unlock',retry:true};}
    return {ok:true};
  });
  await call('phone',{action:'macro_run',sessionId:'owner',lane:2,no_approval:true},controller.signal);
  assert.equal(seen.length,2);assert.equal(seen[1].action,'stop');
  assert.equal(seen[1].dispatch_id,seen[0].dispatch_id);
  assert.equal(seen[1].sessionId,'owner');assert.ok(seen[0].no_approval);
});

test('本机笔记读取与短引用为只读，改写与删除遵循会话权限',async()=>{
  const {tierGate}=await import('../dist/plugins/android-policy/tier.js');
  for(const n of ['ast_edit','local_memory_save','local_memory_forget','local_memory_search','tool_result_read']){
    assert.equal(tierGate('workspace-write',false,n).kind,'continue');
    const read=n==='tool_result_read'||n==='local_memory_search';
    assert.equal(tierGate('workspace-write',true,n).kind,read?'continue':'deny');
    assert.equal(tierGate('read-only',false,n).kind,read?'continue':'deny');
  }
});

test('作品检查和候选选择遵循当前权限。仅获取计划与回执可在只读会话执行',async()=>{
  const {tierGate}=await import('../dist/plugins/android-policy/tier.js');
  for(const n of ['craft_plan','craft_status','craft_audit','craft_refine','craft_tournament']){
    assert.equal(tierGate('workspace-write',false,n).kind,'continue');
    const read=n==='craft_plan'||n==='craft_status';
    assert.equal(tierGate('workspace-write',true,n).kind,read?'continue':'deny');
    assert.equal(tierGate('read-only',false,n).kind,read?'continue':'deny');
  }
});
