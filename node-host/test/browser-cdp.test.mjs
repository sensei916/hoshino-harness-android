import test from 'node:test';
import assert from 'node:assert/strict';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {mkdtemp,rm} from 'node:fs/promises';
import {BrowserPool} from '../dist/plugins/hoshino-browser-cdp/pool.js';
import {verify} from '../dist/plugins/hoshino-browser-cdp/verify.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {project,tap} from '../bench/browser-fixture.mjs';
const common={sessionId:'test',tab:'main',width:390,height:844};
const rt=new StudioRuntime();
test('Chromium CDP touch, AX delta, tab isolation, console/page errors and overflow', {timeout:60000},async t=>{
  const pool=new BrowserPool(rt);t.after(()=>pool.dispose());
  const load=await pool.dispatch({...common,action:'open',html:project});
  assert.ok(load.touch);assert.match(load.engine,/Chrome/);assert.equal(load.overflow,0);
  const next=await pool.dispatch({...common,action:'step',delta:true,actions:[tap],picture:true});
  assert.ok(next.partial);assert.ok(next.nodes.some(n=>n.label.includes('完成 1')),JSON.stringify(next.nodes));
  assert.equal(Buffer.from(next.image,'base64').readUint16BE(0),0xffd8);
  await assert.rejects(pool.dispatch({...common,sessionId:'unrelated',action:'step'}));
  const r=await pool.dispatch({...common,tab:'other',action:'open',html:'<h1 style="width:1200px">error</h1><script>console.error("x"); throw new Error("x")</script>'});
  assert.ok(r.issues.some(v=>v.category==='pageError')&&r.issues.some(v=>v.category==='console'));
  assert.ok(r.overflow>0);
  const same=await pool.dispatch({...common,action:'step',delta:true});
  assert.equal(same.revision,next.revision);
  await pool.dispatch({...common,action:'close'});
  await assert.rejects(pool.dispatch({...common,action:'step'}));
  assert.throws(()=>pool.dispatch({...common,action:'open',url:'file:///'}));
});
test('three viewports render evolving pixels, accept actual touch input and produce independent images',{timeout:90000},async t=>{
  const root=await mkdtemp(join(tmpdir(),'viewports-'));
  const pool=new BrowserPool(rt);t.after(async()=>{await pool.dispose();await rm(root,{recursive:true,force:true});});
  const r=await verify(pool,rt,root,'test',{html:project,actions:[tap],expect:'完成 1',out:'qa'});
  assert.equal(r.reports.length,3);assert.ok(r.pass,JSON.stringify(r.reports.map(({shots,post,...v})=>v)));
  for(const v of r.reports)assert.equal(new Set(v.shots.map(s=>s.sha256)).size,3);
});

test('each JPEG matches the tap committed on the same animation frame as AX',{timeout:60000},async t=>{
  const sharp=(await import('sharp')).default;
  const pool=new BrowserPool(rt);t.after(()=>pool.dispose());
  await pool.dispatch({...common,action:'open',html:`<!doctype html><meta charset="utf-8">
    <button id="press" style="padding:20px">下一步</button><output id="state">开始</output>
    <script>let seq=0;press.onclick=()=>requestAnimationFrame(()=>{
      state.textContent="帧 "+(++seq);document.body.style.backgroundColor=seq%2?'#dc1515':'#1515dc'
    })</script>`});
  for(let i=1;i<=16;i++){
    const frame=await pool.dispatch({...common,action:'step',actions:[{kind:'tap',selector:'#press'}],picture:true,delta:true});
    assert.ok(frame.nodes.some(n=>n.label==='帧 '+i),'AX '+i);
    const jpg=sharp(Buffer.from(frame.image,'base64'));
    const {width,height}=await jpg.metadata();
    assert.deepEqual([width,height],[common.width,common.height]);
    const [red,,blue]=await jpg.extract({left:160,top:450,width:1,height:1}).raw().toBuffer();
    assert.ok((i%2?red-blue:blue-red)>150,`过期图像 帧${i} R=${red} B=${blue}`);
  }
});

test('background frames keep advancing, large captures stay within the JPEG bound and touches survive resizing',
  {timeout:60000},async t=>{
  const sharp=(await import('sharp')).default;
  const pool=new BrowserPool(rt);t.after(()=>pool.dispose());
  const html=`<!doctype html><meta charset="utf-8">
    <style>body{margin:0}button{width:150px;height:70px}</style>
    <button id="btn">点按</button><output id="count">启动</output><output id="summary">待操作</output>
    <script>let n=0,c=0;function go(){count.textContent="动画 "+(++n);requestAnimationFrame(go)}go();
    btn.onclick=()=>{summary.textContent="动作 "+(++c)}</script>`;
  const first=await pool.dispatch({...common,action:'open',html,picture:true});
  const read=s=>Number(s.nodes.find(n=>/^动画 \d+$/.test(n.label))?.label.split(' ')[1]);
  assert.ok(read(first)>0);
  const layout=await sharp(Buffer.from(first.image,'base64')).metadata();
  assert.equal(layout.width,390);assert.equal(layout.height,844);
  await new Promise(r=>setTimeout(r,450));
  const next=await pool.dispatch({...common,action:'step',width:1600,height:900,picture:true,
    actions:[{kind:'tap',selector:'#btn'}]});
  assert.ok(read(next)>read(first)+1,'idle frames must not freeze');
  assert.ok(next.nodes.some(n=>n.label==='动作 1'));
  const big=await sharp(Buffer.from(next.image,'base64')).metadata();
  assert.deepEqual([big.width,big.height],[1280,720]);
  const after=await pool.dispatch({...common,action:'step',actions:[{kind:'wait',ms:14},{kind:'tap',selector:'#btn'}]});
  assert.ok(after.nodes.some(n=>n.label==='动作 2'));
  assert.equal(after.image,undefined);
  assert.deepEqual(after.viewport,{width:390,height:844});
});

test('unsupported BeginFrame falls back on the blank target before any user request',
  {timeout:45000},async t=>{
  const pool=new BrowserPool(rt);t.after(()=>pool.dispose());
  const send=pool.pipe.command.bind(pool.pipe);
  let probes=0,loads=0,touches=0;
  Object.defineProperty(pool.pipe,'managedFrames',{value:true});
  pool.pipe.command=(method,params,...rest)=>{
    if(method==='HeadlessExperimental.beginFrame'){probes++;return Promise.reject(Error('CDP unavailable'));}
    if(method==='Page.setDocumentContent')loads++;
    if(method==='Input.dispatchTouchEvent'&&params.type==='touchEnd')touches++;
    return send(method,params,...rest);
  };
  const first=await pool.dispatch({...common,action:'open',html:project});
  assert.equal(first.capture,'automatic');
  const tapped=await pool.dispatch({...common,action:'step',actions:[tap],picture:true});
  assert.ok(tapped.image&&tapped.nodes.some(n=>n.label==='完成 1'));
  assert.ok(probes<=1);assert.equal(loads,1);assert.equal(touches,1);
});

test('render clock serializes pending pulses, handles delayed events and never synthesizes an image',async()=>{
  const {FrameClock}=await import('../dist/plugins/hoshino-browser-cdp/frame-clock.js');
  let active=0,overlap=false,count=0;
  const driver=new FrameClock(async(m,p)=>{
    assert.equal(m,'HeadlessExperimental.beginFrame');
    if(active++)overlap=true;
    await new Promise(r=>setTimeout(r,2));
    count++;active--;return {hasDamage:false};
  });
  await driver.probe();driver.pause();
  const value=await driver.drive(new Promise(r=>setTimeout(()=>r(41),41)));
  assert.equal(value,41);assert.ok(count>1);
  const captures=await Promise.allSettled([driver.capture(common),driver.capture(common)]);
  assert.ok(captures.every(v=>v.status==='rejected'));assert.equal(overlap,false);
  driver.close();await assert.rejects(driver.capture(common),/关闭/);
});
