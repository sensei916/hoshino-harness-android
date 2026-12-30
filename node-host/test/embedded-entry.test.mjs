import test from 'node:test';
import {currentIdentity} from '../dist/node-host/src/runtime-identity.js';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {spawn} from 'node:child_process';
import {mkdtemp,rm,mkdir,readdir} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {once} from 'node:events';
import {randomUUID} from 'node:crypto';
import WebSocket from 'ws';
const listen=async s=>{s.listen(0,'127.0.0.1');await once(s,'listening');return s.address().port;};
const input=async req=>{let raw='';for await(const b of req)raw+=b;return JSON.parse(raw||'{}');};
test('Android handshake → auto fusion → Codex v2 → Android MCP tool → DSH follow',{timeout:90000,skip:!process.env.M4_TEST_CODEX},async t=>{
  const root=await mkdtemp(join(tmpdir(),'m4-user-')),workspace=join(root,'workspace');
  await mkdir(workspace);const emptyProject=join(workspace,'blank');await mkdir(emptyProject);
  let stamped=0;
  let device=0,requests=0,exposed=false,credCalls=0;
  const provider=createServer(async(req,res)=>{
    const r=await input(req);requests++;
    if(r.instructions?.includes(currentIdentity().statement))stamped++;
    if(requests>5){res.writeHead(400).end();return;}
    const ns=r.tools?.find(x=>x.name==='mcp__hoshino_native');
    const tool=ns?.tools.find(t=>t.name==='get_device_info');
    if(tool)exposed=true;
    const fn=tool&&!device;
    const content=requests<=2?'M4_ENTRY_OK':JSON.stringify({findings:[],overall_correctness:'patch is correct',overall_explanation:'M4_REVIEW_OK',overall_confidence_score:0.94});
    const item=fn?{type:'function_call',name:'get_device_info',namespace:ns.name,id:'fc_1',call_id:'call_1',arguments:'{}',status:'completed'}:
      {type:'message',id:'msg_1',role:'assistant',content:[{type:'output_text',text:content,annotations:[]}],status:'completed'};
    const response={id:'resp_'+requests,object:'response',status:'in_progress',model:r.model,output:[]};
    res.writeHead(200,{'Content-Type':'text/event-stream'});
    const send=(type,fields)=>res.write('event: '+type+'\ndata: '+JSON.stringify({type,...fields})+'\n\n');
    send('response.created',{response});
    send('response.output_item.added',{output_index:0,item:fn?{...item,arguments:''}:{...item,content:[]}});
    if(!fn)send('response.output_text.delta',{item_id:item.id,output_index:0,content_index:0,delta:content});
    send('response.output_item.done',{item,output_index:0});
    send('response.completed',{response:{...response,output:[item],status:'completed',usage:{input_tokens:41,output_tokens:2,total_tokens:43}}});
    res.end('data: [DONE]\n\n');
  });
  const port=await listen(provider);
  const secret=randomUUID(),key=randomUUID();
  let ready;
  const started=new Promise(r=>{ready=r;});
  const callback=createServer(async(req,res)=>{
    if(req.headers.authorization!=='Bearer '+secret){res.writeHead(401).end();return;}
    const b=await input(req);let v={};
    if(req.url==='/providers')v=[{type:'openai-responses',id:'local',models:['gpt-5.4'],apiKey:'FIXTURE_REF',baseURL:'http://127.0.0.1:'+port+'/v1'}];
    if(req.url==='/credential'){v={value:key};credCalls++;}
    if(req.url==='/approve')v={approved:true};
    if(req.url==='/device-info'){device++;v={model:'M4 TEST',battery:88,os:'fixture'};}
    if(req.url==='/ready')ready(b);
    res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(v));
  });
  const callbackPort=await listen(callback);
  const child=spawn(process.execPath,['dist/node-host/src/main.js'],{env:{...process.env,HOSHINO_CODEX_BIN:process.env.M4_TEST_CODEX},stdio:['pipe','pipe','pipe']});
  let leaked=false,ws;
  for(const out of [child.stdout,child.stderr])out.on('data',buf=>{if(buf.includes(secret)||buf.includes(key))leaked=true;});
  child.stdin.end(JSON.stringify({callbackPort,callbackToken:secret,workspace,home:join(root,'home')})+'\n');
  t.after(async()=>{
    ws?.terminate();if(child.exitCode===null){child.kill();await once(child,'exit');}
    for(const s of [callback,provider]){s.closeAllConnections();s.close();}
    await rm(root,{recursive:true,force:true,maxRetries:4});
  });
  const info=await Promise.race([started,once(child,'exit').then(()=>{throw Error('Kernel failed to boot');})]);
  const base='http://127.0.0.1:'+info.port;
  const exchange=await fetch(base+'/mobile/connect?token='+info.token,{redirect:'manual'});
  const cookie=exchange.headers.get('set-cookie').split(';')[0];
  const post=async(path,obj)=>{
    const r=await fetch(base+path,{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify(obj)});
    const data=await r.json();assert.equal(r.status,200,JSON.stringify(data));return data;
  };
  const rpc=async(method,request)=>{
    const {result}=await post('/api/'+method,{type:'client-request',rpcId:randomUUID(),method,payload:{args:{request}}});
    assert.equal(result.ok,true,JSON.stringify(result.error));return result.value;
  };
  const {sessionId}=await rpc('session/create',{cwd:emptyProject});
  const control=(action,request)=>post('/mobile/control',{action,request:{sessionId,...request}});
  const doctor=await control('m2',{operation:'doctor'});
  assert.deepEqual(doctor.inactivePlugins,[]);
  console.log('self_doctor',doctor.kernel,'inactivePlugins',doctor.inactivePlugins.length);
  await control('session-options',{mode:'standard',tier:'read-only'});
  await rpc('session/selectModel',{sessionId,model:'gpt-5.4',provider:'local'});
  assert.equal((await control('m4',{op:'status'})).choice,'auto');
  ws=new WebSocket(base.replace('http','ws')+'/api/remote.mux',{headers:{Cookie:cookie}});
  await once(ws,'open');
  const events=[];let done;
  const result=new Promise(r=>done=r);
  ws.on('message',b=>{const event=JSON.parse(b).value?.event;if(event)events.push(event);if(event?.type==='turn/end')done(event);});
  ws.send(JSON.stringify({type:'open',streamId:'follow',endpoint:'session/follow',payload:{args:{request:{address:{kind:'session',sessionId}}}}}));
  await rpc('session/prompt',{sessionId,requestId:randomUUID(),mode:'queue',content:[{type:'text',text:'请调试这个项目并读取设备信息'}]});
  const end=await result;
  const status=await control('m4',{op:'status'});
  console.log('Fixture workspace',await readdir(emptyProject));
  console.log('Entry',requests,device,credCalls,exposed,JSON.stringify(status));
  assert.equal(end.data.reason.kind,'completed');
  assert.equal(stamped,requests,'Every Codex request must include the current runtime');
  assert.equal(status.runtime.appVersion,currentIdentity().info.appVersion);
  assert.equal(status.last.core,'codex');
  assert.equal(device,1);assert.ok(exposed);assert.ok(credCalls>=2);
  assert.ok(events.some(x=>x.type==='assistant/message'&&JSON.stringify(x.data).includes('M4_ENTRY_OK')));
  const timeline=await control('m4',{op:'travel',action:'list'});
  console.log('Timeline',JSON.stringify(timeline));
  assert.equal(timeline.items.length,1);
  assert.equal(timeline.items[0].codex,true);
  const split=await control('m4',{op:'travel',action:'fork',seq:timeline.items[0].seq});
  assert.notEqual(split.sessionId,sessionId);
  assert.ok(split.codex&&split.path.startsWith('hoshino-isolated/'));
  console.log('DSH fork + thread/fork',split.codex,'storage mode',split.branch?'git':'copy');
  const state=await control('m4',{op:'dashboard'});
  assert.equal(state.version,'0.180.0');assert.ok(state.lens);
  assert.equal((await control('m4',{op:'preferences',pin:'使用中文',trim:true})).pin,'使用中文');
  const files=await control('m4',{op:'assets'});
  assert.ok(Array.isArray(files.media));
  const pack=await control('m4',{op:'capsule',goal:'继续工作区联调'});
  assert.match(pack.file,/handoffs.*zip$/);
  const review=await control('m4',{op:'review'});
  assert.equal(review.status,'received');assert.equal(review.severe,0);
  assert.match(review.summary,/M4_REVIEW_OK/);
  console.log('review/start returned exitedReviewMode',review.sha256);
  assert.equal(stamped,requests,'Codex review must include the same runtime');
  assert.equal((await control('m4',{op:'select',core:'dsh'})).choice,'dsh');
  assert.equal(leaked,false);
});
