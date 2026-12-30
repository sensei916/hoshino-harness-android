import {wireText} from './wire-text.mjs';
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {spawn} from 'node:child_process';
import {mkdtemp,mkdir,writeFile,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join,resolve} from 'node:path';
import {once} from 'node:events';
import {setTimeout as delay} from 'node:timers/promises';
import WebSocket from 'ws';

const png='iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAACXBIWXMAAAPoAAAD6AG1e1JrAAAAEklEQVQImWP479Lx36WDAUIBADQeBy315dPAAAAAAElFTkSuQmCC';
const text=text=>({type:'text',text});
const image={type:'image',name:'local-pixel.png',mediaType:'image/png',data:png};

test('original DSH phase routing preserves attachment content, tool images and explicit model effort', {timeout:40000}, async t=>{
  const root=await mkdtemp(join(tmpdir(),'hoshino-phase-media-'));
  const workspace=join(root,'workspace');
  await mkdir(workspace);
  await writeFile(join(workspace,'fixture.txt'),'A local test file.');
  await writeFile(join(workspace,'fixture.png'),Buffer.from(png,'base64'));
  const requests=[];
  let steerHold;
  const held=new Promise(resolve=>steerHold=resolve);
  let steerArrival;
  const arrived=new Promise(resolve=>steerArrival=resolve);
  let signalReady;
  const ready=new Promise(resolve=>signalReady=resolve);
  const server=createServer(async(req,res)=>{
    try{
      let raw='';
      for await(const chunk of req)raw+=chunk;
      const body=JSON.parse(raw||'{}');
      if(req.url==='/v1/chat/completions'||req.url==='/phase/v1/chat/completions'){
        requests.push({...body,endpoint:req.url,authorization:req.headers.authorization});
        const part=(delta,finish_reason)=>'data: '+JSON.stringify({id:'fixture',object:'chat.completion.chunk',created:1,model:body.model,choices:[{index:0,delta,finish_reason}]})+'\n\n';
        const firstSteer=body.messages.some(row=>row.role==='user'&&wireText(row)==='Build a steer fixture.')&&body.model==='phase-vision';
        if(firstSteer){
          steerArrival();
          await held;
        }
        const firstRead=body.messages.some(row=>row.role==='user'&&wireText(row)==='Build from the workspace fixture image.')&&
          !body.messages.some(row=>row.role==='tool'&&row.tool_call_id==='call_image_fixture');
        const tool_args=firstRead?{name:'read_image',arguments:'{"file_path":"fixture.png"}'}:{name:'file_fingerprint',arguments:'{"file_path":"fixture.txt"}'};
        const tool_calls=[{index:0,id:firstRead?'call_image_fixture':'call_steer_fixture',type:'function',function:tool_args}];
        return res.writeHead(200,{'Content-Type':'text/event-stream'}).end(
          part(firstSteer||firstRead?{role:'assistant',tool_calls}:{role:'assistant',content:'Fixture complete.'},null)+part({},firstSteer||firstRead?'tool_calls':'stop')+'data: [DONE]\n\n');
      }
      if(req.headers.authorization!=='Bearer phase-media-callback')return res.writeHead(401).end();
      let result={};
      if(req.url==='/providers')result=[{
        id:'fixture',type:'openai-compatible',baseURL:`http://127.0.0.1:${server.address().port}/v1`,apiKey:'KEY_FIXTURE',
        models:['chosen-vision','phase-text','chosen-reasoning'],
        metadata:{models:[
          {id:'chosen-vision',vision:true,maxOutput:4096},
          {id:'phase-text',vision:false,maxOutput:4096},
          {id:'chosen-reasoning',reasoning:true,reasoningLevels:['low','high'],maxOutput:4096},
        ]},
      },{
        id:'fixture-vision',type:'openai-compatible',baseURL:`http://127.0.0.1:${server.address().port}/phase/v1`,apiKey:'KEY_PHASE_VISION',
        models:['phase-vision'],metadata:{models:[{id:'phase-vision',vision:true,maxOutput:4096}]},
      }];
      if(req.url==='/credential')result={value:body.ref==='KEY_PHASE_VISION'?'test-phase-key':'test-key',source:'fixture'};
      if(req.url==='/ready')signalReady(body);
      return res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(result));
    }catch(error){res.destroy(error);}
  });
  server.listen(0,'127.0.0.1');await once(server,'listening');
  const child=spawn(process.execPath,['dist/node-host/src/main.js'],{cwd:resolve('.'),stdio:['pipe','pipe','pipe']});
  let logs='';
  child.stdout.on('data',b=>logs+=b);child.stderr.on('data',b=>logs+=b);
  child.stdin.end(JSON.stringify({callbackPort:server.address().port,callbackToken:'phase-media-callback',workspace,home:join(root,'home')})+'\n');
  let ws;
  t.after(async()=>{
    steerHold();
    ws?.terminate();
    if(child.exitCode===null&&child.signalCode===null){const ended=once(child,'exit');child.kill();await ended;}
    server.closeAllConnections();await new Promise(resolve=>server.close(resolve));
    await rm(root,{recursive:true,force:true});
  });
  const info=await Promise.race([ready,once(child,'exit').then(()=>{throw Error(logs);}),
    delay(18000,undefined,{ref:false}).then(()=>{throw Error('Kernel readiness: '+logs);})]);
  const base='http://127.0.0.1:'+info.port;
  const cookie=(await fetch(base+'/mobile/connect?token='+info.token,{redirect:'manual'})).headers.get('set-cookie').split(';')[0];
  const post=async(path,body)=>{
    const response=await fetch(base+path,{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify(body)});
    assert.equal(response.status,200,await response.clone().text());
    return response.json();
  };
  const rpc=async(method,request)=>{
    const {result}=await post('/api/'+method,{type:'client-request',rpcId:crypto.randomUUID(),method,payload:{args:{request}}});
    assert.equal(result.ok,true,JSON.stringify({result,logs}));return result.value;
  };
  const phase=async modelId=>post('/mobile/control',{action:'m2',request:{operation:'config',name:'routing.json',value:{phases:{artifact:{providerId:modelId==='phase-vision'?'fixture-vision':'fixture',modelId}}}}});
  ws=new WebSocket(base.replace('http','ws')+'/api/remote.mux',{headers:{Cookie:cookie}});
  await once(ws,'open');
  const events=[];
  ws.on('message',buf=>{const row=JSON.parse(buf.toString());if(row.value?.event)events.push({stream:row.streamId,event:row.value.event});});
  const open=async(model,reasoningEffort)=>{
    const {sessionId}=await rpc('session/create',{cwd:workspace});
    await rpc('session/selectModel',{sessionId,provider:'fixture',model,reasoningEffort});
    ws.send(JSON.stringify({type:'open',streamId:sessionId,endpoint:'session/follow',payload:{args:{request:{address:{kind:'session',sessionId},assistantStream:false}}}}));
    return sessionId;
  };
  const prompt=async(sessionId,content,{beforeFinish,calls=1}={})=>{
    const start=events.length;
    const requestsBefore=requests.length;
    await rpc('session/prompt',{sessionId,requestId:crypto.randomUUID(),mode:'queue',content});
    await beforeFinish?.();
    const recent=()=>events.slice(start).filter(row=>row.stream===sessionId).map(row=>row.event);
    for(let i=0;i<220&&!recent().some(e=>e.type==='turn/end');i++)await delay(50);
    const done=recent().find(e=>e.type==='turn/end');
    assert.equal(done?.data.reason.kind,'completed',JSON.stringify({recent:recent().slice(-5),logs}).slice(-5000));
    assert.equal(requests.length-requestsBefore,calls,'no hidden model requests');
    return { wire:requests.at(-1), events:recent() };
  };
  await phase('phase-text');
  const withImage=await open('chosen-vision');
  const attached=await prompt(withImage,[text('Build from this image.'),image]);
  assert.equal(attached.wire.model,'chosen-vision','image turn must not be rerouted into the incompatible text phase');
  assert.ok(attached.wire.messages.some(row=>Array.isArray(row.content)&&row.content.some(part=>part.type==='image_url')));
  const history=await prompt(withImage,[text('Build from the image above.')]);
  assert.equal(history.wire.model,'chosen-vision','retained image history still belongs to the selected route');

  const visionWithoutMedia=await open('chosen-vision');
  const staysCompatible=await prompt(visionWithoutMedia,[text('Build text while preserving image admission.')]);
  assert.equal(staysCompatible.wire.model,'chosen-vision','keep visual steering available before any image is submitted');

  await phase('phase-vision');
  const noAttachment=await open('chosen-vision');
  const ordinary=await prompt(noAttachment,[text('Build an ordinary text sample.')]);
  assert.equal(ordinary.wire.model,'phase-vision','attachment-free phase selection is still enabled');
  const after=await prompt(noAttachment,[text('hello')]);
  assert.equal(after.wire.model,'chosen-vision','the original selection is restored after a phase turn');

  const steered=await open('chosen-vision');
  const startSteer=requests.length;
  const latePicture=await prompt(steered,[text('Build a steer fixture.')],{
    calls:2,
    beforeFinish:async()=>{
      try {
        await Promise.race([arrived,delay(8000,undefined,{ref:false}).then(()=>{throw Error('Fixture model was never reached: '+logs);})]);
        await rpc('session/prompt',{sessionId:steered,requestId:crypto.randomUUID(),mode:'steer',content:[text('Use this image.'),image]});
      } finally { steerHold(); }
    },
  });
  assert.deepEqual(requests.slice(startSteer).map(request=>request.model),['phase-vision','chosen-vision']);
  assert.ok(latePicture.wire.messages.some(row=>Array.isArray(row.content)&&row.content.some(part=>part.type==='image_url')));

  const withToolImage=await open('chosen-vision');
  const toolStart=requests.length;
  const toolImage=await prompt(withToolImage,[text('Build from the workspace fixture image.')],{calls:2});
  const result=toolImage.events.filter(e=>e.type==='tool/result');
  assert.equal(result.length,1,'one tool call, no replay');
  assert.ok(result[0].data.message.content.some(part=>part.type==='image'),'actual DSH read_image returned a durable attachment');
  assert.deepEqual(requests.slice(toolStart).map(request=>request.model),['phase-vision','chosen-vision'],
    'the configured alternate plans from text, but only the chosen vision model receives the tool image');
  const hasWireImage=wire=>wire.messages.some(row=>Array.isArray(row.content)&&row.content.some(part=>part.type==='image_url'));
  assert.equal(requests[toolStart].endpoint,'/phase/v1/chat/completions');
  assert.equal(requests[toolStart].authorization,'Bearer test-phase-key');
  assert.equal(hasWireImage(requests[toolStart]),false);
  assert.equal(toolImage.wire.endpoint,'/v1/chat/completions');
  assert.equal(toolImage.wire.authorization,'Bearer test-key');
  assert.ok(hasWireImage(toolImage.wire));

  const textPrimary=await open('phase-text');
  const textStart=requests.length;
  const alternateOnly=await prompt(textPrimary,[text('Build from the workspace fixture image.')],{calls:2});
  assert.deepEqual(requests.slice(textStart).map(request=>request.model),['phase-vision','phase-vision'],
    'a genuinely text-only primary cannot receive a generated image');
  assert.ok(hasWireImage(alternateOnly.wire));

  const withEffort=await open('chosen-reasoning','low');
  const reasoning=await prompt(withEffort,[text('Build an answer with my model settings.')]);
  assert.equal(reasoning.wire.model,'chosen-reasoning','explicit effort stays on its exact provider/model');
  assert.ok(reasoning.events.some(e=>e.type==='request/header'&&e.data.header.config.reasoningEffort==='low'));
});
