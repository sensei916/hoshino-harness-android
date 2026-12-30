import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,mkdir,writeFile,readFile,rm,stat} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {execFileSync} from 'node:child_process';
import {createHash,randomUUID} from 'node:crypto';
import {setTimeout as delay} from 'node:timers/promises';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {WorktreeSwarm} from '../dist/plugins/hoshino-unified/swarm.js';
import {Worktrees} from '../dist/plugins/hoshino-unified/worktree.js';
import {startWorker} from '../dist/plugins/hoshino-mesh/worker.js';
import {peer,dial,newIdentity} from '../dist/plugins/hoshino-mesh/transport.js';
import {announcement,readOffer,discover} from '../dist/plugins/hoshino-mesh/mdns.js';
import {PeerHub} from '../dist/plugins/hoshino-mesh/peers.js';
import {request,onceOnly} from '../dist/plugins/hoshino-mesh/writer.js';
import {Coordinator} from '../dist/plugins/hoshino-hive-mesh/coordinator.js';
import {judgeCandidate} from '../dist/plugins/hoshino-delivery-gate/candidates.js';

const ip='127.0.0.1',deadline=()=>AbortSignal.timeout(90000),hash=v=>createHash('sha256').update(v).digest('hex');
async function setup(t){
  const tmp=await mkdtemp(join(tmpdir(),'hh-p2p-'));t.after(()=>rm(tmp,{recursive:true,force:true}));
  const key=newIdentity(),pub=key.publicKey.toString('hex'),rt=new StudioRuntime();
  const wt=new Worktrees(join(tmp,'trees'),join(tmp,'list.json')),swarm=new WorktreeSwarm(wt,rt);
  const ctx={hoshinoSwarm:swarm,studioRuntime:rt};
  const hub=new PeerHub(ctx,join(tmp,'main'),async()=>key,async()=>{throw Error('NO_DEVICE');});
  t.after(()=>hub.close());
  const servers=[];
  async function start(features={},operator={}){
    const dir=join(tmp,'worker'+servers.length);
    const server=await startWorker(dir,ip,0,[pub],operator,features);
    servers.push(server);t.after(()=>server.close());
    return server;
  }
  async function pair(server){
    const state=await hub.control('fixture',{action:'pair',contact:JSON.stringify(server.peer)});
    return state.devices.at(-1);
  }
  return {tmp,key,pub,rt,wt,swarm,ctx,hub,servers,start,pair};
}
async function repo(t){
  const self=await setup(t),{tmp,rt,swarm,hub,start,pair}=self;
  const root=join(tmp,'source'),pc=join(tmp,'mirror'),recipe=join(tmp,'recipe.mjs');
  await mkdir(root);
  const git=(...args)=>execFileSync('git',['-c','user.name=Fixture','-c','user.email=unit@localhost',...args],{
    cwd:root,encoding:'utf8',stdio:['ignore','pipe','pipe']}).trim();
  git('init','-q');
  for(const part of ['a','b','shared']){await mkdir(join(root,part));await writeFile(join(root,part,'answer'),'origin');}
  await writeFile(join(root,'check.mjs'),[
    "import {test} from 'node:test'; import assert from 'node:assert/strict';import {readFileSync as read} from 'node:fs';",
    "test('client',()=>assert.equal(read('a/answer','utf8'),'good'));",
    "test('contract',()=>assert.equal(read('shared/answer','utf8'),'origin'));"
  ].join('\n'));
  await writeFile(join(root,'all.mjs'),"import './check.mjs';import {test} from 'node:test';import {readFileSync as read} from 'node:fs';"+
    "test('server',()=>{if(read('b/answer','utf8')!=='right')throw Error('not in sync');});");
  git('add','.');git('commit','-qm','start');git('clone','--no-local','-q',root,pc);
  // The operator's fixed fixture accepts a few literals only. No API account or real model is involved.
  await writeFile(recipe,[
    "import {writeFileSync as write,readFileSync as read} from 'node:fs';",
    "const line=read(0,'utf8').trim().split('\\n').at(-1); if(process.argv[2]!=='local-test')process.exit(2);",
    "if(line==='slow')await new Promise(r=>setTimeout(r,10000));",
    "if(line==='server')write('b/answer','right');else if(line==='outside')write('shared/answer','wrong');",
    "else if(line==='good'||line==='bad')write('a/answer',line);else write('a/answer','slow');"
  ].join('\n'));
  const driver=[process.execPath,recipe,'{model}'];
  const policy={project:pc,paths:['a','b'],models:['local-test'],drivers:{codex:driver,dsh:driver}};
  const pc1=await pair(await start({writer:policy})),pc2=await pair(await start({writer:policy}));
  const lane=(name,goal,id=pc1.id,core='dsh')=>({goal,owned:[name],core,peer:id,model:'local-test'});
  const run=(q,s)=>hub.writeLane(q.sid,q.root,q.peer,{
    base:q.base,owned:q.owned,contracts:q.contracts,operation:q.operation,goal:q.goal,core:q.core,model:q.model
  },s);
  const judge=(sid,path,tests,signal)=>judgeCandidate(rt,sid,path,tests,signal);
  const coordinator=new Coordinator(swarm,{run,judge});
  const think=(choices,options={})=>coordinator.run('owner',root,{lanes:choices,tests:['check.mjs'],contracts:['shared'],...options},true,deadline());
  const split=(choices,options={})=>coordinator.run('owner',root,{lanes:choices,tests:['all.mjs'],contracts:['shared'],...options},false,deadline());
  return {...self,root,git,pc,pc1,pc2,lane,coordinator,run,judge,think,split};
}
test('私有主机对接两台进程 · 目录分工和真实 Git 交集验收，仅允许快进',async t=>{
  const {pc1,pc2,hub,root,git,lane,split}=await repo(t);
  const before=git('rev-parse','HEAD');
  const result=await split([lane('a','good'),lane('b','server',pc2.id,'codex')]);
  assert.equal(result.ok,true,JSON.stringify(result));
  assert.equal(result.pass,3);assert.equal(result.from,before);assert.equal(result.to,git('rev-parse','HEAD'));
  assert.equal(result.merged,true);assert.deepEqual(result.changed,['a/answer','b/answer']);
  assert.equal(result.workers.reduce((n,w)=>n+w.received,0),9);
  assert.equal(await readFile(join(root,'b/answer'),'utf8'),'right');git('merge-base','--is-ancestor',before,result.to);
  const s=await hub.status();
  assert.equal(s.active,0);assert.equal(s.devices.length,2);assert.equal(s.devices[0].id,pc1.id);
  assert.ok(!JSON.stringify(s).includes('serverKey'));assert.equal(git('status','--porcelain'),'');
});
test('同题竞赛双轮执行独立用例，保留失败现场。模型校验和写入冲突在派发前生效',async t=>{
  const {pc2,wt,git,think,split,lane}=await repo(t);
  const a=lane('a','bad'),b=lane('a','good',pc2.id,'codex');
  await assert.rejects(split([a,b]),/相交/);
  await assert.rejects(think([a,{...b,model:'other'}]),/同模型/);
  await assert.rejects(think([a,{...b,owned:['b']}]),/相同写入范围/);
  const result=await think([a,b]);
  assert.equal(result.ok,true,JSON.stringify(result));
  assert.equal(result.workers[0].ok,false);
  assert.equal(result.workers[1].gate.repeatable,true);
  assert.equal(result.workers[1].gate.keys.length,4);
  assert.equal(result.selection[0],result.workers[1].id);
  const failed=wt.get(result.workers[0].id);
  assert.equal(failed.frozen,true);assert.equal(await readFile(join(failed.path,'a/answer'),'utf8'),'bad');
  assert.equal(git('show','HEAD:a/answer'),'good');assert.equal(git('status','--porcelain'),'');
});
test('相同内容按块复用，验收缺失、改动越界、不同基线和撤销指令不会污染主项目',async t=>{
  const {tmp,hub,git,think,split,lane,pc2,wt}=await repo(t);
  const before=git('rev-parse','HEAD'),choices=[lane('a','good'),lane('a','outside',pc2.id)];
  await assert.rejects(think(choices,{visual:{file:'view.svg'}}),/视觉验收/);
  const first=await think(choices,{tests:['all.mjs']});
  assert.equal(first.ok,false);assert.equal(first.selection.length,0);assert.equal(git('rev-parse','HEAD'),before);
  const out=await think(choices,{merge:false});
  assert.equal(out.workers[0].ok,true,JSON.stringify(out));assert.equal(out.workers[0].received,0);
  assert.equal(out.workers[1].ok,false);assert.equal(out.merged,false);
  wt.get(out.workers[0].id).frozen=true;await wt.checkpoint();
  const active=split([lane('a','slow'),lane('b','server',pc2.id)]);
  for(let i=0;i<100;i++){if((await hub.status()).active)break;await delay(25);}
  assert.ok((await hub.status()).active>0);hub.abort('another');hub.abort();
  assert.equal((await active).ok,false);
  git('commit','--allow-empty','-qm','advance');
  const stale=await think(choices);assert.equal(stale.ok,false);assert.equal(stale.selection.length,0);
  assert.equal(git('show','HEAD:a/answer'),'origin');assert.equal(git('show','HEAD:shared/answer'),'origin');
  assert.equal((await stat(join(tmp,'main/hive-v2/devices.json'))).mode&0o777,0o600);
});
test('两台备用手机桥的六路映射、回执复用、离线重连和取消配对。使用真实传输及模拟设备端',async t=>{
  const {tmp,ctx,hub,start,pair,key}=await setup(t);
  const calls=[];
  const phone=i=>async({slot,operation,intent},signal)=>{
    signal.throwIfAborted();calls.push([i,slot]);await delay(3);
    return {ok:true,slot,ms:performance.now(),receipt:hash([i,operation,intent].join('/'))};
  };
  const a=await start({handset:phone(0)}),b=await start({handset:phone(1)});
  const left=await pair(a),right=await pair(b);
  assert.equal(left.firstLane,4);assert.equal(right.lastLane,9);
  await assert.rejects(pair(a),/重复/);
  await assert.rejects(pair(await start({handset:phone(2)})),/分配/);
  const jobs=Array.from({length:6},(_,i)=>({lane:i+4,key:randomUUID()}));
  const run=(client,intent='返回')=>Promise.all(jobs.map(j=>client.phone('sid',j.lane,intent,j.key,deadline())));
  const once=await run(hub);
  assert.deepEqual(calls.sort(),[[0,1],[0,2],[0,3],[1,1],[1,2],[1,3]]);
  const again=new PeerHub(ctx,join(tmp,'main'),async()=>key,phone(9));t.after(()=>again.close());
  assert.deepEqual(await run(again),once);assert.equal(calls.length,6);
  await assert.rejects(again.phone('sid',4,'向上滑',jobs[0].key,deadline()));assert.equal(calls.length,6);
  await a.close();
  const states=(await again.control('sid',{action:'probe'})).devices;
  assert.equal(states[0].online,false);assert.equal(states[1].online,true);
  await again.control('sid',{action:'forget',id:left.id});
  await assert.rejects(again.phone('sid',4,'返回',randomUUID(),deadline()),/还没有/);
});
test('mDNS 只识别同地址的服务卡，发现之后还需手工配对',async t=>{
  const {hub,start,key}=await setup(t);
  const a=await start({mdns:true,handset:async()=>{throw Error();}});
  const ad=announcement(a.peer,'handset');
  assert.equal(readOffer(ad,'127.0.0.2'),undefined);
  assert.deepEqual(readOffer(ad,ip),{...a.peer,role:'handset'});
  assert.equal(readOffer(ad.subarray(0,18),ip),undefined);
  assert.throws(()=>peer({...a.peer,host:'0.0.0.0'}));
  assert.equal(a.advertising,true);
  const cards=await discover(ip,550);
  assert.ok(cards.some(c=>c.pin===a.peer.pin));assert.equal((await hub.status()).devices.length,0);
  await assert.rejects(dial(a.peer,newIdentity()));
  const link=await dial(a.peer,key);
  try{assert.equal((await link.ask({op:'status'})).slots,3);}finally{link.close();}
});
test('重启前没有结果的外部操作不会被重放，凭据与路径策略在本机生效',async t=>{
  const {tmp}=await setup(t);
  let count=0;
  const op=randomUUID();
  await assert.rejects(onceOnly(tmp,op,{k:3},async()=>{count++;throw Error('断开');}));
  await assert.rejects(onceOnly(tmp,op,{k:3},async()=>{count++;}),/UNCONFIRMED/);assert.equal(count,1);
  const q={goal:'编译',owned:['src'],base:'1'.repeat(40),contracts:[],operation:op,core:'dsh'};
  assert.throws(()=>request({...q,owned:['../root']}));
  assert.throws(()=>request({...q,owned:['.env.local']}));
  assert.throws(()=>request({...q,goal:'Authorization'+'='+'x'.repeat(19)}));
});
