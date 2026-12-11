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
test('Studio owner card -> fresh DSH turn -> actual model request contains compiled role; profile-only mask, A/B and private/group isolation', {timeout:60000},async t=>{
 const root=await mkdtemp(join(tmpdir(),'hh-studio-owner-entry-')),workspace=join(root,'workspace');await mkdir(workspace);
 const key=randomBytes(24).toString('hex');let ready;const up=new Promise(resolve=>ready=resolve);const requests=[];
 const bridge=createServer(async(req,res)=>{try{
   let input='';for await(const part of req)input+=part;const b=JSON.parse(input||'{}');const base='http://127.0.0.1:'+bridge.address().port;
   if(req.url==='/v1/chat/completions'){
     requests.push(b);const frame=(delta,finish_reason)=>'data: '+JSON.stringify({id:'studio-fixture-reply',object:'chat.completion.chunk',created:1,model:b.model,choices:[{index:0,delta,finish_reason}]})+'\n\n';
     res.writeHead(200,{'Content-Type':'text/event-stream'}).end(frame({role:'assistant',content:'本地回执完成。'},null)+frame({},'stop')+'data: [DONE]\n\n');return;
   }
   if(req.headers.authorization!=='Bearer '+key){res.writeHead(401).end();return;}
   let reply={};if(req.url==='/providers')reply=[{id:'fixture',type:'openai-compatible',baseURL:base+'/v1',apiKey:'KEY_FIXTURE',models:['studio-local'],metadata:{models:[{id:'studio-local',maxOutput:4096,reasoning:false}]}}];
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
 assert.equal((await post('/mobile/control',{action:'custom-ai',request:{op:'list'}},false)).status,403);
 const initial=await control('list');assert.equal(initial.templates.length,3);assert.deepEqual(initial.profiles,[]);
 const draft=structuredClone(initial.templates[1]);draft.name='回归审阅员';draft.layers[0].text='STUDIO_ROLE_MARKER';draft.memory='private';draft.capabilities={files:'off',network:'off',device:'off',mcp:'off',plugins:'off'};draft.outputCap=253;draft.reasoning='off';draft.primary={providerId:'fixture',modelId:'studio-local'};
 const {profile:p}=await control('save',{profile:draft,expected:0});await control('set_memory',{id:p.id,text:'PRIVATE_ROLE_MEM_486'});assert.equal(p.version,1);
 ws=new WebSocket(base.replace('http','ws')+'/api/remote.mux',{headers:{Cookie:cookie}});await once(ws,'open');
 const ends=new Set();ws.on('message',buf=>{const row=JSON.parse(buf.toString());if(row.value?.event?.type==='turn/end')ends.add(row.streamId);});
 const open=async()=>{const {sessionId}=await rpc('session/create',{cwd:workspace});await rpc('session/selectModel',{sessionId,provider:'fixture',model:'studio-local'});ws.send(JSON.stringify({type:'open',streamId:sessionId,endpoint:'session/follow',payload:{args:{request:{address:{kind:'session',sessionId},assistantStream:false}}}}));return sessionId;};
 const turn=async(sid,marker)=>{ends.delete(sid);await rpc('session/prompt',{sessionId:sid,requestId:randomUUID(),mode:'queue',content:[{type:'text',text:marker}]});for(let i=0;i<240&&!ends.has(sid);i++)await delay(50);assert.ok(ends.has(sid),'turn did not finish: '+logs);const hit=requests.find(row=>row.messages?.some(m=>m.role==='user'&&JSON.stringify(m.content).includes(marker)));assert.ok(hit,'No actual model-facing input');return hit;};
 const single=await open();await control('bind',{id:p.id,sessionId:single});const main=await turn(single,'STUDIO_SINGLE_INPUT');
 const sys=row=>row.messages.filter(m=>m.role==='system'||m.role==='developer').map(m=>JSON.stringify(m.content)).join(' ');
 assert.match(sys(main),/STUDIO_ROLE_MARKER/);assert.match(sys(main),/PRIVATE_ROLE_MEM_486/);assert.equal((main.tools??[]).length,0);
 const cap=main.max_completion_tokens??main.max_tokens;assert.equal(cap,253,'profile output cap reaches the actual local provider');
 const second=structuredClone(initial.templates[0]);second.layers[0].text='ONLY_THIS_TURN_MARKER';second.capabilities=draft.capabilities;
 const {profile:onceProfile}=await control('save',{profile:second,expected:0});const canceled=await control('bind',{id:onceProfile.id,sessionId:single,once:true});
 assert.equal((await control('cancel_once',{sessionId:single,bindingToken:'mismatch'})).ok,false);
 assert.equal((await control('cancel_once',{sessionId:single,bindingToken:canceled.bindingToken})).ok,true);
 await control('bind',{id:onceProfile.id,sessionId:single,once:true});const called=await turn(single,'STUDIO_ONCE_INPUT');
 assert.match(sys(called),/ONLY_THIS_TURN_MARKER/);assert.doesNotMatch(sys(called),/PRIVATE_ROLE_MEM_486/);
 // Await original turn/end and committed restoration, not a timer-based assumption.
 for(let i=0;i<100&&(await control('for_session',{sessionId:single})).profile?.id!==p.id;i++)await delay(10);
 assert.equal((await control('for_session',{sessionId:single})).profile?.id,p.id);
 const back=await turn(single,'STUDIO_RESTORED_INPUT');assert.match(sys(back),/PRIVATE_ROLE_MEM_486/);assert.doesNotMatch(JSON.stringify(back.messages),/ONLY_THIS_TURN_MARKER/);
 const grp=await open();await control('bind',{id:p.id,sessionId:grp,publicOnly:true});const chat=await turn(grp,'STUDIO_PUBLIC_INPUT');assert.match(JSON.stringify(chat.messages),/STUDIO_ROLE_MARKER/);assert.doesNotMatch(JSON.stringify(chat.messages),/PRIVATE_ROLE_MEM_486/);
 const scheduled=await open();await control('bind',{id:p.id,sessionId:scheduled,background:true});const tick=await turn(scheduled,'STUDIO_SCHEDULED_INPUT');
 assert.match(sys(tick),/STUDIO_ROLE_MARKER/);assert.doesNotMatch(JSON.stringify(tick.messages),/PRIVATE_ROLE_MEM_486/);assert.equal((tick.tools??[]).length,0);
 const trial=await open();const receipt=await control('bind_trial',{sessionId:trial,profile:{...p,name:'沙盒风格',layers:p.layers.map(l=>l.key==='identity'?{...l,text:'TRIAL_DIFFERENT_MARKER'}:l)}});assert.equal(receipt.trial,true);assert.ok(receipt.hiddenTools>1);const sample=await turn(trial,'STUDIO_TRIAL_INPUT');assert.match(JSON.stringify(sample.messages),/TRIAL_DIFFERENT_MARKER/);assert.doesNotMatch(JSON.stringify(sample.messages),/PRIVATE_ROLE_MEM_486/);assert.equal((sample.tools??[]).length,0);
 assert.equal((await control('get',{id:p.id})).profile.name,'回归审阅员');await control('unbind',{sessionId:trial});
 const raw=await readFile(join(root,'home','hoshino','custom-agents',p.id,'profile.json'),'utf8');assert.doesNotMatch(raw,/local-test-credential|PRIVATE_ROLE_MEM_486|TRIAL_DIFFERENT_MARKER/);
});
