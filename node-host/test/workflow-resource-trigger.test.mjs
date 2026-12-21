import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {spawn} from 'node:child_process';
import {mkdtemp,mkdir,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {once} from 'node:events';
import {setTimeout as delay} from 'node:timers/promises';

const uri=name=>'test://resources/'+name;
const entries=['denied','restored','revised'].map(name=>({uri:uri(name),name,mimeType:'text/plain'}));
const cbToken='resource-fixture-callback';
const json=(res,value,status=200)=>res.writeHead(status,{'Content-Type':'application/json'}).end(JSON.stringify(value));
async function read(req){let data='';for await(const chunk of req)data+=chunk;return JSON.parse(data||'{}');}

test('pinned DSH restores authorized MCP resource workflow bindings without trusting updates as approvals', {timeout:45_000}, async t=>{
  const dir=await mkdtemp(join(tmpdir(),'hoshino-resource-flow-'));
  const workspace=join(dir,'workspace');
  await mkdir(workspace);
  let notifyReady, child, logs='', allow=false;
  const subscriptions=[], unsubscribed=[], streams=new Set(), approvals=[], mcpCalls=[], trackerReads=[];
  const server=createServer(async(req,res)=>{
    try {
      if(req.url==='/mcp') {
        if(req.method==='GET') {
          res.writeHead(200,{'Content-Type':'text/event-stream','Cache-Control':'no-cache'});
          res.write(': ready\n\n');
          streams.add(res);res.once('close',()=>streams.delete(res));
          return;
        }
        if(req.method!=='POST')return res.writeHead(405).end();
        const message=await read(req);
        if(message.id==null)return res.writeHead(202).end();
        let result;
        switch(message.method) {
          case 'initialize': result={protocolVersion:message.params.protocolVersion,capabilities:{tools:{},resources:{subscribe:true}},serverInfo:{name:'resource-fixture',version:'1'}};break;
          case 'tools/list': result={tools:[{name:'check',inputSchema:{type:'object',required:['server','uri'],properties:{server:{type:'string'},uri:{type:'string'}}}}]};break;
          case 'resources/list': result={resources:entries};break;
          case 'resources/templates/list': result={resourceTemplates:[]};break;
          case 'resources/subscribe': subscriptions.push(message.params.uri);result={};break;
          case 'resources/unsubscribe': unsubscribed.push(message.params.uri);result={};break;
          case 'tools/call':
            mcpCalls.push(message.params.arguments);
            result={content:[{type:'text',text:'Validated local fixture'}],structuredContent:{trackerId:'resource-tracker'}};
            break;
          default:return json(res,{jsonrpc:'2.0',id:message.id,error:{code:-32601,message:'Unknown fixture method'}});
        }
        return json(res,{jsonrpc:'2.0',id:message.id,result});
      }
      if(req.headers.authorization!=='Bearer '+cbToken)return json(res,{},401);
      const body=await read(req);
      if(req.url==='/ready')notifyReady(body);
      if(req.url==='/providers')return json(res,[]);
      if(req.url==='/mcp-config')return json(res,{mcpServers:{fixture:{url:`http://127.0.0.1:${server.address().port}/mcp`,type:'http',trusted:false}}});
      if(req.url==='/approve'&&body.tool==='mcp__fixture__check'){
        approvals.push(body.arguments);
        return json(res,{approved:allow,remember:false});
      }
      if(req.url==='/workbench'&&body.action==='tracker_read'){
        trackerReads.push(body.id);
        return json(res,{days:[],recent:[]});
      }
      return json(res,{approved:true});
    } catch(error){res.destroy(error);}
  });
  const stop=async()=>{
    if(child?.exitCode===null&&child.signalCode===null){const ended=once(child,'exit');child.kill();await ended;}
    await until(()=>streams.size===0);
  };
  const until=async fn=>{
    for(let i=0;i<125;i++){const value=await fn();if(value)return value;await delay(40);}
    throw Error(JSON.stringify({subscriptions,approvals,mcpCalls,trackerReads,logs}).slice(-9000));
  };
  server.listen(0,'127.0.0.1');await once(server,'listening');
  t.after(async()=>{
    try { await stop(); }
    finally {server.closeAllConnections();await new Promise(resolve=>server.close(resolve));await rm(dir,{recursive:true,force:true});}
  });
  const boot=async()=>{
    const ready=new Promise(resolve=>{notifyReady=resolve;});
    child=spawn(process.execPath,['dist/node-host/src/main.js'],{stdio:['pipe','pipe','pipe']});
    child.stdout.on('data',b=>logs+=b);child.stderr.on('data',b=>logs+=b);
    child.stdin.end(JSON.stringify({callbackPort:server.address().port,callbackToken:cbToken,workspace,home:join(dir,'home')})+'\n');
    const info=await Promise.race([ready,once(child,'exit').then(()=>{throw Error(logs);}),
      delay(12_000,undefined,{ref:false}).then(()=>{throw Error('Kernel readiness timeout: '+logs);})]);
    const base='http://127.0.0.1:'+info.port;
    const cookie=(await fetch(base+'/mobile/connect?token='+info.token,{redirect:'manual'})).headers.get('set-cookie').split(';')[0];
    return async(action,request,authorized=true)=>{
      const res=await fetch(base+'/mobile/control',{method:'POST',headers:{'Content-Type':'application/json',...(authorized?{Cookie:cookie}:{})},body:JSON.stringify({action,request})});
      if(!authorized){assert.notEqual(res.status,200);return;}
      assert.equal(res.status,200,await res.clone().text());return res.json();
    };
  };
  let post=await boot();
  const flow=request=>post('workflows',request);
  const mcp=(request,authorized)=>post('m2',{operation:'mcp',...request},authorized);
  const notify=resource=>{assert.ok(streams.size>0);for(const stream of streams)stream.write('data: '+JSON.stringify({jsonrpc:'2.0',method:'notifications/resources/updated',params:{uri:resource}})+'\n\n');};
  const tasks=async()=> (await flow({op:'list'})).runs;
  const finish=length=>until(async()=>{
    const runs=await tasks();
    return runs.length===length&&runs[0].state!=='running'&&runs[0];
  });
  const setup=(id,title)=>({op:'save',workflow:{id,title,steps:[
    {id:'source',tool:'mcp__fixture__check',args:{server:'${input.event.server}',uri:'${input.event.uri}'}},
    {id:'local',tool:'tracker_read',args:{id:'${source.trackerId}'}},
  ]}});
  const binding=(name,workflow)=>({op:'resource-rule',server:'fixture',uri:uri(name),workflow});
  await until(async()=>streams.size>0&&(await mcp({op:'status'})).servers.some(row=>row.name==='fixture'&&row.status==='connected'));
  await post('m2',{operation:'approval-mode',scope:'default',mode:'manual'});
  await flow(setup('unchanged','Fixture resource workflow'));
  await flow(setup('changed','Fixture original revision'));
  await mcp(binding('denied','unchanged'),false);
  assert.deepEqual(subscriptions,[],'unauthenticated app request may not create a subscription');
  for(const [name,workflow] of [['denied','unchanged'],['restored','unchanged'],['revised','changed']]){
    assert.deepEqual(await mcp(binding(name,workflow)),{ok:true});
  }
  assert.deepEqual(subscriptions,entries.map(entry=>entry.uri));
  notify(uri('unbound'));
  notify(uri('denied'));
  assert.equal((await finish(1)).state,'stopped');
  assert.deepEqual(approvals,[{server:'fixture',uri:uri('denied')}]);
  assert.deepEqual(mcpCalls,[],'updates are not consent to call an untrusted server tool');
  assert.deepEqual(trackerReads,[]);
  await flow(setup('changed','Fixture edited revision'));

  await stop();
  post=await boot();
  await until(()=>streams.size>0&&subscriptions.length===6);
  assert.deepEqual(subscriptions.slice(3),entries.map(entry=>entry.uri),'saved rules resubscribe after kernel restart');
  assert.equal((await mcp({op:'resource-rules'})).items.length,3);
  assert.equal((await tasks()).length,1,'resubscription itself does not start workflows');
  allow=true;
  notify(uri('revised'));
  notify(uri('denied'));
  notify(uri('restored'));
  assert.equal((await finish(2)).state,'completed');
  await until(async()=> (await mcp({op:'status'})).servers[0].logs.some(line=>line.includes('未启动流程')));
  assert.deepEqual(approvals,[{server:'fixture',uri:uri('denied')},{server:'fixture',uri:uri('restored')}]);
  assert.deepEqual(mcpCalls,[{server:'fixture',uri:uri('restored')}]);
  assert.deepEqual(trackerReads,['resource-tracker']);
  assert.deepEqual(await mcp({...binding('restored','unchanged'),remove:true}),{ok:true});
  assert.deepEqual(unsubscribed,[uri('restored')]);
  assert.equal((await mcp({op:'resource-rules'})).items.length,2);
});
