// Regression/benchmark through the actual mobile -> original DSH -> OpenAI-compatible
// provider route. The model is deliberately scripted and localhost-only. This tests the
// host's behavior, never a human preference score or the intelligence of an online model.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {spawn} from 'node:child_process';
import {randomUUID,randomBytes} from 'node:crypto';
import {readFile,mkdir,mkdtemp,rm,writeFile} from 'node:fs/promises';
import {once} from 'node:events';
import {tmpdir} from 'node:os';
import {join,resolve} from 'node:path';
import {setTimeout as wait} from 'node:timers/promises';
import WebSocket from 'ws';

const html='<button aria-label="Less &amp; more">a &lt; b</button>';
const english='The document is on the shelf by the window, next to the notebook where we keep the dates for our next meeting and the train tickets.';
const sql="SELECT customer_name, created_at FROM tagged_users WHERE is_active = true AND EXISTS (SELECT 1 FROM current_orders WHERE current_orders.owner = tagged_users.id AND current_orders.status IN ('open', 'waiting')) ORDER BY created_at DESC;";
const json='{"displayName":"Hoshino","enabled":true,"options":["Text","teXt"]}';
const cases=[
  {id:'explain',q:'用一句话解释为什么制作网页时要区分标题和正文。',answer:'标题让人一眼找到要看的部分，正文才负责把事情讲清楚。'},
  {id:'aside',q:'刚在做网页，做了半天也没对齐，有点烦。',answer:'盯着差一两个像素的地方看半天，真的磨人。'},
  {id:'inline html',q:'帮我写 HTML 按钮示例，只输出代码，不要创建文件。',answer:html},
  {id:'structured',q:'只返回 JSON，键叫 displayName，保留大小写。',answer:json},
  {id:'target language',q:'请用英文回答：那份文件放哪儿了？',answer:english},
  {id:'literal SQL',q:'按原样给我这段 SQL，只输出代码，不用翻译。',answer:sql},
  {id:'chat mode',q:'怎么制作一个网页？只在这里聊。',answer:'挑一个你想放上去的内容，先做成能打开的一页。',mode:'chat'},
  {id:'delivery',q:'把现成的 agenda.txt 发到这个对话。',tool:true},
];
const plain=content=>Array.isArray(content)?content.map(c=>c.text??'').join(''):String(content??'');
const baseline=process.env.HOSHINO_COMPARE_280==='1';
test('281 offline work/conversation benchmark: original DSH preserves exact payloads, skips false work loops, and reports a confirmed card', {timeout:120000},async t=>{
 const root=await mkdtemp(join(tmpdir(),'hh-human-work-'));const wsRoot=join(root,'workspace');await mkdir(wsRoot);await writeFile(join(wsRoot,'agenda.txt'),'Meeting at noon.\n');const token=randomBytes(24).toString('hex');
 let ready;const boot=new Promise(r=>ready=r),calls=new Map(cases.map(row=>[row.id,[]]));const cards=[];const bridgeErrors=[];
 const bridge=createServer(async(req,res)=>{try{
   let data='';for await(const piece of req)data+=piece;const b=JSON.parse(data||'{}');
   if(req.url==='/v1/chat/completions'){
     const match=cases.find(row=>b.messages.some(m=>m.role==='user'&&plain(m.content)===row.q));
     if(!match){bridgeErrors.push('unexpected model call');return res.writeHead(400).end();}
     calls.get(match.id).push(b);
     if(calls.get(match.id).length>12){bridgeErrors.push('runaway iteration');return res.writeHead(400).end();}
     const frame=(delta,finish_reason=null)=>'data: '+JSON.stringify({id:'work-fixture',object:'chat.completion.chunk',created:1,model:b.model,choices:[{index:0,delta,finish_reason}]})+'\n\n';
     const seen=b.messages.some(m=>m.role==='tool'),tool=match.tool&&!seen;
     const block=tool?{role:'assistant',tool_calls:[{index:0,id:'card_local',type:'function',function:{name:'deliver_file',arguments:'{"path":"agenda.txt"}'}}]}:{role:'assistant',content:match.answer??''};
     res.writeHead(200,{'Content-Type':'text/event-stream'}).end(frame(block)+frame({},tool?'tool_calls':'stop')+'data: [DONE]\n\n');return;
   }
   if(req.headers.authorization!=='Bearer '+token)return res.writeHead(401).end();
   const home='http://127.0.0.1:'+bridge.address().port;let r={};
   if(req.url==='/providers')r=[{id:'local',type:'openai-compatible',baseURL:home+'/v1',apiKey:'KEY_LOCAL',models:['work-fixture-model'],metadata:{models:[{id:'work-fixture-model',reasoning:false,maxOutput:4096}]}}];
   if(req.url==='/credential')r={value:'offline-test-only'};
   if(req.url==='/ready')ready(b);
   if(req.url==='/approve')r={approved:b.tool==='deliver_file'}; // no default write/shell permission
   if(req.url==='/bridge-v1'&&b.action==='file.deliver'){
     if(b.request.path!==join(wsRoot,'agenda.txt'))throw Error('wrong deliverable');
     const file=await readFile(b.request.path);
     if(file.toString()!=='Meeting at noon.\n'||b.request.bytes!==file.length)throw Error('not the real fixture file');
     r={delivered:true,id:randomUUID(),name:'agenda.txt',bytes:file.length};cards.push(r);
   }
   res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(r));
 }catch(e){bridgeErrors.push(String(e));res.writeHead(400).end();}});
 bridge.listen(0,'127.0.0.1');await once(bridge,'listening');
 const child=spawn(process.execPath,[(baseline?'dist-baseline-280':'dist')+'/node-host/src/main.js'],{cwd:resolve('.'),stdio:['pipe','ignore','pipe']});let logs='',socket;
 child.stderr.on('data',p=>logs=(logs+p).slice(-5000));child.stdin.end(JSON.stringify({callbackPort:bridge.address().port,callbackToken:token,workspace:wsRoot,home:join(root,'home')})+'\n');
 t.after(async()=>{socket?.terminate();if(child.exitCode===null&&child.signalCode===null){const exit=once(child,'exit');child.kill();await exit;}bridge.closeAllConnections();await new Promise(r=>bridge.close(r));await rm(root,{recursive:true,force:true});});
 const up=await Promise.race([boot,once(child,'exit').then(()=>{throw Error('boot: '+logs);}),wait(30_000,null,{ref:false}).then(()=>{throw Error('boot timeout: '+logs);})]);const origin='http://127.0.0.1:'+up.port;
 const cookie=(await fetch(origin+'/mobile/connect?token='+up.token,{redirect:'manual'})).headers.get('set-cookie').split(';')[0];
 const post=async(path,body)=>{const r=await fetch(origin+path,{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify(body)});assert.equal(r.status,200,await r.clone().text());return r.json();};
 const rpc=async(method,request)=>{const {result}=await post('/api/'+method,{type:'client-request',rpcId:randomUUID(),method,payload:{args:{request}}});assert.equal(result.ok,true,JSON.stringify(result));return result.value;};
 // Deliberately turn ON the legacy optional answer-language repair for the language and
 // literal fixtures; the rest, including the conversational false gates, use stock settings.
 socket=new WebSocket(origin.replace(/^http/,'ws')+'/api/remote.mux',{headers:{Cookie:cookie}});await once(socket,'open');const events=new Map();
 socket.on('message',buf=>{const row=JSON.parse(buf.toString());if(row.value?.event&&events.has(row.streamId))events.get(row.streamId).push(row.value.event);});
 const report=[];
 for (const row of cases){
   await post('/mobile/context',{action:'settings',settings:{turnPolicy:{language:['target language','literal SQL'].includes(row.id)}}});
   const {sessionId:sid}=await rpc('session/create',{cwd:wsRoot});
   await post('/mobile/control',{action:'session-options',request:{sessionId:sid,mode:row.mode??'standard',tier:'workspace-write',reasoning:'high',nativeReasoning:false}});
   await rpc('session/selectModel',{sessionId:sid,provider:'local',model:'work-fixture-model'});
   const ev=[];events.set(sid,ev);socket.send(JSON.stringify({type:'open',streamId:sid,endpoint:'session/follow',payload:{args:{request:{address:{kind:'session',sessionId:sid},assistantStream:false}}}}));
   await rpc('session/prompt',{sessionId:sid,mode:'queue',requestId:randomUUID(),content:[{type:'text',text:row.q}]});
   for(let i=0;i<360&&!ev.some(e=>e.type==='turn/end');i++)await wait(40);
   const end=ev.find(e=>e.type==='turn/end');assert.ok(end,row.id+': no finish: '+logs);
   const answer=ev.filter(e=>e.type==='assistant/message').flatMap(e=>[e.data.message.content.filter(b=>b.type==='text').map(b=>b.text).join('')]).filter(Boolean).at(-1);
   const reqs=calls.get(row.id);assert.ok(reqs.length,row.id+': no real model request');
   assert.equal(end.data.reason.kind,'completed',row.id+' '+JSON.stringify(end));
   if(!row.tool)assert.equal(answer,row.answer,row.id+' exact model-visible text');
   const entry={case:row.id,requests:reqs.length,toolCalls:ev.filter(e=>e.type==='tool/call').length,card:row.tool?!!answer?.includes('agenda.txt'):undefined};report.push(entry);
   if(!baseline){
     assert.equal(reqs.length,row.tool?2:1,'unexpected extra inference: '+row.id+' '+JSON.stringify(entry));
     assert.equal(entry.toolCalls,row.tool?1:0);
     if(row.tool)assert.match(answer,/^文件卡片已发到这条对话：`agenda.txt`/);
     const first=JSON.stringify(reqs[0].messages);assert.doesNotMatch(first,/restate the actual goal and constraints before acting|For this visual web deliverable/);
     if(row.mode==='chat'){assert.equal((reqs[0].tools??[]).length,0);assert.doesNotMatch(first,/Check the \[exit code: N\]|hoshino-self skill/);}
   }
 }
 assert.equal(cards.length,1);assert.deepEqual(bridgeErrors,[]);
 t.diagnostic(JSON.stringify({version:baseline?280:281,report,provider:'loopback-fixture',onlineModelCalls:0}));
});
