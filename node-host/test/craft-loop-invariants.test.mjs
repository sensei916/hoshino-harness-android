import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,writeFile,readFile,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {BrowserPool} from '../dist/plugins/hoshino-browser-cdp/pool.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {audit,compactReport} from '../dist/plugins/hoshino-craft-loop/render.js';
import {plans,guidance,resolveRecipe} from '../dist/plugins/hoshino-craft-loop/planner.js';
import {meshTask} from '../dist/plugins/hoshino-studio-3d/mesh-qa.js';
import {qaGrid} from '../dist/plugins/hoshino-studio-media/qa-grid.js';
import {lintTables} from '../dist/plugins/hoshino-craft-loop/documents.js';

const rt=new StudioRuntime();
export const dial=(offset=133)=>'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 360 240">'+
 '<rect width="360" height="240" rx="2" fill="#102039"/>'+
 '<path id="rest" stroke="#ffa125" stroke-width="6" d="M25 180H335" fill="none"/>'+
 '<g transform="translate(10 0)" data-part="ball" data-connect="rest"><circle fill="#66ffd1" cx="170" cy="'+offset+'" r="44"/></g>'+
 '<path d="M127 191H234" stroke="#bcf" stroke-width="6"/>'+
 '<circle cx="36" cy="48" r="18" fill="orange"><animate attributeName="cx" values="36;314;36" dur="2s" repeatCount="indefinite"/></circle></svg>';
export async function setup(t){
  const root=await mkdtemp(join(tmpdir(),'craft-')),browser=new BrowserPool(rt);
  t.after(async()=>{await browser.dispose();await rm(root,{recursive:true,force:true});});
  let i=0;
  const dep={rt,browser,mesh:meshTask,media:qaGrid};
  const check=async(path,text,opts={})=>{
    if(text!=null)await writeFile(join(root,path),text);
    const out='proof-'+(++i),report=await audit(dep,{sid:'probe',root,out},{path,...opts});
    console.log(JSON.stringify(compactReport(report)).slice(0,1100));
    assert.equal(report.report.sha256,await rt.hash(join(root,report.report.path)));
    if(report.sheet)assert.equal(report.sheet.sha256,await rt.hash(join(root,report.sheet.path)));
    return report;
  };
  return {dep,root,check};
}
test('planner activates only on deliverable intent and cannot disable task-specific checks',()=>{
  assert.equal(guidance('怎么写一个 SVG？'),'');
  assert.equal(guidance('解释下面的代码有什么作用'),'');
  const items=plans('制作一个可交互的 SVG 动画，部件要接触');
  assert.ok(items[0].linked&&items[0].interactive&&items[0].animate);
  assert.ok(resolveRecipe({path:'draft.svg',animate:false},items).animate);
  assert.throws(()=>resolveRecipe({path:'draft.md',kind:'model'}));
  assert.equal(lintTables('| A | B |\n|---|---|\n| one | two |').length,0);
  assert.equal(lintTables('~~~\n| A | B |\n|---|---|\n| one |\n~~~').length,0);
});
test('real viewBox, contact, touch action and three sample times across three layouts',{timeout:60000},async t=>{
  const {check}=await setup(t);
  const v=await check('instrument.svg',dial(),{links:[['ball','rest']],animate:true});
  assert.ok(v.pass,JSON.stringify(v.issues));
  for(const w of v.views){
    assert.equal(w.animation,true);assert.equal(w.frames.length,3);
    assert.ok(w.frames.every(f=>f.scene.contacts[0].touch));
  }
  const bad=await check('broken.svg',dial(108));assert.equal(bad.pass,false);assert.ok(bad.issues.some(i=>i.code==='detached'));
  const html='<meta charset="utf-8"><style>body{background:#132437;color:#eee;padding:12px}button{padding:18px}</style>'+
     '<h1>离线计数</h1><button id="add" onclick="this.textContent=\'完成 1\'">增加一项</button>';
  const web=await check('view.html',html,{actions:[{kind:'tap',selector:'#add'}],expect:'完成 1',interactive:true});
  assert.ok(web.pass,JSON.stringify(web.issues));assert.ok(web.views.every(v=>v.interaction));
  const fail=await check('empty.html','<canvas width="200" height="150"></canvas>',{interactive:true});
  for(const e of ['missing-actions','empty-canvas','insufficient-fill'])assert.ok(fail.issues.some(x=>x.code===e));
});
test('offline Markdown, table dimensions and two real Mermaid renders, including a failed parse',{timeout:90000},async t=>{
  const {check}=await setup(t);
  const text='# 构建流程\n\n## 输入和输出\n\n~~~mermaid\nflowchart LR\n A[草图] --> B[检查]\n~~~\n\n'+
   '|阶段|动作|\n|---|---|\n|一|绘制|\n\n~~~mermaid\nflowchart TD\n A[输入] --> B[输出]\n~~~\n';
  const valid=await check('guide.md',text);
  assert.ok(valid.pass,JSON.stringify(valid.issues));assert.equal(valid.details.tables,1);assert.equal(valid.details.diagrams,2);
  const fail=await check('draft.md',text.replace('一|绘制','一').replace('A[输入]','A[输入')+'\n[引用](missing.txt)\n');
  for(const k of ['table-width','mermaid-render','broken-local-link'])assert.ok(fail.issues.some(i=>i.code===k),JSON.stringify(fail.issues));
});
test('four-view mesh proof actually reads the exported model and detects budget mismatch',async t=>{
  const {root,check}=await setup(t);
  await meshTask(rt,root,{path:'test.glb',shape:'gyroscope'},'build');
  const v=await check('test.glb');assert.ok(v.pass,JSON.stringify(v));assert.equal(v.details.coverage.length,4);
  const bad=await check('test.glb',null,{budget:2});assert.equal(bad.pass,false);
});
test('API and device claims without a ledger do not become proof',async t=>{
  const {check}=await setup(t);
  for(const kind of ['phone','api','android','code']){
    const r=await check('current',null,{kind});assert.ok(!r.pass&&r.issues.some(i=>i.code==='missing-ledger'));
  }
});

import {compose} from '../dist/plugins/hoshino-studio-media/cut-compose.js';
import {parseReview,refine,safePatch} from '../dist/plugins/hoshino-craft-loop/refiner.js';
import {hash} from '../dist/plugins/hoshino-craft-loop/io.js';
test('real encoded frames, colors, sound measurements and frozen video fail closed',{timeout:90000},async t=>{
  const {root,check}=await setup(t);
  for(const broken of [false,true]){
    const input=broken?'blank.mp4':'input.mp4';
    await rt.run('ffmpeg',['-hide_banner','-f','lavfi','-i',(broken?'color=black:':'testsrc2=')+'size=320x240:rate=30:duration=4',
      '-f','lavfi','-i',broken?'anullsrc=d=4:r=48000':'sine=frequency=479:duration=4:sample_rate=48000',
      '-c:v','libx264','-threads','2','-pix_fmt','yuv420p','-c:a','aac',input],{cwd:root});
    if(!broken)await compose(rt,root,{path:input,out:'review.mp4',segments:[{start:8,end:98}]});
    const result=await check(broken?input:'review.mp4',null,{audio:true});
    assert.equal(result.pass,!broken,JSON.stringify(result.details));assert.equal(result.details.grid,9);
    if(broken)assert.ok(result.details.freeze.length&&result.details.black.length&&result.details.silence.length);
    else assert.ok(result.details.frames===90&&Math.abs(result.details.audio.lufs+14)<.6&&result.details.checks.bt709);
  }
});
test('reject full rewrites, repeated matches, script changes, dishonest and extra-file reviews',()=>{
  const s='<script>let i=3434;</script> '+'the '+'space '.repeat(90);
  for(const [before,after] of [[s,'tiny'],['3434','2323'],['space','word'],['the','<script>'],['the','onclick=']])
    assert.equal(safePatch(s,{before,after}),undefined);
  for(const r of [{}, {rating:100,issues:[],patch:{before:'a',after:'b'}},
    {rating:88,issues:[{severity:'P1',code:'a',detail:'a'}],patch:{before:'a',after:'b',file:'elsewhere'}}])assert.throws(()=>parseReview(JSON.stringify(r)));
});
test('scripted vision interface receives the actual JPEG, minimal unique edit, re-render and final critique',{timeout:60000},async t=>{
  const {dep,root}=await setup(t);
  const path='still.svg',file=join(root,path);
  const src=dial(110).replace(/<animate [^>]+>/,'');
  await writeFile(file,src);
  const run={sid:'refine',root,out:'polish'};
  let count=0;
  const vision={target:{provider:'mock',model:'vision',reasoningEffort:'high'},check:()=>true,clean:s=>s,
    see:async(bytes,prompt)=>{
      assert.equal(bytes.readUInt16BE(0),0xffd8);
      const dims=await (await import('sharp')).default(bytes).metadata();
      assert.ok(dims.width<=1280&&dims.height<=1280);
      const question=JSON.parse(prompt);
      if(++count===1){
        assert.ok(question.defects.some(d=>d.code==='detached'));
        return parseReview(JSON.stringify({rating:30,issues:[{severity:'P0',code:'gap',detail:'base'}],patch:{before:'cy="110"',after:'cy="133"'}}));
      }
      assert.equal(question.defects.length,0);
      return {rating:91,issues:[]};
    },
    apply:async(p,sha,before,after)=>{
      assert.equal(p,path);assert.equal(sha,hash(src));await writeFile(file,src.replace(before,after));
    }};
  const r=await refine(dep,run,{path},vision,'接触',3);
  assert.equal(r.state,'CLEAN');assert.equal(r.rounds.length,2);
  assert.notEqual(r.rounds[0].image,r.rounds[1].image);assert.equal(r.result.sha256,await rt.hash(file));
  assert.equal(await readFile(file,'utf8'),src.replace('cy="110"','cy="133"'));
  await writeFile(file,src);vision.see=async()=>{await writeFile(file,src+' ');return {issues:[],rating:70};};
  assert.equal((await refine(dep,{...run,out:'stale'},{path},vision,'test')).state,'STALE');
  const missing=await refine(dep,{...run,out:'no-vision'},{path},undefined,'test');
  assert.equal(missing.state,'VISION_MODEL_REQUIRED');assert.equal(missing.rounds.length,0);
});
