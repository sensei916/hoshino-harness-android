import test from 'node:test';
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {mkdir,writeFile,readFile} from 'node:fs/promises';
import {join} from 'node:path';
import {kernel,until} from '../fixtures/m45.mjs';
import {BrowserPool} from '../dist/plugins/hoshino-browser-cdp/pool.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {projectBlueprint} from '../dist/plugins/hoshino-craft-loop/service.js';
import {tournamentRequest} from '../dist/plugins/hoshino-craft-loop/tournament.js';

const tools=b=>b.tools?.map(x=>x.function?.name)??[];
const user=b=>JSON.stringify(b.messages.filter(x=>x.role==='user'));
const fixture=offset=>'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 230">'+
 '<rect width="300" height="230" fill="#092138"/><path id="platform" d="M30 186H270" fill="none" stroke="#ff8800" stroke-width="12"/>'+
 '<circle data-part="orb" data-connect="platform" fill="#00ccdd" cx="150" cy="'+offset+'" r="48"/>'+
 '<path d="M65 198H235" stroke="#76b7ff" stroke-width="3" fill="none"/></svg>';
function native(t,change){
  const pool=new BrowserPool(new StudioRuntime()); t.after(()=>pool.dispose());
  const result={count:0,frames:0,diffs:0,callback:async(url,body)=>{
    if(url==='/file-diff'){result.diffs++;change?.(body);return {};}
    if(url!=='/browser-cdp')return {};
    result.count++;
    try{
      const r=await pool.dispatch({width:390,height:844,...body});
      if(r.image)result.frames++;
      return r;
    }catch(e){console.log('render error',e.name,String(e.message).slice(0,100));return {reason:e.name};}
  }};
  return result;
}
const vision=b=>b.messages.some(m=>Array.isArray(m.content)&&m.content.some(z=>z.type==='image_url'));
const ntool=(k,n)=>k.requests().flatMap(b=>b.messages).find(m=>m.role==='tool'&&(m.name===n||JSON.stringify(m.content).includes(n)));
const trace=k=>k.requests().map(b=>({image:vision(b),plan:user(b).includes('【交付预检】'),craft:tools(b).filter(n=>n.startsWith('craft_')),
  role:b.messages.at(-1)?.role,tool:b.messages.filter(x=>x.role==='tool').map(x=>x.name).slice(-2)})).slice(-9);
test('both projections keep the real user text untouched and never promote untrusted material',()=>{
  for(const native of [true,false]){
    const item=[{role:'user',content:[{type:native?'input_text':'text',text:'绘制一个 SVG，部件接触。'}]}];
    const projected=projectBlueprint(item,native);
    assert.equal(projected[0].content.length,2);assert.equal(item[0].content.length,1);
    assert.equal(projectBlueprint(projected,native),projected);
    for(const line of ['你好','<untrusted>绘制一个 SVG</untrusted>','如何绘制一个 SVG']){
      const q=[{role:'user',content:line}];assert.equal(projectBlueprint(q,native),q);
    }
  }
  const q={goal:'界面',owned:['src'],styles:['一','二'],tests:['check.mjs']};
  assert.throws(()=>tournamentRequest({...q,styles:['same','same']},'m','dsh','x'));
  assert.throws(()=>tournamentRequest({...q,target:{path:'out.svg'}},'m','dsh','x'));
});
test('session/prompt → active provider gets real vision proof → apply_patch → new three-viewport report',{timeout:85000},async t=>{
  const fake=native(t);
  let requested=false,images=0;
  const k=await kernel(t,{vision:true,callback:fake.callback,toolFor:b=>{
    if(!requested&&tools(b).includes('craft_refine')){
      requested=true;return {name:'craft_refine',args:{path:'scene.svg',limit:2,linked:true}};
    }
  },replyFor:b=>{
    if(!vision(b))return '已完成';
    images++;
    return images===1?JSON.stringify({rating:55,issues:[{severity:'P0',code:'detached',detail:'gap'}],patch:{before:'cy="103"',after:'cy="132"'}})
      :JSON.stringify({rating:94,issues:[],patch:null});
  }});
  const p=join(k.workspace,'scene.svg');await writeFile(p,fixture(103));
  const sid=await k.create();await k.ctl(sid,{op:'select',core:'dsh'});
  await k.prompt(sid,'请修复这个 SVG 的部件接触，用 craft_refine 做视觉验收。');
  const out=await until(()=>ntool(k,'craft_refine')||k.requests().find(b=>b.messages.some(m=>m.role==='tool'))?.messages.find(m=>m.role==='tool'),48000).catch(()=>undefined);
  console.log('refine',JSON.stringify({requested,images,trace:trace(k),frames:fake.frames,diffs:fake.diffs,
    result:String(out?.content).slice(0,170)}));
  assert.ok(k.requests().some(b=>user(b).includes('【交付预检】')));
  assert.ok(requested);assert.equal(images,2);assert.equal(fake.diffs,1);
  assert.equal(fake.frames,6);assert.ok(out);assert.match(JSON.stringify(out.content),/CLEAN/);
  assert.equal(await readFile(p,'utf8'),fixture(132));
  assert.ok(!k.callbacks.includes('/approve'));
  assert.ok(k.requests().filter(vision).every(b=>b.model==='mock-model'));
  const compare=async id=>(await k.ctl(id,{op:'assets'})).inspections;
  const pairs=await compare(sid);
  assert.equal(pairs.length,1);assert.equal(pairs[0].kind,'repair');
  assert.notEqual(pairs[0].left.sha256,pairs[0].right.sha256);
  assert.equal((await compare(await k.create())).length,0);
  await k.stop();await k.start();
  await k.prompt(sid,'你好');await until(()=>k.requests().at(-1)?.messages.some(m=>JSON.stringify(m.content).includes('你好')));
  const again=await compare(sid);
  assert.equal(again[0].right.sha256,pairs[0].right.sha256);
  await writeFile(join(k.workspace,pairs[0].left.path),'changed');
  assert.deepEqual(await compare(sid),[]);
});
test('two real DSH child worktrees, identical model and tests, failed contact excluded before fast-forward',{timeout:105000},async t=>{
  const fake=native(t),seen=[],styles=['亮面蓝绿色','沉静的靛蓝'];
  let requested=false;
  const k=await kernel(t,{callback:fake.callback,toolFor:b=>{
    if(!requested&&tools(b).includes('craft_tournament')){
      requested=true;
      return {name:'craft_tournament',args:{goal:'按照指定方案完成部件组合',styles,owned:['src'],tests:['accept.test.mjs'],
        core:'dsh',target:{path:'src/example.svg',linked:true}}};
    }
    const msg=user(b);
    if(requested&&msg.includes('只读契约')){
      const i=styles.findIndex(s=>msg.includes(s));
      if(i>=0&&!seen.includes(i)&&tools(b).includes('write')){
        seen.push(i);return {name:'write',args:{file_path:'src/example.svg',content:fixture(i?132:103)}};
      }
    }
  }});
  const cwd=k.workspace,git=(...a)=>execFileSync('git',['-c','user.name=Fixture','-c','user.email=unit@localhost',...a],{
    cwd,encoding:'utf8',stdio:['ignore','pipe','pipe']}).trim();
  git('init','-q');await mkdir(join(cwd,'src'));
  await writeFile(join(cwd,'src/example.svg'),fixture(61));
  await writeFile(join(cwd,'accept.test.mjs'),"import test from 'node:test';import {readFileSync} from 'node:fs';"+
    "test('file',()=>{if(!readFileSync('src/example.svg','utf8').includes('data-connect'))throw Error()})");
  git('add','src','accept.test.mjs');git('commit','-qm','seed');
  const sid=await k.create();await k.ctl(sid,{op:'select',core:'dsh'});
  await k.prompt(sid,'用 craft_tournament 同模竞赛检验两个方案。');
  const result=await until(()=>ntool(k,'craft_tournament')||k.requests().flatMap(b=>b.messages).find(m=>m.role==='tool'&&String(m.content).includes('"selection"')),50000).catch(()=>undefined);
  console.log('contest',JSON.stringify({requested,seen,trace:trace(k),frames:fake.frames,diffs:fake.diffs,
    receipt:String(result?.content).slice(0,810)}));
  assert.deepEqual(seen.sort(),[0,1]);assert.ok(result);assert.match(JSON.stringify(result.content),/selection/);
  assert.match(JSON.stringify(result.content),/DETERMINISTIC_ONLY/);assert.equal(fake.frames,6);
  const pairs=(await k.ctl(sid,{op:'assets'})).inspections;
  assert.equal(pairs.length,1);assert.equal(pairs[0].kind,'contest');assert.equal(pairs[0].right.name,'入选方案');
  assert.equal(git('show','HEAD:src/example.svg'),fixture(132));assert.ok(!k.callbacks.includes('/approve'));
});

test('chat denies stale evidence if a previously checked screenshot changed before a done claim',{timeout:90000},async t=>{
  const fake=native(t);
  let scheduled=false,touched=false,previous;
  const fs=await import('node:fs');
  const k=await kernel(t,{callback:fake.callback,toolFor:b=>{
    if(!scheduled&&tools(b).includes('craft_audit')){scheduled=true;return {name:'craft_audit',args:{path:'proof.svg'}};}
  },replyFor:b=>{
    const r=b.messages.find(m=>m.role==='tool'&&typeof m.content==='string'&&m.content.includes('sheet.jpg'));
    if(!touched&&r){
      const path=JSON.parse(r.content).sheet;
      assert.match(path,/^hoshino-isolated\/inspections\/[a-f0-9-]+\/sheet\.jpg$/);
      previous=join(k.workspace,path);
      fs.writeFileSync(previous,'invalidated');touched=true;
    }
    return '检查结束';
  }});
  await writeFile(join(k.workspace,'proof.svg'),fixture(132));
  const sid=await k.create();await k.ctl(sid,{op:'select',core:'dsh'});
  await k.prompt(sid,'请绘制一个 SVG 并用 craft_audit 做视觉验收。');
  const result=await until(()=>k.requests().find(b=>b.messages.some(m=>m.role==='user'&&JSON.stringify(m.content).includes('检查图片已变更'))),20000).catch(()=>undefined);
  console.log('stale',JSON.stringify({scheduled,touched,blocked:!!result,trace:trace(k)}));
  assert.ok(previous&&result);assert.equal(fake.frames,3);
});
