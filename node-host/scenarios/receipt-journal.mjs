import test from 'node:test';
import assert from 'node:assert/strict';
import { appendFileSync, mkdtempSync, readdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';
import { Sessions } from '../dist/plugins/hoshino-unified/sessions.js';
import { VIRTUAL_SCREEN_TOOL, OpLedger } from '../dist/plugins/hoshino-unified/core.js';
import { prepareTask, foldTask, repeatRequest } from '../dist/plugins/hoshino-unified/task.js';
import { repeatMoving } from '../dist/plugins/android-phone/steps.js';

export const ok = value => ({value:JSON.stringify(value),isError:false});
export function setup(t) {
  const home=mkdtempSync(join(tmpdir(),'kernel292-'));
  t.after(()=>rmSync(home,{recursive:true,force:true}));
  const sessions=new Sessions(home);
  const owner=sessions.begin('s',1,new AbortController().signal);
  return {sessions,owner,home};
}
export const call=(name,callId,args={})=>({name,callId,arguments:args,signal:new AbortController().signal});

test('session defaults, explicit rollback and no capability laundering',async t=>{
  const {sessions,home,owner}=setup(t);
  assert.equal(owner.driver,'A');
  await assert.rejects(sessions.select('s','B'),/未/);
  assert.equal(owner.signal.aborted,false);
  await sessions.select('s','291');
  assert.ok(owner.signal.aborted);
  assert.equal(new Sessions(home).driver('s'),'291');
  assert.equal(sessions.driver('other'),'A');
  const ledger=new OpLedger();
  for(const sessionId of ['one','two'])await ledger.complete({key:'send',sessionId,tool:'phone_tap',receipt:sessionId});
  assert.equal(ledger.find('phone_tap','send','one').receipt,'one');
});
test('merged concurrent intent, argument collision, fresh intent and cross-session isolation',async t=>{
  const {sessions:s,owner:o}=setup(t);
  let count=0;
  const body=async()=>{count++;await sleep(10);return ok({completed:true})};
  const request=(owner,id,x=2)=>s.execute(owner,call('phone_tap',id,{x,y:2}),body);
  const [a,b]=await Promise.all([request(o,'1'),request(o,'1')]);
  assert.deepEqual(a,b);
  assert.equal(count,1);
  await assert.rejects(request(o,'1',3),/参数/);
  await request(s.begin('another',1,new AbortController().signal),'1');
  await request(s.begin('s',2,new AbortController().signal),'2');
  assert.equal(count,3);
});
test('one screen writer, revoke before dispatch, old turn and stale callback fenced',async t=>{
  const {sessions:s,owner:o}=setup(t);
  let started=0,active=0,peak=0;
  for(const name of ['collect','find','handoff','finish','launch_app','press_key','do_steps'])
    assert.ok(VIRTUAL_SCREEN_TOOL.test('phone_'+name));
  const body=async()=>{started++;peak=Math.max(peak,++active);await sleep(20);active--;return ok({completed:true})};
  const p=Promise.allSettled(['collect','tap','find'].map(n=>s.execute(o,call('phone_'+n,n),body)));
  await sleep(5);
  s.revoke('s');
  const current=s.begin('s',2,new AbortController().signal);
  await p;
  assert.equal(peak,1);
  assert.equal(started,1);
  await assert.rejects(s.execute(o,call('phone_tap','late'),body));
  assert.equal(current.signal.aborted,false);
  await Promise.all(['query','extract'].map(n=>s.execute(current,call('phone_'+n,n),body)));
  assert.equal(peak,2);
});
test('third action lost, restart blocks whole batch and uncertain suffix until readback',async t=>{
  const {sessions:s,owner:o,home}=setup(t);
  const steps=[1,2,3,4].map(i=>({action:'tap',target:String(i)}));
  const batch=id=>call('phone_do_steps',id,{steps});
  const body=async()=>ok({app:'demo',completed:false,results:[{ok:true},{ok:true},{ok:false}],stopped_at:2});
  await s.execute(o,batch('batch'),body);
  const after=new Sessions(home);
  const next=after.begin('s',2,new AbortController().signal);
  const [unknown]=after.pending('s');
  assert.equal(unknown.prefix,2);
  await assert.rejects(after.execute(next,batch('other'),body),/核实/);
  await assert.rejects(after.execute(next,call('phone_do_steps','suffix',{steps:steps.slice(2)}),body),/核实/);
  assert.throws(()=>after.reconcile(next,unknown.id,3),/回读/);
  await after.execute(next,call('phone_observe','proof'),async()=>ok({observation_id:'fresh',app:'demo',screen:'confirmed'}));
  after.reconcile(next,unknown.id,3);
  await after.execute(next,call('phone_do_steps','last',{steps:steps.slice(3)}),async()=>ok({completed:true}));
  assert.deepEqual(after.pending('s'),[]);
});
test('crash after dispatch and before receipt leaves unknown, no silent retry',async t=>{
  const {sessions:s,owner:o,home}=setup(t);
  await assert.rejects(s.execute(o,call('phone_tap','c',{target:'send'}),async()=>{
    const restarted=new Sessions(home);
    assert.equal(restarted.pending('s').length,1);
    throw Error('offline');
  }),/offline/);
  await assert.rejects(s.execute(o,call('phone_tap','retry',{target:'send'}),async()=>assert.fail()),/核实/);
});

test('torn commit on restart retains intent and later journal entries remain readable',async t=>{
  const {sessions:s,owner:o,home}=setup(t);
  await s.execute(o,call('phone_tap','c',{target:'send'}),async()=>ok({ok:false}));
  appendFileSync(join(home,readdirSync(home)[0]),'{"state":"confirmed"');
  const fresh=new Sessions(home);
  assert.equal(fresh.pending('s').length,1);
  await fresh.select('s','291');
  const reopened=new Sessions(home);
  assert.equal(reopened.driver('s'),'291');
  assert.equal(reopened.pending('s').length,1);
});

test('latest correction wins after two steers, compaction, model change and session reconstruction',t=>{
  const {sessions,owner}=setup(t);
  const user=text=>({source:{kind:'user'},content:[{type:'text',text}]});
  const log=[];
  const append=(type,data)=>log.push({type,data,seq:log.length});
  const session={get seq(){return log.length},eventAt:i=>log[i]};
  const p={agent:{session},step:1,messages:[user('你好')],modelSelection:{model:'m1'}};
  assert.equal(prepareTask(sessions,owner,p),'');
  append('turn/start',{turn:1});
  p.messages=[user('查找报价然后发给甲')];prepareTask(sessions,owner,p);
  append('user/message',p.messages[0]);
  append('tool/call',{name:'phone_observe'});
  append('tool/result',{message:{content:[{type:'text',text:'found invoice'}]}});
  for(const correction of ['改给乙','最终改给丙']){
    p.step++;p.messages=[user(correction)];
    assert.match(prepareTask(sessions,owner,p),/最新修正/);
    append('user/message',p.messages[0]);
  }
  append('compaction/summary',{});
  p.messages=[];p.modelSelection.model='m2';
  const restored=prepareTask(sessions,owner,p);
  assert.match(restored,/最终改给丙/);assert.match(restored,/found invoice/);
  assert.doesNotMatch(restored,/改给乙/);
  const fresh=foldTask({...session});
  assert.equal(fresh.correction,'最终改给丙');
  assert.deepEqual(fresh.plan,[]);
  assert.equal(fresh.evidence.length,1);
  assert.equal(prepareTask(sessions,owner,p),'');
});
test('an input receipt without visible effect is unknown, not completion',async t=>{
  const {sessions,owner}=setup(t);
  await sessions.execute(owner,call('phone_tap','no-effect',{target:'submit'}),async()=>ok({
    app:'demo',completed:true,effect:'no_effect',results:[{ok:true,detail:'gesture received; no visible change'}]}));
  assert.equal(sessions.pending('s')[0].prefix,0);
  assert.match(owner.pendingCheck,/回读/);
  await sessions.execute(owner,call('phone_view','delayed'),async()=>ok({app:'demo',screen:'confirmed'}));
  sessions.reconcile(owner,sessions.pending('s')[0].id,1);
  assert.equal(owner.pendingCheck,undefined);
});
test('takeover and display change invalidate queued input even if the Android response arrives late',async t=>{
  for(const reason of ['user_takeover','display changed']){
    const {sessions,owner}=setup(t);
    let sent=0;
    const results=await Promise.allSettled(['find','tap'].map(n=>sessions.execute(owner,call('phone_'+n,n),
      async()=>{sent++;return ok({completed:false,reason});})));
    assert.equal(sent,1);
    assert.ok(results.every(r=>r.status==='rejected'));
    assert.equal(owner.signal.aborted,true);
  }
});
test('explicit moving repeat uses 11 local batches for 210 actions, ordinary taps never imply repeat',async()=>{
  const text='连续点击移动按钮“领取”210次';
  assert.ok(repeatRequest(text));assert.ok(!repeatRequest('点一下领取'));assert.ok(!repeatRequest('不要'+text));
  const checkpoint=[],sizes=[];
  const call=async(_,body)=>{
    assert.equal(body.no_approval,true);assert.equal(body.moving_app,'demo');
    assert.equal(body.moving_previous,sizes.length?String(sizes.length):undefined);
    sizes.push(body.steps.length);
    return {completed:true,results:body.steps.map((_,index)=>({ok:true,index})),moving_last:String(sizes.length)};
  };
  const run=user=>repeatMoving(call,()=>assert.fail(),'s',{app:'demo',target:'领取',count:210},user,
    new AbortController().signal,true,n=>checkpoint.push(n));
  await assert.rejects(run('连续点击移动按钮“领取”10次'));
  assert.equal((await run(text)).local_prefix,210);
  assert.deepEqual(sizes,[...Array(10).fill(20),10]);
  assert.deepEqual(checkpoint,Array.from({length:10},(_,i)=>(i+1)*20));
});
test('popup stops local continuation and keeps the successful prefix',async()=>{
  let batches=0;
  const result=await repeatMoving(async()=>{batches++;return {
    completed:false,reason:'chooser',results:[{ok:true},{ok:true},{ok:false}]};},
    ()=>assert.fail(),'s',{app:'demo',target:'移动',count:55},'重复点击移动55次',new AbortController().signal,true,()=>{});
  assert.equal(batches,1);assert.equal(result.local_prefix,2);assert.equal(result.completed,false);
});
test('moving tap with a receipt but no effect never advances the verified prefix',async()=>{
  const result=await repeatMoving(async()=>({completed:true,effect:'no_effect',moving_last:'x',
    results:[{ok:true},{ok:true}]}),()=>assert.fail(),'s',{app:'demo',target:'移动',count:2},
    '重复点击移动2次',new AbortController().signal,true,()=>assert.fail());
  assert.equal(result.local_prefix,1);
  assert.equal(result.completed,false);
});
test('switch drains writes, old coordinates invalid, new observation restores free coordinates',async t=>{
  const {home}=setup(t);
  const s=new Sessions(home,()=>true);
  const owner=s.begin('a',1,new AbortController().signal);
  let count=0;
  const body=async()=>{await sleep(15);count++;return ok({completed:true});};
  const old=s.execute(owner,call('phone_tap','x',{x:2,y:3}),body).catch(()=>{});
  await sleep(3);
  await s.select('a','B');
  assert.equal(count,1);await old;
  const next=s.begin('a',2,new AbortController().signal);
  assert.equal(next.driver,'B');
  await assert.rejects(s.execute(next,call('phone_tap','y',{x:9,y:7}),body),/观察/);
  await s.execute(next,call('phone_observe','z'),async()=>ok({observation_id:'new'}));
  await s.execute(next,call('phone_tap','yy',{x:9,y:7}),body);
  assert.equal(count,2);
});
test('default driver persists B when verified and falls back safely to A if unavailable',async t=>{
  const {home}=setup(t);
  let ready=false;
  const s=new Sessions(home,()=>ready);
  assert.equal(s.defaultDriver(),'A');
  assert.throws(()=>s.setDefaultDriver('B'),/未/);
  ready=true;
  s.setDefaultDriver('B');
  assert.equal(s.defaultDriver(),'B');
  assert.equal(s.begin('brand-new',1,new AbortController().signal).driver,'B');
  const reloaded=new Sessions(home,()=>true);
  assert.equal(reloaded.defaultDriver(),'B');
  assert.equal(reloaded.driver('fresh-after-restart'),'B');
  const degraded=new Sessions(home,()=>false);
  assert.equal(degraded.defaultDriver(),'A');
  assert.equal(degraded.driver('fresh-after-restart'),'A');
});

test('long B instructions retain the opening constraint and failed long receipts never become evidence', t => {
  const {sessions,owner}=setup(t);
  owner.driver='B';
  const input='保留首段。'+'说明'.repeat(800)+'末段';
  const user={source:{kind:'user'},content:[{type:'text',text:input},{type:'reasoning',text:'private'}]};
  const log=[{type:'turn/start',data:{turn:1}},{type:'user/message',data:user}];
  const session={get seq(){return log.length},eventAt:i=>log[i]};
  prepareTask(sessions,owner,{agent:{session},step:1,messages:[user]});
  assert.equal(owner.user,input);
  log.push({type:'tool/result',data:{message:{content:[{type:'text',text:'{"completed": false}\n'+'x'.repeat(1200)}]}}});
  assert.equal(foldTask(session).goal,input);
  assert.deepEqual(foldTask(session).evidence,[]);
  assert.match(foldTask(session).next,/未完成/);
});
