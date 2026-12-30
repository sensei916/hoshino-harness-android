import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {spawn} from 'node:child_process';
import {access,mkdtemp,mkdir,writeFile,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join,resolve} from 'node:path';
import {once} from 'node:events';
import {setTimeout as delay} from 'node:timers/promises';
import WebSocket from 'ws';

const json=(res,value)=>res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(value));
async function read(req){let data='';for await(const chunk of req)data+=chunk;return JSON.parse(data||'{}');}

test('original DSH preserves Gemini prompt, facts, tool output and signed replay on the native wire', {timeout:45000}, async t=>{
  const dir=await mkdtemp(join(tmpdir(),'hoshino-native-gemini-'));
  const workspace=join(dir,'workspace');
  await mkdir(workspace);
  const factId=crypto.randomUUID();
  const facts=['项目: 星野 / café',`校验号: ${factId}`,'量值: -0.375e+2  ±  0.015'];
  const factsPath=join(workspace,'fixture.txt');
  await writeFile(factsPath,facts.join('\n'));
  const systemText='[parity:system]\n保留字面量：火车  🚋、e\u0301、“双空格  标记”\n[/parity:system]';
  const userText='[parity:user]\nRead fixture.txt.  Preserve the sign and exact spacing.\n用户数据：-003.40  /  🪶\n[/parity:user]';
  const expectedToolText=`<path>${factsPath}</path>\n<type>file</type>\n<content>\n${facts.map((line,i)=>`${i+1}: ${line}`).join('\n')}\n\n(End of file - total 3 lines)\n</content>`;
  const expectedReply=`读到：${facts[1]}；${facts[2]}`;
  const model='gemini-2.5-flash';
  const requests=[];
  let redirected=0, shouldRedirect=false;
  const other=createServer((req,res)=>{redirected++;return json(res,{});});
  other.listen(0,'127.0.0.1');await once(other,'listening');
  t.after(()=>new Promise(resolve=>other.close(resolve)));
  let notify;
  const ready=new Promise(resolve=>notify=resolve);
  const server=createServer(async(req,res)=>{
    try {
      const url=new URL(req.url,'http://localhost');
      const body=await read(req);
      if(url.pathname.startsWith('/relay/')){
        requests.push({url:url.href,headers:req.headers,body});
        if(shouldRedirect)return res.writeHead(307,{Location:'http://127.0.0.1:'+other.address().port+'/other-origin'}).end();
        const output=body.contents?.flatMap(row=>row.parts??[]).find(part=>part.functionResponse)?.functionResponse;
        const userPresent=body.contents?.some(row=>row.role==='user'&&row.parts?.some(part=>part.text===userText||part.text?.startsWith(userText+'\n\n')));
        const systemPresent=body.systemInstruction?.parts?.some(part=>part.text?.includes(systemText));
        // Unlike a canned 'ok', require the exact prompt and data before the local model confirms completion.
        const parts=output
          ?[{text:output.response.output===expectedToolText&&userPresent&&systemPresent ? expectedReply : 'Fixture parity mismatch.'}]
          :[{functionCall:{name:'read',args:{file_path:'fixture.txt'}},thoughtSignature:'FIXTURE_THOUGHT_SIGNATURE'}];
        const chunk={candidates:[{content:{role:'model',parts},index:0,finishReason:'STOP'}],usageMetadata:{promptTokenCount:12,candidatesTokenCount:8,totalTokenCount:20},modelVersion:model,responseId:'mock-gemini'};
        res.writeHead(200,{'Content-Type':'text/event-stream'});
        return res.end('data: '+JSON.stringify(chunk)+'\n\n');
      }
      if(req.headers.authorization!=='Bearer test-callback')return res.writeHead(401).end();
      if(url.pathname==='/providers')return json(res,[{id:'google',type:'gemini-native',baseURL:'http://127.0.0.1:'+server.address().port+'/relay/v1beta/models',apiKey:'KEY_GEMINI_FIXTURE',models:[model],metadata:{models:[{id:model,reasoning:true,maxOutput:8192}]}}]);
      if(url.pathname==='/credential')return json(res,{value:body.ref==='KEY_GEMINI_FIXTURE'?'test-key-gemini':'',source:'fixture'});
      if(url.pathname==='/ready')notify(body);
      if(url.pathname==='/approve')return json(res,{approved:true,remember:false});
      return json(res,{});
    } catch(error){res.destroy(error);}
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
    server.closeAllConnections();await new Promise(resolve=>server.close(resolve));
    await rm(dir,{recursive:true,force:true});
  });
  const info=await Promise.race([ready,once(child,'exit').then(()=>{throw Error(logs);}),delay(20000,undefined,{ref:false}).then(()=>{throw Error('Kernel readiness timeout '+logs);})]);
  // No deferred tool registrations should change the prompt assembly mid-fixture.
  const manifest=join(dir,'home','hoshino','self','manifest.json');
  for(let attempt=0;;attempt++){
    try{await access(manifest);break;}catch{if(attempt===100)throw Error('Deferred kernel readiness: '+logs);await delay(100);}
  }
  const base='http://127.0.0.1:'+info.port;
  const cookie=(await fetch(base+'/mobile/connect?token='+info.token,{redirect:'manual'})).headers.get('set-cookie').split(';')[0];
  const config=await fetch(base+'/mobile/control',{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify({
    action:'m2',request:{operation:'config',name:'prompts.json',value:{global:{operation:'append',text:systemText}}},
  })});
  assert.equal(config.status,200,await config.clone().text());
  const rpc=async(method,request)=>{
    const response=await fetch(base+'/api/'+method,{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify({type:'client-request',rpcId:crypto.randomUUID(),method,payload:{args:{request}}})});
    assert.equal(response.status,200,await response.clone().text());
    const {result}=await response.json();
    assert.equal(result.ok,true,JSON.stringify({result,logs}));
    return result.value;
  };
  const {sessionId}=await rpc('session/create',{cwd:workspace});
  await rpc('session/selectModel',{sessionId,provider:'google',model,reasoningEffort:'low'});
  ws=new WebSocket(base.replace('http','ws')+'/api/remote.mux',{headers:{Cookie:cookie}});
  await once(ws,'open');
  const events=[];
  ws.on('message',buf=>{const row=JSON.parse(buf.toString());if(row.value?.event)events.push(row.value.event);});
  ws.send(JSON.stringify({type:'open',streamId:'follow',endpoint:'session/follow',payload:{args:{request:{address:{kind:'session',sessionId},assistantStream:false}}}}));
  await rpc('session/prompt',{sessionId,requestId:crypto.randomUUID(),mode:'queue',content:[{type:'text',text:userText}]});
  for(let i=0;i<280&&!events.some(e=>e.type==='turn/end');i++)await delay(50);
  assert.ok(events.some(e=>e.type==='turn/end'),JSON.stringify({events,logs}).slice(-12000));
  assert.equal(requests.length,2,JSON.stringify({events,logs,requests}).slice(-12000));
  for(const request of requests){
    const url=new URL(request.url);
    assert.equal(url.pathname,'/relay/v1beta/models/'+model+':streamGenerateContent');
    assert.equal(url.searchParams.get('alt'),'sse');
    assert.equal(url.searchParams.get('key'),null,'credential must stay outside query strings');
    assert.equal(request.headers['x-goog-api-key'],'test-key-gemini');
    assert.equal(request.body.generationConfig.maxOutputTokens,8192);
    assert.deepEqual(request.body.generationConfig.thinkingConfig,{includeThoughts:true,thinkingBudget:2048});
    const userParts=request.body.contents.filter(row=>row.role==='user').flatMap(row=>row.parts).filter(part=>typeof part.text==='string');
    assert.ok(userParts.some(part=>part.text===userText || part.text?.startsWith(userText+'\n\n')),'exact original user bytes are separated from the appended runtime context');
    assert.ok(request.body.systemInstruction.parts.some(part=>part.text.includes(systemText)),'exact configured system directive survives');
  }
  assert.deepEqual(requests[1].body.systemInstruction,requests[0].body.systemInstruction,'system body is stable across the tool round trip');
  const toolCall=requests[1].body.contents.flatMap(row=>row.parts).find(part=>part.functionCall?.name==='read');
  assert.deepEqual(toolCall?.functionCall.args,{file_path:'fixture.txt'});
  assert.equal(toolCall?.thoughtSignature,'FIXTURE_THOUGHT_SIGNATURE');
  const response=requests[1].body.contents.flatMap(row=>row.parts).find(part=>part.functionResponse);
  assert.equal(response.functionResponse.name,'read');
  const toolResults=events.filter(event=>event.type==='tool/result');
  assert.equal(toolResults.length,1,'no repeat tool execution');
  assert.equal(toolResults[0].data.message.isError,false);
  assert.equal(toolResults[0].data.message.content[0].text,expectedToolText,'test data actually read from workspace');
  assert.equal(response.functionResponse.response.output,expectedToolText,'wire tool result matches the committed source, not a partial summary');
  const answer=events.filter(event=>event.type==='assistant/message').at(-1)?.data.message.content.find(part=>part.type==='text')?.text;
  assert.equal(answer,expectedReply,'final UI-visible event is exact');

  shouldRedirect=true;
  const from=events.length;
  await rpc('session/prompt',{sessionId,requestId:crypto.randomUUID(),mode:'queue',content:[{type:'text',text:'Check again.'}]});
  for(let i=0;i<280&&!events.slice(from).some(e=>e.type==='turn/end');i++)await delay(50);
  assert.ok(events.slice(from).some(e=>e.type==='turn/end'),JSON.stringify({events,logs}).slice(-8000));
  assert.equal(requests.length,3,'a redirect must not cause extra native requests');
  assert.equal(redirected,0,'the Google credential must not be forwarded to a redirect destination');
});
