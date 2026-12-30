import test from 'node:test';
import {currentIdentity} from '../dist/node-host/src/runtime-identity.js';
import assert from 'node:assert/strict';
import { appendFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';
import { Sessions } from '../dist/plugins/hoshino-unified/sessions.js';
import { prepareTask } from '../dist/plugins/hoshino-unified/task.js';
import { LeaseTable } from '../dist/plugins/hoshino-unified/core.js';
import { hostTurn } from '../dist/plugins/hoshino-unified/driver.js';
import { phoneImageInput } from '../dist/plugins/android-phone/index.js';
import { allowedForDriver } from '../dist/plugins/hoshino-unified/codex.js';
import { setup, call, ok } from './receipt-journal.mjs';

test('long phone handoff renews a live lease, never reacquires after release', async t => {
  t.mock.timers.enable({apis:['setInterval','Date']});
  const table=new LeaseTable(), stop=new AbortController();
  table.acquire('screen','s',90);
  await table.whileHeld('screen','s',90,stop.signal,()=>stop.abort(),async()=>{
    for(let i=0;i<7;i++)t.mock.timers.tick(30);
    assert.equal(table.acquire('screen','other',90).ok,false);
    table.releaseAll('s');
    t.mock.timers.tick(30);
    assert.equal(stop.signal.aborted,true);
    assert.deepEqual(table.list(),[]);
  });
});

test('same tap with independent IDs runs twice, retransmission only once',async t=>{
  const {sessions,owner}=setup(t);
  let sent=0;
  const tap=id=>sessions.execute(owner,call('phone_tap',id,{x:4,y:8}),async()=>ok({number:++sent}));
  const [a,b,c]=await Promise.all([tap('1'),tap('2'),tap('1')]);
  assert.equal(sent,2);
  assert.deepEqual(a,c);
  assert.notDeepEqual(a,b);
});

test('file proof must follow the unknown write, match its path and preserve other reminders',async t=>{
  const {sessions:s,owner:o}=setup(t);
  const read=(name,path)=>s.execute(o,call(name,'r',{path}),async()=>ok({ok:true}));
  const waitRead=Promise.withResolvers();
  const before=s.execute(o,call('read','early',{path:'a'}),()=>waitRead.promise);
  for(const path of ['a','b'])await assert.rejects(s.execute(o,call('write',path,{path}),async()=>{throw Error('lost')}));
  const [a,b]=s.pending('s');
  waitRead.resolve(ok({ok:true}));await before;
  assert.throws(()=>s.reconcile(o,a.id,0),/回读/);
  await read('ls','other');
  assert.throws(()=>s.reconcile(o,a.id,0),/回读/);
  await read('read','b');
  assert.throws(()=>s.reconcile(o,a.id,0),/回读/);
  s.reconcile(o,b.id,1);
  assert.ok(o.pendingCheck.includes(a.id));
  await read('read','./a');
  s.reconcile(o,a.id,0);
  assert.equal(o.pendingCheck,undefined);
});

test('B read-only introspection and explicit visual input are independent of local model',async()=>{
  for(const name of ['kernel_status','self_read','self_diff','self_inspect','self_config_read','self_doctor'])assert.ok(allowedForDriver(name));
  for(const name of ['kernel_switch','external_executor','self_reload'])assert.equal(allowedForDriver(name),false);
  const exec={agent:{id:'s',session:{requestHeader:()=>null},options:{}}};
  const ctx=driver=>({get:()=>({sessions:{current:()=>({driver})}})});
  assert.equal(await phoneImageInput(ctx('B'),exec),true);
  assert.equal(await phoneImageInput(ctx('A'),exec),false);
});

test('B accepts image-only follow-up, rebuilds changed scope with pending evidence and preserves journal',async t=>{
  const {sessions:s,owner:o}=setup(t);
  o.driver='B';o.user='start';
  const release=currentIdentity();
  const ctx={androidBridge:{release},agents:{get:()=>({model:{current:()=>null},session:{seq:0}})},get:()=>undefined,
    tools:{getAll:()=>[]}};
  const server={endpoint:'old',drive:async(input,opts)=>{
    assert.ok(opts.developerInstructions.includes(release.statement));
    opts.bind('id');return {message:JSON.stringify(input)};
  }};
  const cb={progress(){}};
  await hostTurn(ctx,s,o,server,cb);
  o.user='';
  const image={url:'data:image/png;base64,YQ=='};
  assert.deepEqual(JSON.parse(await hostTurn(ctx,s,o,server,{...cb,userImages:[image]})),[{type:'image',...image}]);
  await assert.rejects(s.execute(o,call('phone_tap','x',{target:'a'}),async()=>{throw Error('lost')}));
  const [pending]=s.pending('s');
  o.user='核实';
  server.endpoint='new';
  server.drive=async(input,opts)=>{
    assert.equal(opts.threadId,undefined);
    assert.ok(opts.developerInstructions.includes(release.statement));
    assert.ok(input[0].text.includes(pending.id));
    assert.match(input[0].text,/reconcile/);
    return {message:'read'};
  };
  await hostTurn(ctx,s,o,server,cb);
  assert.equal(s.pending('s')[0].id,pending.id);
});

test('explicit A selection while B is unavailable survives restored gate and restart',async t=>{
  const {home}=setup(t);
  let ready=true;
  const s=new Sessions(home,()=>ready);
  await s.select('s','B');
  ready=false;
  assert.equal(s.driver('s'),'A');
  assert.equal(s.selected('s'),'B');
  await s.select('s','A');
  ready=true;
  assert.equal(new Sessions(home,()=>true).driver('s'),'A');
});

test('Android scroll stop/detail revokes queued taps; normal list end does not',async t=>{
  for(const reason of ['user_takeover','display changed','stopped','content stopped moving']){
    const {sessions:s,owner:o}=setup(t);
    let sent=0;
    const normal=reason==='content stopped moving';
    const data={ok:true,stop:normal?'end':reason==='stopped'?'stopped':'scroll_failed',detail:reason};
    const results=await Promise.allSettled([
      s.execute(o,call('phone_collect','c'),async()=>ok(data)),
      s.execute(o,call('phone_tap','t'),async()=>{sent++;return ok({ok:true})})
    ]);
    assert.equal(sent,normal?1:0);
    assert.equal(results[1].status,normal?'fulfilled':'rejected');
    assert.equal(o.signal.aborted,!normal);
  }
});

test('old driver inherited offline is explicitly pinned to A across restart',async t=>{
  const {home}=setup(t);
  new Sessions(home,()=>true).setDefaultDriver('B');
  const offline=new Sessions(home);
  assert.equal(offline.driver('old'),'A');
  assert.equal(offline.selected('old'),'B');
  await offline.select('old','A');
  const back=new Sessions(home,()=>true);
  assert.equal(back.driver('old'),'A');
  assert.equal(back.driver('fresh'),'B');
});

test('single-use app evidence, wrong app, ambiguous targets and reminders surviving a later turn',async t=>{
  const {sessions:s,owner:o,home}=setup(t);
  for(const target of ['a','b'])await s.execute(o,call('phone_tap',target,{target}),async()=>ok({ok:false,app:'shop'}));
  const next=new Sessions(home);
  const owner=next.begin('s',2,new AbortController().signal);
  const [a,b]=next.pending('s');
  const observe=app=>next.execute(owner,call('phone_observe','r'),async()=>ok({app,screen:'state'}));
  await observe('other');
  assert.throws(()=>next.reconcile(owner,a.id,1),/回读/);
  await observe('shop');
  assert.throws(()=>next.reconcile(owner,a.id,1),/回读/);
  next.verifyNext(owner,b.id);
  await observe('shop');
  assert.throws(()=>next.reconcile(owner,a.id,1),/回读/);
  next.reconcile(owner,b.id,1);
  assert.throws(()=>next.reconcile(owner,a.id,1),/回读/);
  await observe('other');
  await next.execute(owner,call('phone_tap','new',{target:'c'}),async()=>ok({ok:true,app:'other'}));
  assert.ok(owner.pendingCheck.includes(a.id));
  await observe('shop');
  next.reconcile(owner,a.id,0);
  assert.equal(owner.pendingCheck,undefined);
});

test('shell targets, settings and unknown commands cannot be settled by unrelated files',async t=>{
  const {sessions:s,owner:o}=setup(t);
  const lose=(name,command)=>assert.rejects(s.execute(o,call(name,command,{command}),async()=>{throw Error('offline')}));
  await lose('bash','custom_program --sync');
  await lose('bash','echo hello > output.txt');
  await lose('system_shell','settings put global demo 1');
  const [unknown,file,setting]=s.pending('s');
  for(const name of ['ls','read']){
    await s.execute(o,call(name,'x',{file_path:'other'}),async()=>ok({ok:true}));
    for(const r of [unknown,file,setting])assert.throws(()=>s.reconcile(o,r.id,0),/回读/);
  }
  await s.execute(o,call('file_fingerprint','r',{file_path:'./output.txt'}),async()=>ok({sha256:'revision'}));
  s.reconcile(o,file.id,1);
  const get=(name,exitCode)=>s.execute(o,call('system_shell','get',{command:'settings get global '+name}),async()=>ok({exitCode,stdout:'1'}));
  await get('other',0);
  await get('demo',1);
  assert.throws(()=>s.reconcile(o,setting.id,1),/回读/);
  await get('demo',0);
  s.reconcile(o,setting.id,1);
  assert.deepEqual(s.pending('s').map(r=>r.id),[unknown.id]);
  assert.throws(()=>s.verifyNext(o,unknown.id),/资源/);
});

test('legacy journal rehydrates from matching historical call only',async t=>{
  const {sessions:s,owner:o,home}=setup(t);
  const args={file_path:'historical',before:'old',after:'new'};
  await s.execute(o,call('apply_patch','a',args),async()=>ok({ok:false}));
  const [old]=s.pending('s');
  appendFileSync(join(home,readdirSync(home)[0]),JSON.stringify({...old,resource:undefined})+'\n');
  const after=new Sessions(home), owner=after.begin('s',2,new AbortController().signal);
  const recover=a=>after.recover(owner,{seq:1,eventAt:()=>({type:'tool/call',data:{name:'apply_patch',arguments:JSON.stringify(a)}})});
  recover({...args,file_path:'wrong'});
  assert.equal(after.pending('s')[0].resource,undefined);
  recover(args);
  assert.equal(new Sessions(home).pending('s')[0].resource,old.resource);
  await after.execute(owner,call('read','r',{file_path:args.file_path}),async()=>ok({ok:true}));
  after.reconcile(owner,old.id,1);
});

test('late takeover receipt belongs only to its old owner; returned manual notes abort the queue',async t=>{
  const {sessions:s,owner:o}=setup(t);
  const late=Promise.withResolvers(), started=Promise.withResolvers();
  const old=s.execute(o,call('phone_collect','old'),()=>{started.resolve();return late.promise});
  await started.promise;
  const current=s.begin('s',2,new AbortController().signal);
  late.resolve(ok({ok:true,stop:'scroll_failed',detail:'user_takeover'}));
  await assert.rejects(old);
  assert.equal(current.signal.aborted,false);
  let sent=0;
  await Promise.allSettled([
    s.execute(current,call('phone_find','new'),async()=>ok({ok:true,user_takeover:'returned'})),
    s.execute(current,call('phone_tap','queued'),async()=>{sent++;return ok({})})
  ]);
  assert.equal(sent,0);
  assert.equal(current.signal.aborted,true);
});

test('hung screen callback no longer traps switching; another writer needs confirmed drain',async t=>{
  const {home}=setup(t);
  const {DispatchFence}=await import('../dist/plugins/hoshino-unified/dispatch.js');
  let ack=false;
  const s=new Sessions(home,()=>true,new DispatchFence(async(sid,id)=>{assert.equal(sid,'s');assert.equal(id,'flight');return ack},20));
  const o=s.begin('s',1,new AbortController().signal);
  const started=Promise.withResolvers(), late=Promise.withResolvers();
  const old=s.execute(o,call('phone_tap','old'),()=>{s.trackDispatch('s','flight');started.resolve();return late.promise});
  const rejected=assert.rejects(old,/已停止/);
  await started.promise;
  await s.select('s','B');
  await rejected;
  assert.equal(s.pending('s')[0].state,'unknown');
  const other=s.begin('other',1,new AbortController().signal);
  await s.execute(other,call('read','r',{file_path:'x'}),async()=>ok({}));
  await assert.rejects(s.execute(other,call('phone_tap','x'),async()=>assert.fail()),/确认停止/);
  ack=true;
  await s.execute(other,call('phone_tap','y'),async()=>ok({ok:true}));
  late.resolve(ok({ok:true}));await sleep(2);
  assert.equal(s.pending('s')[0].state,'unknown');
});

test('production phone_view envelope and a pending index rebuilt from long history',async t=>{
  const {sessions:s,owner:o,home}=setup(t);
  await s.execute(o,call('phone_tap','new',{target:'done'}),async()=>ok({ok:false,app:'shop'}));
  const [unknown]=s.pending('s');
  const file=join(home,readdirSync(home)[0]);
  appendFileSync(file,Array.from({length:5000},(_,i)=>JSON.stringify({...unknown,id:'done'+i,state:'confirmed'})).join('\n')+'\n');
  const again=new Sessions(home),owner=again.begin('s',2,new AbortController().signal);
  assert.deepEqual(again.pending('s').map(x=>x.id),[unknown.id]);
  const view=app=>again.execute(owner,call('phone_view','v'),async()=>({
    value:{text:JSON.stringify({ok:true,app})+'\ncurrent screen',image:'attachment'}
  }));
  await view('mail');
  assert.throws(()=>again.reconcile(owner,unknown.id,1),/回读/);
  await view('shop');
  again.reconcile(owner,unknown.id,1);
  assert.deepEqual(new Sessions(home).pending('s'),[]);
});

test('budget expiry stays authoritative across follow-up steps without erasing the unknown receipt',async t=>{
  const {sessions,owner}=setup(t);
  await sessions.execute(owner,call('bash','timeout',{command:'job'}),async()=>({isError:true}));
  const session={seq:0,eventAt(){}};
  owner.policyStep=2;
  const task=step=>prepareTask(sessions,owner,{agent:{session},step,messages:[]});
  assert.equal(task(3),'');
  assert.equal(task(4),'');
  assert.equal(sessions.pending('s').length,1);
  const later=sessions.begin('s',2,new AbortController().signal);
  const hint=prepareTask(sessions,later,{agent:{session},step:1,messages:[{source:{kind:'user'},content:[{type:'text',text:'继续'}]}]});
  assert.ok(hint.includes(sessions.pending('s')[0].id));
});
