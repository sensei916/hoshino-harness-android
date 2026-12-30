import test from 'node:test';
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {mkdir,writeFile,readFile} from 'node:fs/promises';
import {join} from 'node:path';
import {kernel,until} from '../fixtures/m45.mjs';

const names=b=>b.tools?.map(x=>x.function?.name)??[];
const user=b=>JSON.stringify(b.messages.filter(m=>m.role==='user'));
test('真实会话 → 分支调度 → 两个 DSH 子会话各写文件 → 双轮判定 → 快进合并（模型模拟）',{timeout:120000},async t=>{
  let started=false;
  const calls=[],goals=['分支A写入','分支B写入'];
  const k=await kernel(t,{toolFor:b=>{
    if(!started&&names(b).includes('hive_think')){
      started=true;
      return {name:'hive_think',args:{tests:['accept.test.mjs'],
        lanes:goals.map(goal=>({goal:goal+'，调用 write 写入 src/value',owned:['src'],core:'dsh'}))}};
    }
    const msg=user(b);
    if(started&&msg.includes('只读契约')){
      const i=goals.findIndex(s=>msg.includes(s));
      if(i>=0&&names(b).includes('write')&&!calls.includes(i)){
        calls.push(i);
        return {name:'write',args:{file_path:'src/value',content:i===1?'checked':'wrong'}};
      }
    }
  }});
  const cwd=k.workspace;
  const git=(...args)=>execFileSync('git',['-c','user.name=Fixture','-c','user.email=unit@localhost',...args],{
    cwd,encoding:'utf8',stdio:['ignore','pipe','pipe']}).trim();
  git('init','-q');
  await mkdir(join(cwd,'src'));await writeFile(join(cwd,'src/value'),'draft');
  await writeFile(join(cwd,'accept.test.mjs'),"import {test} from 'node:test';import {readFileSync as r} from 'node:fs';"+
    "test('final',()=>{if(r('src/value','utf8')!=='checked')throw Error('value');});");
  git('add','src','accept.test.mjs');git('commit','-qm','seed');
  const sid=await k.create();
  await k.ctl(sid,{op:'select',core:'dsh'});
  await k.prompt(sid,'请用同模竞赛 hive_think，比较两份候选。');
  const out=await until(()=>k.requests().flatMap(m=>m.messages??[]).find(x=>x.role==='tool'&&
    (x.name==='hive_think'||/selection|hive_think/.test(JSON.stringify(x.content)))),30000).catch(()=>undefined);
  const trace=k.requests().map(b=>[names(b).includes('hive_think'),names(b).includes('write'),b.messages.at(-1)?.role,
    goals.map(s=>user(b).includes(s)),b.messages.filter(x=>x.role==='tool').map(x=>x.name)]);
  console.log('会话分支实测',JSON.stringify({started,calls,trace:trace.slice(-8)}));
  if(out&&calls.length!==2)console.log('阶段',JSON.stringify(out.content).match(/stage[^a-z]+[a-z-]{2,18}|diagnostic[^a-z0-9]+[a-f0-9]{14}/g));
  assert.deepEqual(calls.sort(),[0,1]);
  assert.ok(out);assert.match(JSON.stringify(out.content),/selection/);
  assert.equal(git('show','HEAD:src/value'),'checked');assert.equal(await readFile(join(cwd,'src/value'),'utf8'),'checked');
  assert.equal(k.callbacks.includes('/approve'),false);
});

test('移动端控制接口以本机密钥仓启动、停止本机回环共享，不公开私有标识',{timeout:65000},async t=>{
  let identity;
  const k=await kernel(t,{callback:(url,args)=>{
    if(url==='/mesh-identity'){identity??=args.initial;return {identity};}return {};
  }});
  const q=(action,opts={})=>k.ctl('',{op:'hive',action,...opts});
  const first=await q('status');assert.equal(first.sharing,false);assert.ok(first.publicKey?.length===64);
  const next=await q('share',{primary:'a'.repeat(64),host:'127.0.0.1',port:0});
  assert.equal(next.sharing,true);assert.equal(next.contact.serverKey,first.publicKey);
  assert.equal(JSON.stringify(next).includes(identity),false);
  assert.equal((await q('stop')).sharing,false);
});

test('两套独立内核实连，聊天调用第 6 屏后备用内核走第 3 屏本地语义动作；安卓回执模拟',{timeout:115000},async t=>{
  const seen=[];
  function vault(){
    let identity;
    return (url,args)=>{
      if(url==='/mesh-identity'){identity??=args.initial;return {identity};}
      if(url==='/phone'){
        if(args.action==='steps'){
          seen.push({slot:args.lane,action:args.steps[0]?.action,mode:args.no_approval});
          return {ok:true,results:[{ok:true,met:true,index:0,step:'back'}],screen:'模拟屏幕内容不得跨机'};
        }
        return {ok:true};
      }
      return {};
    };
  }
  const cb=vault(),backup=await kernel(t,{callback:cb});
  let target;
  const primary=await kernel(t,{callback:vault(),toolFor:b=>{
    if(names(b).includes('hive_handset')&&!target){
      target=true;return {name:'hive_handset',args:{lane:6,intent:'返回',operation_id:'fixed-action-229'}};
    }
  }});
  const owner=await primary.ctl('',{op:'hive',action:'status'});
  const offered=await backup.ctl('',{op:'hive',action:'share',primary:owner.publicKey,host:'127.0.0.1',port:0});
  const state=await primary.ctl('',{op:'hive',action:'pair',contact:JSON.stringify(offered.contact)});
  assert.equal(state.devices[0].firstLane,4);
  const sid=await primary.create();
  await primary.ctl(sid,{op:'select',core:'dsh'});
  await primary.prompt(sid,'通过多机协作 hive_handset，在第六屏返回。');
  const reply=await until(()=>primary.requests().flatMap(b=>b.messages).find(m=>m.role==='tool'),20000).catch(()=>undefined);
  console.log('两端联调',JSON.stringify({target,seen,called:backup.callbacks.includes('/phone'),
    approved:backup.callbacks.includes('/approve'),receipt:JSON.stringify(reply??{}).includes('receipt')}));
  assert.deepEqual(seen,[{slot:3,action:'back',mode:true}]);assert.ok(reply);
  const body=JSON.stringify(reply.content);
  assert.match(body,/receipt/);assert.doesNotMatch(body,/模拟屏幕内容不得跨机/);
  assert.equal(backup.callbacks.includes('/approve'),false);assert.equal(primary.callbacks.includes('/approve'),false);
  assert.equal((await backup.ctl('',{op:'hive',action:'stop'})).sharing,false);
});
