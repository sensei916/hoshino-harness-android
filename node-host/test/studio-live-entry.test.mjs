import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {spawn} from 'node:child_process';
import {randomBytes,randomUUID} from 'node:crypto';
import {mkdtemp,mkdir,rm,readFile} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join,resolve} from 'node:path';
import {once} from 'node:events';
import {setTimeout as delay} from 'node:timers/promises';
import WebSocket from 'ws';

// Drive the shipped control and session endpoints in a fresh original DSH process. All network traffic here is loopback.
test('original dsh: a real direct/group UI call produces the same durable identity in the Android bridge and member stream; read-only never elevates', {timeout:60000},async t=>{
 const root=await mkdtemp(join(tmpdir(),'hh-studio-owner-entry-')),workspace=join(root,'workspace');await mkdir(workspace);
 const key=randomBytes(24).toString('hex');let ready;const up=new Promise(resolve=>ready=resolve);const requests=[];const callbacks=[],logsBySession=new Map();
 const spec={title:'预算',fallback:'总计 8 项',widgets:[{id:'w',type:'kpi_strip',title:'概况',items:[{id:'a',label:'数目',value:8,unit:'项'}]}]};
 const bridge=createServer(async(req,res)=>{try{
   let input='';for await(const part of req)input+=part;const b=JSON.parse(input||'{}');const base='http://127.0.0.1:'+bridge.address().port;
   if(req.url==='/v1/chat/completions'){
     requests.push(b);const frame=(delta,finish_reason)=>'data: '+JSON.stringify({id:'studio-fixture-reply',object:'chat.completion.chunk',created:1,model:b.model,choices:[{index:0,delta,finish_reason}]})+'\n\n';
     const wants=b.tools?.some(t=>t.function?.name==='render_interactive_ui');
     const finished=b.messages.some(m=>m.role==='tool');const delta=(!finished&&wants)?{role:'assistant',tool_calls:[{index:0,id:'same-id-across-sessions',type:'function',function:{name:'render_interactive_ui',arguments:JSON.stringify({engine:'native',ui_spec:spec})}}]}:{role:'assistant',content:'本地回执完成。'};
     res.writeHead(200,{'Content-Type':'text/event-stream'}).end(frame(delta,null)+frame({},!finished&&wants?'tool_calls':'stop')+'data: [DONE]\n\n');return;
   }
   if(req.headers.authorization!=='Bearer '+key){res.writeHead(401).end();return;}
   let reply={};if(req.url==='/intelligent-ui'){callbacks.push(b);reply={rendered:true,callId:b.callId};}if(req.url==='/providers')reply=[{id:'fixture',type:'openai-compatible',baseURL:base+'/v1',apiKey:'KEY_FIXTURE',models:['studio-local'],metadata:{models:[{id:'studio-local',maxOutput:4096,reasoning:false}]}}];
   if(req.url==='/credential')reply={value:'local-test-credential'};
   if(req.url==='/ready')ready(b);if(req.url==='/bridge-v1')reply={ok:true};
   res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(reply));
 }catch{res.writeHead(400).end();}});
 bridge.listen(0,'127.0.0.1');await once(bridge,'listening');
 const child=spawn(process.execPath,['dist/node-host/src/main.js'],{cwd:resolve('.'),stdio:['pipe','ignore','pipe']});let logs='';
 child.stderr.on('data',chunk=>logs=(logs+chunk).slice(-8000));
 child.stdin.end(JSON.stringify({callbackPort:bridge.address().port,callbackToken:key,workspace,home:join(root,'home')})+'\n');let ws;
 t.after(async()=>{ws?.terminate();if(child.exitCode===null&&child.signalCode===null){const end=once(child,'exit');child.kill();await end;}bridge.closeAllConnections();await new Promise(r=>bridge.close(r));await rm(root,{recursive:true,force:true});});
 const meta=await Promise.race([up,once(child,'exit').then(()=>{throw Error('DSH startup: '+logs);}),delay(35_000,null,{ref:false}).then(()=>{throw Error('No DSH ready: '+logs);})]);const base='http://127.0.0.1:'+meta.port;
 const cookie=(await fetch(base+'/mobile/connect?token='+meta.token,{redirect:'manual'})).headers.get('set-cookie').split(';')[0];
 const post=async(path,b,auth=true)=>fetch(base+path,{method:'POST',headers:{...(auth?{Cookie:cookie}:{}),'Content-Type':'application/json'},body:JSON.stringify(b)});
 const control=async(op,q={})=>{const r=await post('/mobile/control',{action:'custom-ai',request:{op,...q}});assert.equal(r.status,200,await r.clone().text());return r.json();};
 const rpc=async(method,request)=>{const r=await post('/api/'+method,{type:'client-request',rpcId:randomUUID(),method,payload:{args:{request}}});assert.equal(r.status,200);const {result}=await r.json();assert.equal(result.ok,true,JSON.stringify(result));return result.value;};

 const permit=async(sessionId,tool)=>{const r=await post('/mobile/control',{action:'studio-card-permission',request:{sessionId,tool}});assert.equal(r.status,200);return(await r.json()).allowed;};
 const op=async(action,request)=>{const r=await post('/mobile/control',{action,request});assert.equal(r.status,200,await r.clone().text());return r.json();};
 const settings=async(sid,tier,mode='standard')=>op('session-options',{sessionId:sid,tier,mode,planMode:false});
 const naked=await post('/mobile/control',{action:'studio-card-permission',request:{sessionId:randomUUID(),tool:'audio_master_switch_profile'}},false);assert.equal(naked.status,403);
 ws=new WebSocket(base.replace('http','ws')+'/api/remote.mux',{headers:{Cookie:cookie}});await once(ws,'open');
 const ends=new Set();ws.on('message',b=>{const row=JSON.parse(b.toString()),ev=row.value?.event;if(!ev)return;const log=logsBySession.get(row.streamId)??[];log.push(ev);logsBySession.set(row.streamId,log);if(ev.type==='turn/end')ends.add(row.streamId);});
 const open=async(group)=>{const {sessionId}=await rpc('session/create',{sessionId:randomUUID(),cwd:workspace});
   const r=await post('/mobile/providers',{});assert.equal(r.status,200);
   await rpc('session/selectModel',{sessionId,provider:'fixture',model:'studio-local'});
   if(group)assert.equal((await op('squad-lock',{sessionId})).locked,true);
   await settings(sessionId,group?'read-only':'workspace-write',group?'chat':'standard');
   ws.send(JSON.stringify({type:'open',streamId:sessionId,endpoint:'session/follow',payload:{args:{request:{address:{kind:'session',sessionId},assistantStream:false}}}}));return sessionId;};
 const direct=await open(false);const member=await open(true);
 assert.equal(await permit(direct,'audio_master_status'),true);
 assert.equal(await permit(direct,'audio_master_switch_profile'),true);
 assert.equal(await permit(member,'audio_master_status'),false);
 assert.equal(await permit(direct,'unlisted'),false);
 const catalog=await control('list');const draft=structuredClone(catalog.templates[0]);draft.capabilities={files:'off',network:'off',device:'off',mcp:'off',plugins:'read'};
 const {profile:safe}=await control('save',{profile:draft,expected:0});const persona=await open(false);await control('bind',{id:safe.id,sessionId:persona});
 assert.equal(await permit(persona,'audio_master_status'),true);assert.equal(await permit(persona,'audio_master_switch_profile'),false);
 const invalid=await post('/mobile/control',{action:'studio-card-permission',request:{sessionId:persona,tool:'shell',command:'dummy'}});assert.deepEqual(await invalid.json(),{allowed:false});
 await settings(direct,'read-only');assert.equal(await permit(direct,'audio_master_switch_profile'),false);
 for(const id of [direct,member]){
   await rpc('session/prompt',{sessionId:id,requestId:randomUUID(),mode:'queue',content:[{type:'text',text:'请生成交互式 KPI 看板，用 render_interactive_ui 展示结果。'}]});
   for(let i=0;i<240&&!ends.has(id);i++)await delay(50);
   assert.ok(ends.has(id),'turn did not finish');
   const call=logsBySession.get(id).find(e=>e.type==='tool/call'&&e.data.name==='render_interactive_ui');assert.ok(call,'no durable card, offered tools='+requests.at(-1)?.tools?.map(t=>t.function.name));
   const receipt=callbacks.find(c=>c.sessionId===id);assert.ok(receipt,'no kernel→Android callback');
   assert.equal(receipt.turn,call.data.turn);assert.equal(receipt.seq,call.seq);assert.equal(receipt.callId,call.data.callId);
   assert.equal(receipt.spec.widgets[0].type,'kpi_strip');
 }
 assert.equal(callbacks.length,2);assert.equal(callbacks[0].callId,callbacks[1].callId);assert.notEqual(callbacks[0].sessionId,callbacks[1].sessionId);
});
