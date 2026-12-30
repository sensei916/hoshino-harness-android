import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,mkdir,writeFile,rm,symlink} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {kernel,until} from '../fixtures/m45.mjs';
import {ToolResultMemo,memoAllowed,normalizedArgs} from '../dist/plugins/hoshino-token-diet/memo.js';
import {DietMeter} from '../dist/plugins/hoshino-token-diet/measure.js';
import {WorkspaceTrees} from '../dist/plugins/hoshino-token-diet/workspace-stamp.js';
const row='export function calc(x) { return x + 13 }\n';
const raw=row.repeat(90),tree='a'.repeat(64),args={file_path:'src/main.js',offset:0,opts:{b:2,a:0}};
const ref=/^UNCHANGED_REF [0-9]{15}$/;
test('stable arguments, only post-read hits, scope, permissions, timeout and bounded eviction',()=>{
  const memo=new ToolResultMemo(30000,3,5000);
  const alt={opts:{a:0,b:2},offset:0,file_path:'src/main.js'};
  assert.equal(normalizedArgs(alt),normalizedArgs(args));
  assert.notEqual(normalizedArgs({x:[1,2]}),normalizedArgs({x:[2,1]}));
  assert.equal(memoAllowed('read_image'),false);assert.equal(memoAllowed('shell'),false);
  const show=(a=args,v=raw,rev=tree,sid='s',t=1)=>memo.show(sid,'/root','read',a,rev,v,t);
  assert.equal(show(),raw);const handle=show(alt);assert.match(handle,ref);
  const reads=new Set(['read']);
  assert.equal(memo.recall('s','/root',handle,reads,2),raw);
  assert.equal(memo.recall('s','/root',handle.split(' ')[1],reads,2),raw);
  for(const check of [['s','/root',new Set(),2],['b','/root',reads,2],['s','/else',reads,2],['s','/root',reads,5001]])
    assert.throws(()=>memo.recall(check[0],check[1],handle,check[2],check[3]));
  assert.equal(show(alt,raw,tree,'b'),raw);
  assert.equal(show(args,raw,'b'.repeat(64)),raw);
  assert.equal(show(args,raw+'changed'),raw+'changed');
  assert.throws(()=>memo.recall('s','/root',handle,reads,4));
  for(let i=0;i<80;i++)show({file_path:'file'+i});
  assert.ok(memo.size<=3&&memo.used<=30000);
  memo.forget('s');assert.equal(memo.used,0);
});
test('sensitive, binary, short, oversized, non-read and different outputs stay unmodified',()=>{
  const memo=new ToolResultMemo();
  for(const [tool,a,input] of [['read',args,'short'],['read',args,raw.repeat(75)],['read',args,'password = EXAMPLE_ONLY\n'+raw],
    ['read',{file_path:'app/.env'},raw],['write',args,raw],['phone_observe',args,raw],['shell',args,raw],['read',args,'\0'+raw]]){
    for(let n=0;n<2;n++)assert.equal(memo.show('s','/',''+tool,a,tree,input),input);
  }
  assert.equal(memo.size,0);
});
test('metadata tree observes same-length edits and root separation, watches close',async t=>{
  const base=await mkdtemp(join(tmpdir(),'memo-fs-'));
  const a=join(base,'a'),b=join(base,'b');
  const trees=new WorkspaceTrees();
  t.after(async()=>{trees.invalidate();await rm(base,{recursive:true,force:true});});
  await mkdir(a);await mkdir(b);
  const file=join(a,'code.ts');
  await writeFile(file,'a');await symlink(a,join(base,'link'));
  const h=await trees.revision(a);assert.match(h,/^[0-9a-f]{64}$/);
  assert.equal(h,await trees.revision(a));assert.notEqual(h,await trees.revision(b));
  assert.equal(await trees.revision(join(base,'link')),undefined);
  await writeFile(file,'b');
  const h2=await until(async()=>{const r=await trees.revision(a);return r&&r!==h&&r;},10000);
  assert.ok(h2);trees.invalidate(a);assert.equal(await trees.revision(a),h2);
});
test('repeat → ref within budget on host, BPE savings measured off the execution thread',{timeout:45000},async t=>{
  const memo=new ToolResultMemo();
  const seen=()=>memo.show('s','/root','read',args,tree,raw);
  seen();const handle=seen(),ms=[];
  for(let i=0;i<160;i++){
    const start=performance.now(),next=seen();ms.push(performance.now()-start);assert.equal(next,handle);
  }
  const p95=ms.sort((a,b)=>a-b)[151];
  t.diagnostic(JSON.stringify({p95ms:p95,hits:ms.length,bytes:Buffer.byteLength(raw)}));
  assert.ok(p95<=5);
  const meter=new DietMeter();
  t.after(()=>meter.close());
  meter.start('s');meter.add('s',raw,handle);meter.add('s','x'.repeat(340000),handle);
  const cost=await meter.finish('s');meter.close();
  const {tokens}=await import('../bench/tokens.mjs');
  assert.ok(tokens(handle)<=12);
  assert.deepEqual(cost,{saved:tokens(raw)-tokens(handle),skipped:1,count:1});
  assert.deepEqual(await meter.finish('s'),{saved:0,count:0,skipped:0});
});
test('DSH chat actually reads the file twice, emits a handle, allows recall, then shows edited text', {timeout:110000},async t=>{
  const tasks=[],used=[];
  const k=await kernel(t,{toolFor:b=>{
    const next=tasks[0];if(!next||!b.tools?.some(t=>t.function?.name===next.name))return;
    used.push(next.name);return tasks.shift();
  }});
  const sid=await k.create();await k.ctl(sid,{op:'select',core:'dsh'});
  await writeFile(join(k.workspace,'sample.js'),raw);
  const run=async(name='read',args={file_path:'sample.js'})=>{
    const n=used.length;tasks.push({name,args});
    await k.prompt(sid,'请使用 '+name+' 读取项目文件 sample.js，检查第 '+(n+1)+' 次结果。');
    const m=await until(()=>k.requests().at(-1)?.messages.filter(x=>x.role==='tool')[n],17000);
    return typeof m.content==='string'?m.content:JSON.stringify(m.content);
  };
  const orig=await run();assert.match(orig,/function calc/);
  const receipt=await run();
  const handle=receipt.match(/UNCHANGED_REF [0-9]{15}/)?.[0];
  assert.ok(handle,'repeated read did not return a handle, length '+receipt.length);
  assert.ok(!receipt.includes('function calc'));
  const again=await run('tool_result_read',{ref:handle});
  assert.match(again,/function calc/);
  await writeFile(join(k.workspace,'sample.js'),raw+'export const extra = 42;\n');
  const edited=await run();assert.match(edited,/extra = 42/);
  assert.equal(k.callbacks.includes('/approve'),false);
});

import {modelTools,discoveryName,discoveryTool} from '../dist/plugins/hoshino-codex-native/tool-catalog.js';
import {offer,appendOnly} from '../dist/plugins/hoshino-context/catalog.js';
test('studio catalogs append activations, preserve order and remove revoked tools on both projections',()=>{
  const prefix='mcp__hoshino_native__';
  const scope=['media_probe','browser_verify','media_cut_compose','media_qa_frames','ast_edit','file_fingerprint','codegraph_query'];
  const tools=[...scope,...Array.from({length:148},(_,i)=>'test_case_'+i)].map(name=>({name}));
  const all=[{name:'apply_patch'},...tools.map(t=>({...t,name:prefix+t.name})),{...discoveryTool,name:prefix+discoveryName}];
  const messages=[];
  let previousCli=[],previousDsh=[];
  for(const prompt of ['你好','请帮我视频剪辑','重构并做微补丁','浏览器验收']){
    messages.push({role:'user',content:prompt});
    const cli=modelTools(128000,all,messages).map(t=>t.name);
    const dsh=appendOnly(previousDsh,offer(prompt,tools,new Set()),tools);
    assert.deepEqual(cli.slice(0,previousCli.length),previousCli);
    assert.deepEqual(dsh.slice(0,previousDsh.length),previousDsh);
    assert.ok(!cli.some(t=>t.includes('test_case_')));
    previousCli=cli;previousDsh=dsh;
  }
  for(const n of scope){assert.ok(previousCli.includes(prefix+n));assert.ok(previousDsh.includes(n));}
  const noAst=all.filter(x=>x.name!==prefix+'ast_edit');
  assert.ok(!modelTools(128000,noAst,messages).some(t=>t.name===prefix+'ast_edit'));
  assert.ok(!appendOnly(previousDsh,new Set(),tools.filter(t=>t.name!=='ast_edit')).includes('ast_edit'));
});
