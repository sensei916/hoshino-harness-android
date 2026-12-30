import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,mkdir,rm,writeFile,readFile,stat} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {spawnSync,execFileSync} from 'node:child_process';
import {setTimeout as sleep} from 'node:timers/promises';
import {kernel,until} from '../fixtures/m45.mjs';
import {MissionGraph,receiptKey} from '../dist/plugins/hoshino-overnight-director/graph.js';
import {Director} from '../dist/plugins/hoshino-overnight-director/director.js';
import {StallDetector} from '../dist/plugins/hoshino-overnight-director/watchdog.js';
import {planOf,digest} from '../dist/plugins/hoshino-overnight-director/spec.js';
import {TimeTravel} from '../dist/plugins/hoshino-unified/time-travel.js';
import {Worktrees} from '../dist/plugins/hoshino-unified/worktree.js';
import {WorktreeSwarm} from '../dist/plugins/hoshino-unified/swarm.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';

const plan=(nodes)=>({title:'夜间检查',nodes,parallel:3});
const task=(id,conf={})=>({id,steps:[{tool:'lookup'}],...conf});
const simple=plan([task('x')]);
async function setup(t,engine){
  const tmp=await mkdtemp(join(tmpdir(),'missions-')),dir=join(tmp,'db'),root=join(tmp,'project');
  await mkdir(root);
  const g=new MissionGraph(dir),d=new Director(g,engine??{safe:()=>true,execute:async()=>({ok:true})},0);
  t.after(async()=>{await d.close();await rm(tmp,{recursive:true,force:true,maxRetries:3});});
  return {tmp,dir,root,g,d,create:(p=simple,key)=>g.create('owner',root,p,{},key).id};
}
test('拓扑、预算、路径和旧凭据不可持久化',async t=>{
  const {create,g,dir}=await setup(t);
  assert.equal(planOf('构建然后运行测试\n核对截图').nodes[2].after[0],'task2');
  for(const p of [plan([task('a',{after:['x']})]),plan([task('a',{after:['a']})]),plan([task('a'),task('a')]),
    plan([task('a',{outputs:['../no']})]),plan([task('a',{maxMs:-1})]),'请读取 token=secret',
    plan([task('a',{steps:[{tool:'mission_start'}]})]),plan([task('a',{steps:[{tool:'lookup',args:{password:'example'}}]})])])
    assert.throws(()=>create(p));
  assert.equal(g.list().length,0);
  assert.equal((await stat(join(dir,'missions.db'))).mode&0o777,0o600);
  const id=create(simple,'op-id');
  assert.equal(id,create(simple,'op-id'));assert.throws(()=>create('其他任务','op-id'));
  assert.throws(()=>g.job(id,'other'));
  assert.throws(()=>g.create(g.one(id,'x').sid,g.job(id).root,simple));
});
test('三轴看门狗基于相同状态、归一化失败和无里程碑超支',()=>{
  const run=new StallDetector(),sample={tree:'a',diff:'b',tokens:1,expected:1};
  run.sample(sample);run.sample(sample);assert.deepEqual(run.sample(sample),['ZERO_STATE_DELTA']);
  const b=new StallDetector();
  b.sample({...sample,failure:'timeout 812 ms port: 8081'});
  assert.deepEqual(b.sample({...sample,failure:'TIMEOUT 900 ms port: 4829'}),['REPEAT_FAILURE']);
  const c=new StallDetector();
  assert.deepEqual(c.sample({tokens:18,expected:10}),[]);
  assert.deepEqual(c.sample({tokens:19,expected:10}),['RUNAWAY_BURN']);
  assert.deepEqual(c.sample({tokens:99,expected:1,milestone:'已修复'}),[]);
});
test('SQLite 多连接争用和同屏租约，拒绝旧修订与越权查询',async t=>{
  const {dir,g,create}=await setup(t);
  const b=new MissionGraph(dir);t.after(()=>b.close());
  const id=create(plan([task('x',{display:1}),task('y',{display:1})]));
  const x=g.claim(id,'x');assert(x);assert.equal(b.claim(id,'x'),undefined);assert.equal(b.claim(id,'y'),undefined);
  const run=create(plan([task('a',{display:1})]));assert.equal(b.claim(run,'a'),undefined);
  const y=b.mutate({...x,phase:'PASSED'},'DONE');
  assert.throws(()=>g.mutate(x,'RACE'));assert.equal(y.revision,2);
  assert.ok(b.claim(run,'a'));
});
test('步骤失败换工具、倒带、升档，独立节点继续，失败依赖有诊断',async t=>{
  const actions=[],seen=new Set();
  const {g,d,create}=await setup(t,{safe:()=>true,async execute(call,c){
    actions.push(call.tool);seen.add(c.strategy);
    await sleep(1);
    return {ok:c.node.id!=='a',reason:'same failure',tokens:6,saved:3,account:'local_provider'};
  },fork:async c=>({...c.node.point,worktree:'copy'}),review:async()=>{actions.push('pro');}});
  const id=create(plan([task('c',{after:['b']}),task('b',{after:['a']}),task('a',{steps:[{tool:'one',alternate:{tool:'two'}}]}),
    task('free'),task('next',{after:['free']})]));
  await d.start(id);
  const report=g.brief(id,'owner');
  assert.equal(report.done,2);assert.equal(report.blocked,3);
  assert.equal(report.finished,true);assert.equal(g.one(id,'a').attempt,3);
  assert.deepEqual([...seen].sort(),['alternate','fork','normal','review']);
  assert.ok(actions.includes('pro'));assert.equal(actions.filter(x=>x==='one').length,2);
  assert.ok(report.saved>0);assert(!JSON.stringify(report).includes('local_provider'));
});
test('真实进程写回执后 SIGKILL，重开数据库只补游标，未知写入不重放',async t=>{
  const {dir,g,d,create}=await setup(t,{safe:()=>false,execute:async()=>{throw Error('不得重放');}});
  const id=create(plan([task('ack'),task('unknown')]));
  const src=new URL('../dist/plugins/hoshino-overnight-director/graph.js',import.meta.url).href;
  const script=[
    "import {MissionGraph,receiptKey} from "+JSON.stringify(src)+";",
    "const g=new MissionGraph(process.argv[1]),id=process.argv[2];",
    "for(const name of ['ack','unknown']){let n=g.claim(id,name);const key=receiptKey(n,'lookup',{});",
    "n=g.begin(n,{key,tool:'lookup',safe:false,since:Date.now(),step:0,ticket:name});",
    "if(name==='ack')g.record(n,{ok:true,tokens:14,ms:6,saved:3,valueHash:'a'.repeat(64)});}",
    "process.kill(process.pid,'SIGKILL');"].join('\n');
  const child=spawnSync(process.execPath,['--input-type=module','-e',script,dir,id]);
  assert.equal(child.signal,'SIGKILL');
  await d.recover();await d.start(id);await d.recover();
  const n=g.one(id,'ack');assert.equal(n.phase,'PASSED');assert.equal(n.cursor,1);assert.equal(n.tokens,14);
  assert.equal(g.one(id,'unknown').phase,'BLOCKED_WITH_DIAGNOSTIC');assert(g.one(id,'unknown').pending);
  assert.equal(g.history(id).filter(x=>x.event==='RECONCILED').length,1);
});
test('读请求无需回执也可恢复；暂停后续跑，校验条件和时间预算独立生效',async t=>{
  const {g,d,create}=await setup(t,{safe:()=>true,async execute(q,c){
    if(c.node.id==='slow')await sleep(32);
    return {ok:true,value:{check:{n:2}},tokens:4};
  }});
  const id=create(plan([task('resume'),task('slow',{maxMs:15}),task('burn',{maxTokens:3}),
    task('match',{steps:[{tool:'lookup',expect:{field:'check.n',equals:2}}]})]));
  const s=g.claim(id,'resume');
  g.begin(s,{safe:true,key:receiptKey(s,'lookup',{}),tool:'lookup',since:Date.now(),step:0,ticket:'1'});
  await d.recover();await d.action('owner',id,'pause');await d.start(id);
  assert.equal(g.one(id,'resume').phase,'PAUSED');
  await d.action('owner',id,'resume');await d.start(id);
  assert.equal(g.brief(id).done,2);assert.equal(g.brief(id).blocked,2);
  assert.equal(g.one(id,'resume').recovered,1);assert.equal(g.one(id,'match').phase,'PASSED');
});
test('真实 Git 工作树回到上一个验收点，保留失败分支和用户主项目',async t=>{
  const {tmp,root}=await setup(t);
  const git=(...args)=>execFileSync('git',['-c','user.name=test','-c','user.email=test@localhost',...args],{cwd:root});
  git('init','-q');await writeFile(join(root,'a.txt'),'zero');git('add','a.txt');git('commit','-qm','initial');
  const wt=new Worktrees(join(tmp,'copies'),join(tmp,'worktrees.json'));
  const tline=new TimeTravel(join(tmp,'timeline'),tmp,wt,{});
  const swarm=new WorktreeSwarm(wt,new StudioRuntime()),w=await swarm.create(root,'test',['a.txt'],[],'sid');
  await writeFile(join(w.path,'a.txt'),'first');
  const tip=await swarm.checkpoint(w.id);assert.match(tip,/^[a-f0-9]{40}$/);
  await tline.capture({owner:'mission-sid',root:w.path,seq:1,turn:1});
  await writeFile(join(w.path,'a.txt'),'broken');
  const copy=await tline.rewind('mission-sid',1,root,'sid',w.id);
  assert.equal(await readFile(join(copy.path,'a.txt'),'utf8'),'first');
  assert.equal(await readFile(join(w.path,'a.txt'),'utf8'),'broken');
  assert.equal(await readFile(join(root,'a.txt'),'utf8'),'zero');
  assert.equal(wt.forSession('sid').id,copy.id);assert.equal(wt.get(w.id).frozen,true);
  assert.notEqual(copy.id,w.id);
});
test('通过真实 DSH 会话入口调度工具和模型，再从 Android 的 m4 控制接口调取晨报',{timeout:110000},async t=>{
  let launched=false;
  const k=await kernel(t,{toolFor:b=>{
    if(launched||!b.tools?.some(x=>x.function?.name==='mission_start'))return;
    launched=true;
    return {name:'mission_start',args:{plan:plan([task('file',{steps:[{tool:'file_fingerprint',args:{file_path:'proof.txt'}}],
      outputs:['proof.txt']}),task('assistant',{after:['file'],steps:[{tool:'agent',args:{prompt:'将任务的完成情况概括为一句话'}}]})])}};
  }});
  await writeFile(join(k.workspace,'proof.txt'),'verified');
  const sid=await k.create();
  await k.prompt(sid,'执行以下夜间任务，先检查文件后总结。');
  const list=()=>k.ctl(sid,{op:'missions'});
  const row=await until(async()=>(await list()).items?.[0]);
  const report=await until(async()=>{const r=await k.ctl(sid,{op:'missions',action:'brief',id:row.id});return r.finished&&r;});
  console.log('任务实测',JSON.stringify(report.nodes.map(n=>[n.id,n.phase,n.reason,n.diagnostic?.slice(0,10),n.spent])));
  assert.equal(report.done,2);assert.equal(report.nodes[0].outputs[0].sha256,digest('verified'));
  assert.equal(k.callbacks.includes('/approve'),false);
  await k.stop();await k.start();
  assert.equal((await list()).items[0].done,2);
  assert.equal((await k.ctl(await k.create(),{op:'missions'})).items.length,0);
});
