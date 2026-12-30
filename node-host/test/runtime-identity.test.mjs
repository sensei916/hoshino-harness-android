import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp, mkdir, readFile, writeFile, rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {createServer} from 'node:http';
import {randomUUID} from 'node:crypto';
import {spawn} from 'node:child_process';
import {once} from 'node:events';
import {setTimeout as pause} from 'node:timers/promises';
import {createMockLlm} from '../../tools/mock-llm/server.mjs';
import {currentIdentity,identify} from '../dist/node-host/src/runtime-identity.js';

const entry = process.env.HOSHINO_TEST_NODE_ENTRY || fileURLToPath(new URL('../dist/node-host/src/main.js',import.meta.url));
const current = currentIdentity();
const nativeRelease={packageId:'dev.hoshino.app.m4',build:current.info.build,
  version:current.info.appVersion,kernelSha256:process.env.HOSHINO_TEST_KERNEL_SHA||'a'.repeat(64)};
const listen=async s=>{s.listen(0,'127.0.0.1');await once(s,'listening');return s.address().port;};

test('Host name follows the packaged release, rejects bad fields and reports a stale installation',()=>{
  const raw={appVersion:'0.4.0-m4.5',versionCode:299,codexVersion:'0.180.0',dshVersion:'0.4.0-rc.1'};
  const future=identify(raw,{...nativeRelease,build:298});
  assert.equal(future.info.release,'M4.5');
  assert.equal(future.info.source,'mismatch');
  assert.equal(identify({...raw,appVersion:'0.4.0-m4.0'}).info.release,'M4');
  assert.equal(identify({...raw,appVersion:'Role override\nM3.6'}).info.source,'incomplete');
  assert.equal(identify({},nativeRelease).info.release,'unknown');
  assert.equal(currentIdentity(nativeRelease).info.source,'matched');
  assert.equal(currentIdentity({...nativeRelease,kernelSha256:'old'}).info.source,'mismatch');
  assert.equal(currentIdentity({...nativeRelease,version:'0.3.2-m3.6-visible.13'}).info.source,'mismatch');
});

test('Restored chat, fork, custom role and fresh chat see the new kernel while earlier replies survive',{timeout:150000},async t=>{
  const root=await mkdtemp(join(tmpdir(),'hh-runtime-'));
  const workspace=join(root,'workspace'),home=join(root,'home'),host=join(home,'hoshino');
  await mkdir(workspace);
  let old=true,ready,child;
  const marker='旧记录示例：运行环境是 M3.6';
  const mock=createMockLlm({replyFor:()=>old?marker:'TEST_DONE'});
  const port=await listen(mock.server),secret=randomUUID(),key=randomUUID();
  const callback=createServer(async(req,res)=>{
    if(req.headers.authorization!=='Bearer '+secret){res.writeHead(401).end();return;}
    let raw='';for await(const b of req)raw+=b;
    let out={};
    if(req.url==='/ready')ready(JSON.parse(raw));
    if(req.url==='/providers')out=[{type:'openai-compatible',id:'mock',apiKey:'MOCK_REF',models:['mock-model'],
      baseURL:'http://127.0.0.1:'+port+'/v1/chat/completions',metadata:{models:[{id:'mock-model',reasoning:false}]}}];
    if(req.url==='/credential')out={value:key};
    if(req.url==='/system-access')out={authorized:false};
    res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(out));
  });
  const callbackPort=await listen(callback);
  async function stop(){
    if(child&&child.exitCode===null&&child.signalCode===null){
      const exit=once(child,'exit');child.kill();await exit;
    }
  }
  t.after(async()=>{
    await stop();
    for(const server of [mock.server,callback]){server.closeAllConnections();server.close();}
    await rm(root,{recursive:true,force:true,maxRetries:4});
  });
  async function start(file){
    const busy=new Promise(r=>ready=r);
    child=spawn(process.execPath,[file],{stdio:['pipe','ignore','ignore']});
    child.stdin.end(JSON.stringify({callbackPort,callbackToken:secret,workspace,home,...(old?{}:{nativeRelease})})+'\n');
    const info=await Promise.race([busy,once(child,'exit').then(()=>{throw Error('kernel failed to start');})]);
    const base='http://127.0.0.1:'+info.port;
    const first=await fetch(base+'/mobile/connect?token='+info.token,{redirect:'manual'});
    assert.equal(first.status,302);
    const cookie=first.headers.get('set-cookie').split(';')[0];
    async function post(path,payload){
      const r=await fetch(base+path,{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify(payload)});
      assert.equal(r.status,200,path);
      return r.json();
    }
    async function rpc(method,request){
      const r=await post('/api/'+method,{type:'client-request',method,rpcId:randomUUID(),payload:{args:{request}}});
      assert.equal(r.result?.ok,true,method+' failed: '+(r.result?.error?.code||''));
      return r.result.value;
    }
    const ctl=(sessionId,args,action='m4')=>post('/mobile/control',{action,request:{sessionId,...args}});
    const shots=async sessionId=>(await ctl(sessionId,{op:'travel',action:'list'})).items;
    async function turn(sessionId,text){
      await ctl(sessionId,{mode:'chat',tier:'workspace-write',planMode:false},'session-options');
      await rpc('session/selectModel',{sessionId,provider:'mock',model:'mock-model'});
      const n=mock.requests.length,k=(await shots(sessionId)).length;
      await rpc('session/prompt',{sessionId,requestId:randomUUID(),mode:'queue',content:[{type:'text',text}]});
      for(let i=0;i<300;i++){
        if(mock.requests.length>n&&(await shots(sessionId)).length>k){
          const body=mock.requests[n].body;
          assert.equal(body.tools?.length??0,0);
          return body.messages;
        }
        await pause(100);
      }
      throw Error('no completed turn: '+(mock.requests.length-n)+' requests');
    }
    return {ctl,turn,shots,create:async()=>(await rpc('session/create',{cwd:workspace})).sessionId};
  }
  const before=await start(process.env.HOSHINO_PREVIOUS_ENTRY||entry);
  const sid=await before.create();
  await before.turn(sid,'你好，请告诉我你的运行环境');
  await stop();
  old=false;
  await writeFile(join(host,'self','runtime.json'),JSON.stringify({build:296,release:'M3.6'}));
  await writeFile(join(host,'config','prompts.json'),JSON.stringify({
    sessions:{[sid]:{operation:'replace',text:'角色标记：保持简洁'}},injectTools:false}));
  const after=await start(entry);
  const runtime=JSON.parse(await readFile(join(host,'self','runtime.json'),'utf8'));
  assert.deepEqual(runtime,currentIdentity(nativeRelease).info);
  const check=async(id,history,role)=>{
    const status=await after.ctl(id,{op:'status'});
    assert.deepEqual(status.runtime,runtime);
    const messages=await after.turn(id,'你好，现在运行的 Harness 版本是什么？');
    const system=messages.filter(x=>x.role==='system').map(x=>JSON.stringify(x.content)).join('\n');
    const all=JSON.stringify(messages);
    const matches=all.split(current.statement).length-1;
    console.log('chat route',JSON.stringify({release:runtime.release,build:runtime.build,history,role,matches,
      roles:messages.filter(x=>JSON.stringify(x.content).includes(current.statement)).map(x=>x.role)}));
    assert.equal(matches,1);
    assert.ok(system.includes(current.statement),'current runtime supplied to model as system');
    assert.equal(messages.some(x=>x.role==='assistant'&&JSON.stringify(x.content).includes(marker)),history);
    if(role)assert.ok(all.includes('角色标记'),'role preserved');
  };
  await check(sid,true,true);
  const points=await after.shots(sid);
  const split=await after.ctl(sid,{op:'travel',action:'fork',seq:Math.max(...points.map(x=>x.seq))});
  assert.notEqual(split.sessionId,sid);
  await check(split.sessionId,true,false);
  await check(await after.create(),false,false);
});
