import {test} from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {kernel,until} from '../fixtures/m45.mjs';
import {locatorRequest,routeRequest,unpackLocator} from '../dist/plugins/android-phone/hybrid.js';
import {modeAllows} from '../dist/plugins/hoshino-m2/tool-mask.js';
import {tierGate} from '../dist/plugins/android-policy/tier.js';

const anchor_id=randomUUID(),id='B'.repeat(26),pkg='org.example.atlas';
test('local cascade and opt-in crop use only the selected authorized viewport',()=>{
  assert.deepEqual(locatorRequest({target:'  搜索 ',lane:2,vision:true},false),{target:'搜索',lane:2,action:'hybrid',vision:false});
  const a={target:'搜索',lane:3,anchor_id,box:[150,250,500,550]};
  assert.deepEqual(locatorRequest(a,true),{...a,action:'hybrid',vision:false});
  for(const v of [0,-1,4,1.2])assert.throws(()=>locatorRequest({...a,lane:v},true));
  assert.throws(()=>locatorRequest(a,false));
  for(const box of [null,[-1,0,1,2],[999,0,999,2],[0,0,1,1000],[0,2,4,2],['1',1,3,4]])assert.throws(()=>locatorRequest({...a,box},true));
  const pixels=Buffer.from([255,216,1,2,3,4,255,217]);
  const crop={ok:true,reason:'locate_in_crop',data:pixels.toString('base64'),tier:'vision',bytes:pixels.length,anchor_id};
  assert.deepEqual(unpackLocator(crop,true).pixels,pixels);
  assert.ok(!unpackLocator(crop,false).pixels);
  for(const extra of [{needs_user:{}},{secure:true},{matched:true},{tier:'tree'}]){
    const safe=unpackLocator({...crop,...extra},true);
    assert.ok(!safe.pixels&&!safe.text.includes(crop.data)&&!safe.text.includes(anchor_id));
  }
  assert.throws(()=>unpackLocator({...crop,data:'0'.repeat(90000)},true));
  assert.throws(()=>unpackLocator({...crop,bytes:2},true));
  assert.throws(()=>unpackLocator({...crop,data:'AAAA',bytes:3},true));
});
test('only public Android package-bound routes, no extras or main-screen fallback',()=>{
  assert.deepEqual(routeRequest({intent:'打开地图'}).step,{action:'open_app',app:'地图'});
  const a={package:pkg,route_id:id,uri:'https://example.org/ui'};
  assert.deepEqual(routeRequest(a),{step:{action:'open_app',app:pkg},extra:{atlas_id:id,atlas_uri:a.uri}});
  for(const uri of ['javascript:1','intent://local','file:///x','content://x/z','tel://x','https://x/?a=1','https://u@x/z',
     'x://z#q','app://x/%0a','https://x/a%2Fb','https://x/\\\\']) assert.throws(()=>routeRequest({...a,uri}));
  assert.throws(()=>routeRequest({...a,intent:'返回'}));
  assert.throws(()=>routeRequest({...a,route_id:'not-an-id'}));
  for(const name of ['hybrid_locate','app_atlas_query','phone_intent_route','macro_studio','macro_trigger']){
    assert.ok(modeAllows({id:'custom',tools:['read']},name));
    assert.equal(modeAllows({id:'chat',tools:[]},name),false);
  }
  assert.equal(tierGate('read-only',false,'phone_intent_route').kind,'deny');
});
test('session/prompt → native atlas, local hybrid and guarded launch via DSH, simulated Android and model', {timeout:100000},async t=>{
  const tasks=[{name:'app_atlas_query',args:{query:'地图'}},{name:'hybrid_locate',args:{target:'搜索',lane:2,vision:true}},
    {name:'phone_intent_route',args:{route_id:id,package:pkg,uri:'https://example.org/ui',lane:2}}];
  const seen=[],used=[];
  const k=await kernel(t,{toolFor:b=>{
    const x=tasks[used.length];if(x&&b.tools?.some(v=>v.function?.name===x.name)){used.push(x.name);return x;}
  },callback:async(url,body)=>{
    if(url!=='/phone')return {};
    seen.push(body);
    if(body.action==='atlas')return {ok:true,routes:[{id,app:pkg,label:'地图',routable:true}]};
    if(body.action==='hybrid')return {ok:true,tier:'tree',matched:true,ref:'n5',x:120,y:300,observation_id:'v1'};
    if(body.action==='steps')return {ok:true,completed:true,app:pkg,results:[{ok:true,index:0,detail:'opened'}]};
    return {ok:false};
  }});
  const session=await k.create();
  await k.ctl(session,{op:'select',core:'dsh'});
  const replies=[];
  for(const step of tasks){
    await k.prompt(session,'在虚拟屏使用 '+step.name+' 处理控件定位或应用直达步骤。');
    const n=replies.length;
    replies.push(await until(()=>k.requests().at(-1)?.messages.filter(m=>m.role==='tool')?.[n],20000));
  }
  assert.deepEqual(used,tasks.map(x=>x.name));
  assert.deepEqual(seen.map(x=>x.action),['atlas','hybrid','steps']);
  assert.equal(seen[1].lane,2);assert.equal(seen[1].vision,false);
  assert.equal(seen[2].lane,2);assert.equal(seen[2].atlas_id,id);
  assert.equal(seen[2].no_approval,true);assert.equal(seen[2].steps[0].app,pkg);
  assert.equal(k.callbacks.includes('/approve'),false);
  assert.match(JSON.stringify(replies[0].content),/routable/);
  assert.match(JSON.stringify(replies[1].content),/n5/);
});
import {mkdir,mkdtemp,symlink,rm,readFile} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {envelope,readMacro,exportMacro} from '../dist/plugins/android-phone/macro-studio.js';
const content=JSON.stringify({format:'hoshino.hmacro/1',name:'日程',lane:2,blocks:[
  {id:'open',steps:[{action:'open_app',app:'org.example.notes'}]},
  {id:'assert',assert:{app:'org.example.notes'}},
  {id:'switch',when:{text:'工作'},then:'tab',else:'@end'},
  {id:'tab',steps:[{action:'tap',target:'工作'}]}
]});
test('portable JSON, no typing or credential fields, atomic workspace creation',async t=>{
  const root=await mkdtemp(join(tmpdir(),'macro-test-'));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const work=join(root,'work');
  await mkdir(work);await symlink(root,join(work,'link'));
  assert.equal(envelope(content),content);
  assert.throws(()=>envelope(content.replace('open_app','type')));
  assert.throws(()=>envelope(content.replace('"lane":2','"enabled":true,"lane":2')));
  assert.throws(()=>envelope(content.replace('"lane":2','"lane":0')));
  assert.throws(()=>envelope(content.replace('"action":"tap"','"action":"tap","no_approval":true')));
  assert.throws(()=>envelope(content.replace('日程','星'.repeat(23000))));
  for(const p of ['test.json','../out.hmacro.json','link/out.hmacro.json'])await assert.rejects(exportMacro(work,p,content));
  await exportMacro(work,'demo.hmacro.json',content);
  await assert.rejects(exportMacro(work,'demo.hmacro.json',content.replace('日程','新版')));
  assert.equal(await readMacro(work,'demo.hmacro.json'),content);
  assert.equal(await readFile(join(work,'demo.hmacro.json'),'utf8'),content);
});
test('chat → import disabled macro, list, run on lane 2 and export; Android callback fixture', {timeout:100000},async t=>{
  const item={id:'demo-1',revision:'demo-v1',lane:2,name:'日程',enabled:false};
  const tasks=[{name:'macro_studio',args:{operation:'import',content}},
    {name:'macro_trigger',args:{operation:'list'}},
    {name:'macro_studio',args:{operation:'run',id:item.id,revision:item.revision}},
    {name:'macro_studio',args:{operation:'export',id:item.id,revision:item.revision,path:'saved.hmacro.json'}}];
  const sent=[],seen=[];
  const k=await kernel(t,{toolFor:b=>{
    const step=tasks[sent.length];
    if(step&&b.tools?.some(v=>v.function?.name===step.name)){sent.push(step.name);return step;}
  },callback:async(path,b)=>{
    if(path!=='/phone')return {};
    seen.push(b);
    if(b.action==='macro_run')return {ok:true,completed:true,lane:b.lane,model_calls_in_vm:0,steps:2};
    if(b.operation==='list')return {ok:true,macros:[item]};
    if(b.operation==='export')return {ok:true,macro:item,content};
    return {ok:true,saved:item};
  }});
  const session=await k.create();
  await k.ctl(session,{op:'select',core:'dsh'});
  const answers=[];
  for(const step of tasks){
    await k.prompt(session,'使用 '+step.name+' 完成这一步虚拟屏宏编辑。');
    const n=answers.length;
    answers.push(await until(()=>k.requests().at(-1)?.messages.filter(m=>m.role==='tool')?.[n],20000));
  }
  assert.deepEqual(sent,tasks.map(x=>x.name));
  assert.equal(await readMacro(k.workspace,'saved.hmacro.json'),content);
  assert.equal(seen[0].content,content);
  assert.ok(seen.every(b=>b.sessionId===session));
  const run=seen.filter(s=>s.action==='macro_run');
  assert.equal(run.length,1);assert.ok(run[0].dispatch_id);
  assert.equal(run[0].lane,2);assert.equal(run[0].no_approval,true);
  assert.ok(!k.callbacks.includes('/approve'));assert.match(JSON.stringify(answers[2].content),/model_calls_in_vm/);
});

import {phoneImageInput} from '../dist/plugins/android-phone/index.js';
test('opt-in locator needs declared visual capability even under Codex', async()=>{
  const e={agent:{id:'chat',options:{provider:'local',model:'text-only'}}};
  const ctx={get:()=>({sessions:{current:()=>({driver:'B'})}}),llm:{
    resolveModelInfo:async(p,m)=>({inputModalities:p==='local'&&m==='multi'?['image','text']:['text']})
  }};
  assert.equal(await phoneImageInput(ctx,e),true);
  assert.equal(await phoneImageInput(ctx,e,true),false);
  assert.equal(await phoneImageInput(ctx,{agent:{}},true),false);
  e.agent.session={requestHeader:()=>({config:{provider:'local',model:'multi'}})};
  assert.equal(await phoneImageInput(ctx,e,true),true);
});
