import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {randomUUID} from 'node:crypto';
import {spawn} from 'node:child_process';
import {mkdtemp,mkdir,rm} from 'node:fs/promises';
import {once} from 'node:events';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {setTimeout as sleep} from 'node:timers/promises';
import {createMockLlm} from '../../tools/mock-llm/server.mjs';
import {currentIdentity} from '../dist/node-host/src/runtime-identity.js';
const listen=async s=>{s.listen(0,'127.0.0.1');await once(s,'listening');return s.address().port;};
const entry=process.env.HOSHINO_TEST_NODE_ENTRY||fileURLToPath(new URL('../dist/node-host/src/main.js',import.meta.url));
export async function until(check,timeout=30000){
  const end=Date.now()+timeout;
  do{const v=await check();if(v)return v;await sleep(50);}while(Date.now()<end);
  throw Error('本机测试等待超时');
}
export async function kernel(t,options={}){
  const root=await mkdtemp(join(tmpdir(),'m45-host-'));
  const home=join(root,'home'),workspace=join(root,'workspace'),callbacks=[];
  await mkdir(workspace);
  const mock=createMockLlm({replyFor:()=> '已完成',...options});
  const port=await listen(mock.server),secret=randomUUID(),key=randomUUID();
  let ready,child,post,base;
  const callback=createServer(async(req,res)=>{
    if(req.headers.authorization!=='Bearer '+secret){res.writeHead(401).end();return;}
    let raw='';for await(const b of req)raw+=b;
    let out={};callbacks.push(req.url);
    if(req.url==='/ready')ready(JSON.parse(raw));
    else if(req.url==='/providers')out=[{type:'openai-compatible',id:'mock',apiKey:'LOCAL_REF',models:['mock-model'],
      baseURL:'http://127.0.0.1:'+port+'/v1/chat/completions',metadata:{models:[{id:'mock-model',reasoning:false,vision:options.vision===true}]}}];
    else if(req.url==='/credential')out={value:key};
    else if(req.url==='/system-access')out={authorized:false};
    else if(req.url==='/approve')out={approved:false};
    else if(options.callback)out=await options.callback(req.url,raw?JSON.parse(raw):{});
    res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(out));
  });
  const callbackPort=await listen(callback);
  async function stop(hard=false){
    if(child&&child.exitCode===null&&child.signalCode===null){
      const end=once(child,'exit');child.kill(hard?'SIGKILL':'SIGTERM');await end;
    }
  }
  t.after(async()=>{
    await stop();
    for(const server of [callback,mock.server]){server.closeAllConnections();server.close();}
    await rm(root,{recursive:true,force:true,maxRetries:5});
  });
  async function start(){
    const current=currentIdentity().info;
    const nativeRelease={packageId:'dev.hoshino.app.m4',build:current.build,
      version:current.appVersion,kernelSha256:process.env.HOSHINO_TEST_KERNEL_SHA||'a'.repeat(64)};
    const busy=new Promise(r=>ready=r);
    const opt={stdio:['pipe','ignore','ignore']};
    if(options.env)opt.env={...process.env,...options.env};
    child=spawn(process.execPath,[entry],opt);
    child.stdin.end(JSON.stringify({callbackPort,callbackToken:secret,workspace,home,nativeRelease})+'\n');
    const info=await Promise.race([busy,once(child,'exit').then(()=>{throw Error('启动内核失败');})]);
    base='http://127.0.0.1:'+info.port;
    const accept=await fetch(base+'/mobile/connect?token='+info.token,{redirect:'manual'});
    assert.equal(accept.status,302);
    const cookie=accept.headers.get('set-cookie').split(';')[0];
    post=async(path,value)=>{
      const r=await fetch(base+path,{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify(value)});
      assert.equal(r.status,200,path);
      return r.json();
    };
  }
  async function rpc(method,request){
    const r=await post('/api/'+method,{type:'client-request',method,rpcId:randomUUID(),payload:{args:{request}}});
    assert.equal(r.result?.ok,true,method+' 未通过 '+(r.result?.error?.code??''));
    return r.result.value;
  }
  const ctl=(sessionId,args,action='m4')=>post('/mobile/control',{action,request:{sessionId,...args}});
  async function create(tier='workspace-write',mode='standard'){
    const {sessionId}=await rpc('session/create',{cwd:workspace});
    await ctl(sessionId,{tier,mode,planMode:false},'session-options');
    await rpc('session/selectModel',{sessionId,provider:'mock',model:'mock-model'});
    return sessionId;
  }
  const prompt=(sessionId,text)=>rpc('session/prompt',{sessionId,requestId:randomUUID(),mode:'queue',content:[{type:'text',text}]});
  await start();
  return {home,workspace,ctl,rpc,prompt,create,start,stop,callbacks,requests:()=>mock.requests.map(x=>x.body)};
}
