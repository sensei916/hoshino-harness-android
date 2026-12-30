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

const route='connector__fixture__article';
const text=(value)=>[{type:'text',text:value}];
const json=(res,value,status=200)=>res.writeHead(status,{'Content-Type':'application/json'}).end(JSON.stringify(value));
async function read(req){let data='';for await(const chunk of req)data+=chunk;return JSON.parse(data||'{}');}

test('original DSH composes REST, MCP structured output, local filesystem and native delivery through approval and cancellation', {timeout:75_000}, async t=>{
  const dir=await mkdtemp(join(tmpdir(),'hoshino-workflow-kernel-'));
  const workspace=join(dir,'workspace');
  await mkdir(workspace);
  await writeFile(join(workspace,'page.html'),'<main><h1>Workflow fixture</h1><button id="run">Check</button><output></output><script>document.getElementById("run").onclick=()=>document.querySelector("output").textContent="Verified"</script></main>');
  await writeFile(join(workspace,'preview.png'),Buffer.from([1,2,3]));
  const jpeg=Buffer.from('/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAAIAAgDASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAP/xAAUEAEAAAAAAAAAAAAAAAAAAAAA/8QAFQEBAQAAAAAAAAAAAAAAAAAABQb/xAAUEQEAAAAAAAAAAAAAAAAAAAAA/9oADAMBAAIRAxEAPwC4BRKP/9k=','base64');
  const captures=join(workspace,'web-captures');
  const visionImage=join(captures,'vision-11111111-2222-3333-4444-555555555555.jpg');
  await mkdir(captures);
  await writeFile(visionImage,jpeg);
  const approve=[], mcpCalls=[], render=[], deliver=[], requests=[], visualRequests=[];
  let enabled=true, blockedStarted=false, blockedClosed=false, replayed=false;
  let ready;
  const kernelReady=new Promise(r=>ready=r);
  const server=createServer(async(req,res)=>{
    try{
      const url=new URL(req.url,'http://localhost');
      if(url.pathname==='/article'){
        const name=url.searchParams.get('name');requests.push(name);
        if(name==='wait'){
          blockedStarted=true;
          res.once('close',()=>{blockedClosed=true;});
          return;
        }
        return json(res,name==='huge'?{body:'a'.repeat(26_000)}:{slug:'page'});
      }
      if(url.pathname==='/mcp'){
        if(req.method!=='POST')return res.writeHead(405).end();
        const message=await read(req);
        if(message.id==null)return res.writeHead(202).end();
        let result;
        switch(message.method){
          case 'initialize': result={protocolVersion:message.params.protocolVersion,capabilities:{tools:{}},serverInfo:{name:'workflow-fixture',version:'1'}};break;
          case 'tools/list': result={tools:[{name:'pick',inputSchema:{type:'object',required:['slug'],properties:{slug:{type:'string'}}}}]};break;
          case 'tools/call':
            mcpCalls.push(message.params.arguments.slug);
            result={content:text('Friendly text without a field reference'),structuredContent:{file:message.params.arguments.slug+'.html'}};
            break;
          default:return json(res,{jsonrpc:'2.0',id:message.id,error:{code:-32601,message:'Unknown method'}});
        }
        return json(res,{jsonrpc:'2.0',id:message.id,result});
      }
      if(url.pathname==='/v1/chat/completions'){
        const body=await read(req);
        const visual=body.messages.findLastIndex(m=>m.role==='user'&&JSON.stringify(m.content).includes('VISUAL_SMOKE'));
        if(visual>=0){
          visualRequests.push(body);
          const hasResult=body.messages.slice(visual+1).some(m=>m.role==='tool'&&m.tool_call_id==='call_visual');
          const data=hasResult?{content:'Visual result received.'}:{tool_calls:[{
            index:0,id:'call_visual',type:'function',function:{name:'inspect_render',arguments:JSON.stringify({path:'page.html',responsive:true,vision:true,deliver_preview:false,verify_click_id:'run',verify_text:'Verified'})},
          }]};
          const format=(delta,finish)=>'data: '+JSON.stringify({id:'fixture',object:'chat.completion.chunk',created:1,model:body.model,choices:[{index:0,delta,finish_reason:finish}]})+'\n\n';
          res.writeHead(200,{'Content-Type':'text/event-stream'});
          return res.end(format({role:'assistant',...data},null)+format({},hasResult?'stop':'tool_calls')+'data: [DONE]\n\n');
        }
        const last=body.messages.toReversed().filter(m=>m.role==='user').map(wireText).find(text=>/^workflow (normal|huge|wait)$/.test(text));
        const hasResult=body.messages.at(-1)?.role==='tool';
        if(hasResult&&body.messages.some(m=>m.tool_calls?.some(call=>call.extra_content?.google?.thought_signature==='SIG_WORKFLOW')))
          replayed=true;
        const data=hasResult?{content:'Workflow result received.'}:{tool_calls:[{
          index:0,id:'call_workflow',type:'function',extra_content:{google:{thought_signature:'SIG_WORKFLOW'}},function:{name:'m3_workflow_run',arguments:JSON.stringify({id:'chain',input:{name:last?.split(' ')[1]??'normal'}})},
        }]};
        const format=(delta,finish)=>'data: '+JSON.stringify({id:'fixture',object:'chat.completion.chunk',created:1,model:body.model,choices:[{index:0,delta,finish_reason:finish}]})+'\n\n';
        res.writeHead(200,{'Content-Type':'text/event-stream'});
        return res.end(format({role:'assistant',...data},null)+format({},hasResult?'stop':'tool_calls')+'data: [DONE]\n\n');
      }
      if(req.headers.authorization!=='Bearer test-callback')return res.writeHead(401).end();
      const body=await read(req);
      let response={};
      const origin='http://127.0.0.1:'+server.address().port;
      if(url.pathname==='/providers')response=[{id:'compat',type:'openai-compatible',baseURL:origin+'/v1/chat/completions',apiKey:'KEY_FIXTURE',models:['gemini-fixture','visual-fixture','text-fixture'],metadata:{models:[{id:'visual-fixture',vision:true},{id:'text-fixture',vision:false}]}}];
      if(url.pathname==='/credential')response={value:'test-memory-only',source:'fixture'};
      if(url.pathname==='/connector-store')response=body.op==='auth'?{kind:'none'}:{items:[{
        id:'fixture',title:'Workflow fixture',base:origin,endpoints:[{id:'article',method:'GET',path:'/article',query:['name']}],
      }]};
      if(url.pathname==='/mcp-config')response={mcpServers:{fixture:{url:origin+'/mcp',type:'http',trusted:false}}};
      if(url.pathname==='/approve'){
        approve.push(body.tool);response={approved:enabled||body.tool!==route,remember:false};
      }
      if(url.pathname==='/bridge-v1'&&body.action==='web.inspect'){
        render.push(body.request);
        // Simulate the trusted Android renderer in this Node-only end-to-end test.
        const view=cssWidth=>({screenshot:join(workspace,'preview.png'),cssWidth,findings:[],consoleErrors:0,blockedRequests:0,
          localInteraction:body.request.verify_click_id==='run'&&body.request.verify_text==='Verified'});
        response={views:{phone:{...view(390),...(body.request.vision ? {visionImage,visionBytes:jpeg.length} : {})},desktop:view(1280)}};
      }
      if(url.pathname==='/bridge-v1'&&body.action==='file.deliver'){
        deliver.push(body.request);response={ok:true};
      }
      if(url.pathname==='/ready')ready(body);
      return json(res,response);
    }catch(error){res.destroy(error);}
  });
  server.listen(0,'127.0.0.1');await once(server,'listening');
  const child=spawn(process.execPath,['dist/node-host/src/main.js'],{cwd:resolve('.'),stdio:['pipe','pipe','pipe']});
  let logs='';
  child.stdout.on('data',b=>logs+=b);child.stderr.on('data',b=>logs+=b);
  child.stdin.end(JSON.stringify({callbackPort:server.address().port,callbackToken:'test-callback',workspace,home:join(dir,'home')})+'\n');
  let ws;
  t.after(async()=>{
    ws?.terminate();
    if(child.exitCode===null&&child.signalCode===null){const ended=once(child,'exit');child.kill();await ended;}
    server.closeAllConnections();await new Promise(r=>server.close(r));
    await rm(dir,{recursive:true,force:true});
  });
  const info=await Promise.race([kernelReady,once(child,'exit').then(()=>{throw Error(logs);}),
    delay(20_000,undefined,{ref:false}).then(()=>{throw Error('Readiness timeout: '+logs);})]);
  const base='http://127.0.0.1:'+info.port;
  const cookie=(await fetch(base+'/mobile/connect?token='+info.token,{redirect:'manual'})).headers.get('set-cookie').split(';')[0];
  const post=async(path,body)=>{
    const res=await fetch(base+path,{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify(body)});
    assert.equal(res.status,200,await res.clone().text());return res.json();
  };
  const rpc=async(method,request)=>{
    const {result}=await post('/api/'+method,{type:'client-request',rpcId:crypto.randomUUID(),method,payload:{args:{request}}});
    assert.equal(result.ok,true,JSON.stringify(result));return result.value;
  };
  const flow=request=>post('/mobile/control',{action:'workflows',request});
  await flow({op:'save',workflow:{id:'chain',title:'REST and MCP preview',steps:[
    {id:'rest',tool:route,args:{query:{name:'${input.name}'}}},
    {id:'remote',tool:'mcp__fixture__pick',args:{slug:'${rest.data.slug}'}},
    {id:'file',tool:'file_fingerprint',args:{file_path:'${remote.file}'}},
    {id:'shot',tool:'inspect_render',args:{path:'${file.artifact.path}',responsive:true}},
    {id:'send',tool:'deliver_file',args:{path:'${shot.views.phone.artifact.path}',name:'Preview.png'}},
  ]}});
  await post('/mobile/control',{action:'m2',request:{operation:'connectors',op:'reload'}});
  await post('/mobile/control',{action:'m2',request:{operation:'mcp',op:'reload'}});
  const {sessionId}=await rpc('session/create',{cwd:workspace});
  await post('/mobile/control',{action:'m2',request:{operation:'approval-mode',sessionId,scope:'session',mode:'manual'}});
  await rpc('session/selectModel',{sessionId,provider:'compat',model:'gemini-fixture'});
  ws=new WebSocket(base.replace('http','ws')+'/api/remote.mux',{headers:{Cookie:cookie}});
  await once(ws,'open');
  const events=[];
  ws.on('message',buf=>{const row=JSON.parse(buf.toString());if(row.value?.event)events.push(row.value.event);});
  ws.send(JSON.stringify({type:'open',streamId:'follow',endpoint:'session/follow',payload:{args:{request:{address:{kind:'session',sessionId},assistantStream:false}}}}));
  const until=async fn=>{for(let i=0;i<240;i++){const value=await fn();if(value)return value;await delay(50);}throw Error(JSON.stringify({events,logs}).slice(-11000));};
  await until(async()=>{const result=await post('/mobile/control',{action:'m2',request:{operation:'mcp',op:'status'}});return result.servers?.some(row=>row.name==='fixture'&&row.status==='connected');});
  const start=name=>rpc('session/prompt',{sessionId,requestId:crypto.randomUUID(),mode:'queue',content:text('workflow '+name)});
  const finish=from=>until(()=>events.slice(from).find(e=>e.type==='turn/end'));
  const result=async()=> (await flow({op:'list'})).runs[0];
  const run=async(name)=>{const from=events.length;await start(name);await finish(from);return result();};

  enabled=false;
  assert.equal((await run('normal')).state,'stopped');
  assert.ok(approve.includes(route),'connector approval must be requested');
  assert.deepEqual(requests,[],'denial must prevent the HTTP request');
  assert.deepEqual(mcpCalls,[]);

  enabled=true;
  const before=events.length;
  const done=await run('normal');
  assert.equal(done.state,'completed',JSON.stringify({done,events:events.slice(before),logs}));
  assert.deepEqual(done.steps.map(s=>s.ok),[true,true,true,true,true]);
  assert.deepEqual(mcpCalls,['page']);
  assert.ok(approve.includes('mcp__fixture__pick'),'untrusted MCP must still ask');
  assert.equal(render[0].path,join(workspace,'page.html'));
  assert.equal(render[0].deliver_preview,false);
  assert.equal(deliver.length,1);
  const outer=events.slice(before).find(e=>e.type==='tool/call'&&e.data.name==='m3_workflow_run');
  assert.equal(deliver[0].callId,outer.data.callId,'file card belongs to the visible workflow call');
  assert.ok(replayed,'the actual DSH provider request must preserve the Gemini tool signature on the next step');

  const huge=await run('huge');
  assert.equal(huge.state,'stopped');
  assert.deepEqual(huge.steps.map(s=>s.ok),[false]);
  assert.deepEqual(mcpCalls,['page'],'truncated connector output never reaches downstream');
  const c=events.length;
  await start('wait');
  await until(()=>blockedStarted);
  await rpc('session/cancel',{sessionId});
  assert.equal((await finish(c)).data.reason.kind,'aborted');
  await until(()=>blockedClosed);
  assert.equal((await result()).state,'cancelled');
  assert.deepEqual(mcpCalls,['page'],'cancellation must stop the chain');
  assert.equal(deliver.length,1);

  for(const model of ['visual-fixture','text-fixture']){
    const startAt=events.length;
    const requestAt=visualRequests.length;
    await rpc('session/selectModel',{sessionId,provider:'compat',model});
    await rpc('session/prompt',{sessionId,requestId:crypto.randomUUID(),mode:'queue',content:text('创建适合手机的 HTML 和 SVG 动画 page.html VISUAL_SMOKE')});
    assert.equal((await finish(startAt)).data.reason.kind,'completed');
    const calls=visualRequests.slice(requestAt);
    // This fixture inspects a pre-existing page and never supplies a new build or proof.
    // One tool pass (2 requests), exactly 3 repair turns and a truthful stop, no planning call.
    assert.equal(calls.length,6);
    const followups=calls.slice(2).map(c=>wireText(c.messages.at(-1)));
    for(let i=0;i<3;i++)assert.ok(followups[i].startsWith(`交付拦截 ${i+1}/3。`));
    assert.match(followups[3],/^交付未通过，停止自动重试/);
    assert.ok(calls[0].tools.some(x=>x.function?.name==='inspect_render'));
    assert.ok(calls[0].tools.some(x=>x.function?.name==='deliver_file'));
    assert.match(JSON.stringify(calls[0].messages),/visual web deliverable/);
    const receipt=calls[1].messages.find(m=>m.role==='tool'&&m.tool_call_id==='call_visual');
    assert.ok(receipt,'tool text receipt not lost');
    const latest=calls[1].messages.findLastIndex(m=>m.role==='user'&&JSON.stringify(m.content).includes('VISUAL_SMOKE'));
    const wire=JSON.stringify(calls[1].messages.slice(latest+1));
    assert.equal(wire.includes(jpeg.toString('base64')),model==='visual-fixture','actual image bytes, not the JPEG path');
    assert.equal(render.at(-1).vision,model==='visual-fixture');
  }
  assert.equal(deliver.length,1,'visual self-check did not create extra delivery cards');
});
