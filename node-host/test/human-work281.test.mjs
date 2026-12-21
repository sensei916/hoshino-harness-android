import { test } from 'node:test';
import assert from 'node:assert/strict';
import { domainsFor } from '../dist/plugins/hoshino-delivery-gate/engine.js';
import { mismatch } from '../dist/plugins/hoshino-turn-policy/language.js';
import { guardTranscript } from '../dist/plugins/hoshino-stability/core.js';
import { receiptSummary } from '../dist/plugins/hoshino-stability/unified.js';

test('conversation, code in chat and questions do not become workspace jobs; real changes and additional requests still count', () => {
  for (const s of [
    '网页是怎么做的？', '怎么制作网页？我只是好奇。', '请解释一下怎么打包 APK。', '要怎么制作网页？', '我们打算开发网站，听起来挺有趣。',
    '这段是原话：\n```text\ncreate a website\n```', '摘录如下：\n```text\ncreate a website',
    '我刚做完网页，真的有点累。', '刚在做网页，做了半天也没对齐，有点烦。',
    '帮我翻译“制作一个全栈网站”', '看这句话：“创建一个网页”。', '先不要动文件，给我写一段 HTML。',
    '只输出 JSON，描述如何制作网页', '研究报告是什么？', 'How would I build a web app?', 'Compare backend and frontend development.',
    'Please translate “create a website”', 'I just finished making a website. Great day!', 'Return only code. No files.',
  ]) assert.deepEqual(domainsFor(s, []), [], s);
  for (const [s, expected] of [
    ['用 HTML 做个网页给我', ['web']], ['我自己写的网页有点慢，然后帮我修复它。',['web']],
    ['解释下区别，顺便帮我修复这个网页。',['web']], ['帮我修复网站，再解释一下是怎么做的。',['web']],
    ['写个 Android 应用',['android']], ['写研究报告',['research']], ['Please build a web app',['web']],
  ]) assert.deepEqual(domainsFor(s, []), expected, s);
  assert.deepEqual(domainsFor('只输出代码', ['src/Page.tsx']), ['web']);
  assert.deepEqual(domainsFor('不动文件，只是举个例子', ['app/Main.kt']), ['android']);
});

const en = 'The plan is ready and the file remains exactly where you left it yesterday, so your colleague can open it when the meeting begins tomorrow.';
const zh = '这个方案已经准备好了，文件仍然在昨天保存的位置，等明天开会的时候同事可以直接打开。';
test('explicit output language, quotations, exact payloads override optional language correction', () => {
  assert.equal(mismatch('请用英文回答这个问题', en), null);
  assert.deepEqual(mismatch('请用英文回答这个问题', zh), {answer:'Chinese',user:'Latin script'});
  assert.equal(mismatch('请将这段话翻译成英文', en), null);
  assert.equal(mismatch('下面请用中文回答这个问题', zh), null);
  assert.deepEqual(mismatch('Please answer in Chinese', en), {answer:'Latin script', user:'Chinese'});
  for (const s of ['只返回 JSON，文本要长一些', '只输出代码，不要解释', '原样给我', '只给命令', '请翻译这段英文', '用中文和英文双语介绍这个事情', '不要用英语回答问候']) assert.equal(mismatch(s,en),null,s);
});

const id='94645681-ae89-4a09-a42a-70fd679066b7', card='bc095116-ec35-40c8-931d-a4185a3bd543';
const txt = text => [{type:'text',text}];
const user = text => ({role:'user',source:{kind:'user'},content:txt(text)});
const call = (id,name,args) => ({type:'tool-call',id,name,arguments:JSON.stringify(args)});
const agent = (...blocks) => ({role:'assistant',content:blocks});
const result = (id,object,isError=false) => ({role:'tool',toolCallId:id,isError,content:txt(typeof object === 'string' ? object : JSON.stringify(object))});
test('local fallback distinguishes saved draft, saved file, accepted file card and unknown; never replays a step', () => {
  const start = [user('把月报发给我。'),agent(call('a','artifact',{action:'begin',path:'out/月报.txt'})),result('a',{draft_id:id,target:'out/月报.txt',next_seq:0}),agent(call('b','artifact',{action:'append',draft_id:id,seq:0,content:'SENSITIVE_CONTENT'})),result('b',{draft_id:id,seq:0,skipped:false,next_seq:1})];
  const publish=[...start,agent(call('c','artifact',{action:'publish',draft_id:id})),result('c',{published:'out/月报.txt',sha256:'e'.repeat(64),issues:[]})];
  assert.match(receiptSummary(start),/月报.txt.*已保存 1 段.*接着写/);
  assert.match(receiptSummary(publish),/月报.txt.*保存在工作区，还没有确认发成文件卡片/);
  const makeCard=(name='月报.txt',bytes=25)=>({delivered:true,id:card,name,bytes});
  const delivered=[...publish,agent(call('d','deliver_file',{path:'out/月报.txt'})),result('d',makeCard())];
  const summary=receiptSummary(delivered);assert.match(summary,/^文件卡片已发到这条对话：`月报.txt`/);
  assert.doesNotMatch(summary,/草稿|没有确认发成|SENSITIVE|946456|bc0951/);
  const follow = [user('稍等，还没弄好。')];assert.equal(receiptSummary([...delivered,...follow]),undefined);
  for(const chain of [
    [agent(call('d','read',{file_path:'out/月报.txt'})),result('d',makeCard())],
    [agent(call('d','deliver_file',{path:'out/月报.txt'})),result('d',makeCard('别人的.txt'))],
    [agent(call('d','deliver_file',{path:'out/月报.txt'})),result('d',{ok:true})],
    [agent(call('d','deliver_file',{path:'out/月报.txt'})),result('d',makeCard('月报.txt',-1))],
    [agent(call('d','deliver_file',{path:'out/月报.txt'})),result('d',makeCard(),true)],
    [agent(call('d','deliver_file',{path:'out/月报.txt'})),result('d',makeCard()),result('d',makeCard())],
  ]) assert.doesNotMatch(receiptSummary([user('发我月报'),...chain]),/文件卡片已发/);
  const discarded = [...start,agent(call('e','artifact',{action:'discard',draft_id:id})),result('e',{discarded:id})];
  assert.doesNotMatch(receiptSummary(discarded),/已保存 1 段/);
});

test('long history: repeated call ids stay inside their own batch; empty, orphan and duplicate results keep their status', () => {
  const log=[user('请用已有结果，不要重做。')];
  for(let i=0;i<4200;i++){
    log.push(agent(call('call_0','read',{}),call('call_1','read',{})));
    if(i%7)log.push(result('call_1',{index:i}));
    if(i%5)log.push(result('call_0',{index:i}));
    if(i%23===0)log.push(result('unmatched',{index:i}));
  }
  const r=guardTranscript(log,new Set(),{mergeSameRole:false});
  assert.equal(r.report.orphanCalls,Math.ceil(4200/7)+Math.ceil(4200/5));assert.equal(r.report.orphanResults,Math.ceil(4200/23));
  assert.equal(r.messages.length,12601);
  for(let i=0;i<4200;i++){
    const [r0,r1]=r.messages.slice(2+i*3,4+i*3);
    assert.equal(r0.toolCallId,'call_0');assert.equal(r1.toolCallId,'call_1');
    if(i%5)assert.equal(JSON.parse(r0.content[0].text).index,i);else assert.equal(r0.isError,true);
    if(i%7)assert.equal(JSON.parse(r1.content[0].text).index,i);else assert.equal(r1.isError,true);
  }
});

import { Drafts } from '../dist/plugins/hoshino-unified/core.js';
import { mkdtemp, writeFile, appendFile, readFile, rm, lstat } from 'node:fs/promises';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
test('a killed append, two concurrent receipt writers, resumed UTF-8 and a newer destination never duplicate work or overwrite a changed file',async t=>{
 const dir=await mkdtemp(join(tmpdir(),'human-work-receipts-'));t.after(()=>rm(dir,{recursive:true,force:true}));
 const store=new Drafts(join(dir,'private')), name='行程.txt',target=join(dir,name),where=async file=>(assert.equal(file,name),target);
 const m=await store.begin(name,'text'); await store.append(m.id,0,'第一天🦦\n');
 await appendFile(join(dir,'private',m.id,'content'),'uncommitted-尾巴'); // process killed before metadata replace
 const recovered=new Drafts(join(dir,'private'));
 const seen=await recovered.resume(m.id,where);assert.equal(seen.nextSeq,1);assert.equal(seen.tail,'第一天🦦\n');
 const group=await Promise.all([recovered.append(m.id,1,'第二天\n'),...Array.from({length:16},(_,i)=>recovered.effect(m.id,'checked-'+i,'observed')),recovered.effect(m.id,'checked-4','duplicate')]);
 assert.equal(group.at(-1).duplicate,true);assert.equal((await recovered.resume(m.id,where)).effectsDone.length,16);
 const first=await recovered.publish(m.id,target);assert.equal(first.already,false);const stat1=await lstat(target);
 assert.equal((await recovered.publish(m.id,target)).already,true);assert.equal((await lstat(target)).ino,stat1.ino); // no second write
 const verified=await recovered.resume(m.id,where);assert.equal(verified.published,true);assert.equal(verified.publication,'current');
 assert.equal(await readFile(target,'utf8'),'第一天🦦\n第二天\n');
 await writeFile(target,'这是用户的新编辑，不准覆盖');assert.equal((await recovered.resume(m.id,where)).published,false);
 await assert.rejects(recovered.publish(m.id,target,true),/没有覆盖/);assert.equal(await readFile(target,'utf8'),'这是用户的新编辑，不准覆盖');
 await rm(target);await assert.rejects(recovered.publish(m.id,target),/没有覆盖/);await assert.rejects(lstat(target),{code:'ENOENT'});
 const n=await recovered.begin('next','text');await recovered.append(n.id,0,'OK');await writeFile(join(dir,'private',n.id,'content'),'NO');
 await assert.rejects(recovered.publish(n.id,join(dir,'next')),/checksum/);await assert.rejects(lstat(join(dir,'next')),{code:'ENOENT'});
});
