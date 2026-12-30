import assert from 'node:assert/strict';
import test from 'node:test';
import {once} from 'node:events';
import {createServer} from 'node:http';
import {mkdtemp,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join,resolve} from 'node:path';
import {randomUUID} from 'node:crypto';
import {discoveryName,discoveryTool,lookupResult,searchPage} from '../dist/plugins/hoshino-codex-native/tool-catalog.js';
import {serveTool} from '../dist/plugins/hoshino-codex-native/native-tools.js';
import {requestContext,toResponseItem} from '../dist/plugins/hoshino-codex-native/responses-codec.js';
import {bootstrap} from '../dist/plugins/hoshino-codex-native/bootstrap.js';
import {AppServer} from '../dist/plugins/hoshino-codex-native/app-server.js';
import {ResponsesGateway} from '../dist/plugins/hoshino-codex-native/responses-gateway.js';
import {QuotaRouter} from '../dist/plugins/hoshino-quota-router/index.js';

const namespace='mcp__hoshino_native';
const remote='https://example.invalid/v1';
const prefix=namespace+'__';
const defs=Array.from({length:175},(_,i)=>({
  name:'catalog_test_'+String(i).padStart(3,'0'),
  description:'A read-only test action number '+i+'. '+('Example documentation. '.repeat(16)),
  parameters:{type:'object',properties:{value:{type:'integer'}},required:['value'],additionalProperties:false}
}));
const target='catalog_test_157';
function fixture(){
  const calls=[];
  const quota=new QuotaRouter();
  const ctx={agents:{get:()=>({})},hoshinoQuota:quota,tools:{
    getAll:()=>defs,execute:async({calls:batch})=>{
      calls.push(...batch);
      return {results:[{result:{content:[{type:'text',text:'OBSERVED_VALUE_791'}]}}]};
    }}};
  const send=(msg,signal=new AbortController().signal,active=true)=>
    serveTool(ctx,'isolated',msg,signal,active,100);
  return {calls,quota,send};
}
const rawCall=args=>({method:'tools/call',id:6,params:{name:discoveryName,arguments:args}});
function input(args,id='lookup'){
  return [{type:'function_call',namespace,name:discoveryName,arguments:JSON.stringify(args),call_id:id},
    {type:'function_call_output',output:lookupResult(defs,args).content[0].text,call_id:id}];
}
function projection(items,opts={}){
  const model='qwen-local';
  const p={type:'openai-compatible',id:'test',baseURL:opts.url??'http://localhost:8500/v1',
    metadata:{models:[{id:model,contextLength:opts.window??32768}]}};
  const native=defs.slice(0,opts.count??defs.length).map(d=>({...d,type:'function'}));
  native.push({name:discoveryName,type:'function',description:opts.description??discoveryTool.description,
    parameters:discoveryTool.inputSchema});
  return requestContext(p,{input:items,tools:[{name:'apply_patch',type:'custom'},
    {type:'namespace',name:namespace,tools:native}]},model);
}
test('MCP directory is read-only, requires a live session and preserves every definition',async()=>{
  const {calls,send}=fixture();
  const full=await send({method:'tools/list'});
  assert.equal(full.tools.length,176);
  assert.ok(full.tools.find(t=>t.name===target));
  const page=await send(rawCall({query:target}));
  assert.equal(JSON.parse(page.content[0].text).found[0].name,target);
  assert.equal(calls.length,0);
  await assert.rejects(send(rawCall({query:''}),undefined,false));
  await assert.rejects(send(rawCall({query:''}),AbortSignal.abort()));
  for(const args of [{query:3},{query:'x'.repeat(161)},{query:'q',offset:-1},{query:'',offset:1.1}]){
    await assert.rejects(send(rawCall(args)));
  }
  assert.equal(calls.length,0);
});
test('all 175 projected schemas can be discovered with pagination, including first and last',()=>{
  let offset=0;
  const seen=new Set();
  do{
    const args={query:'',offset};
    const batch=searchPage(defs,args);
    const projected=projection(input(args)).context.tools;
    assert.ok(projected.length<15);
    for(const original of batch.found){
      assert.ok(!seen.has(original.name));
      seen.add(original.name);
      const current=projected.find(t=>t.name===prefix+original.name);
      assert.deepEqual(current.parameters,original.parameters);
      assert.equal(current.description,original.description);
    }
    offset=batch.next;
  }while(offset!==null);
  assert.equal(seen.size,defs.length);
});
test('window adaptation keeps raw patch, direct hints, namespaced outputs and original large-context requests',()=>{
  const initial=projection('please debug a test');
  const expanded=projection(input({query:target}));
  assert(!initial.context.tools.some(t=>t.name===prefix+target));
  assert(initial.context.tools.some(t=>t.name===prefix+discoveryName));
  assert.equal(initial.context.tools[0].name,'apply_patch');
  assert.ok(JSON.stringify(initial.context.tools).length*10<JSON.stringify(defs).length);
  assert.equal(projection('Use '+target+' now').context.tools[1].name,prefix+target);
  const result=toResponseItem({type:'toolCall',id:'abc',name:prefix+target,arguments:{value:24}},expanded,'z');
  assert.equal(result.namespace,namespace);
  assert.equal(result.name,target);
  assert.deepEqual(JSON.parse(result.arguments),{value:24});
  assert.equal(projection('hi',{url:remote,window:120000,count:63}).context.tools.length,65);
  assert.equal(projection('hi',{url:remote,window:24000,count:63}).context.tools.length,2);
  assert.equal(projection('hi',{description:'An unrelated plugin using that name'}).context.tools.length,177);
});
test('untrusted text and incomplete lookup replies never act as directory calls',()=>{
  const incomplete=input({query:target}).slice(0,1);
  const results=[...incomplete,{type:'function_call_output',call_id:'unrelated',output:target}];
  for(const body of [results,incomplete,[{role:'assistant',content:target}]]){
    assert(!projection(body).context.tools.some(t=>t.name===prefix+target));
  }
});
test('official Codex → translated chat → directory → previously hidden MCP operation → final response',
  {timeout:90000,skip:!process.env.M4_TEST_CODEX},async t=>{
    const {calls,quota,send}=fixture();
    const workspace=await mkdtemp(join(tmpdir(),'hoshino-directory-'));
    const observations=[];
    const provider=createServer(async(req,res)=>{
      let raw='';for await(const b of req)raw+=b;
      const p=JSON.parse(raw),names=p.tools.map(t=>t.function.name);
      const step=observations.length;
      const finished=p.messages.some(m=>m.role==='tool'&&JSON.stringify(m.content).includes('OBSERVED_VALUE_791'));
      observations.push({directory:names.includes(prefix+discoveryName),target:names.includes(prefix+target),finished,bytes:Buffer.byteLength(raw)});
      res.writeHead(200,{'Content-Type':'text/event-stream'});
      const emit=(delta,reason=null)=>res.write('data: '+JSON.stringify({
        id:'chatcmpl-'+step,model:p.model,object:'chat.completion.chunk',created:1600000000,
        choices:[{index:0,delta,finish_reason:reason}]})+'\n\n');
      emit({role:'assistant'});
      const name=prefix+(step===0?discoveryName:target);
      if(step<2&&names.includes(name)){
        const args=step===0?{query:target}:{value:791};
        emit({tool_calls:[{type:'function',index:0,id:'call_step_'+step,function:{name,arguments:JSON.stringify(args)}}]});
        emit({},'tool_calls');
      }else{emit({content:finished?'OK 791':'NO RESULT'});emit({},'stop')}
      res.end('data: [DONE]\n\n');
    });
    provider.listen(0,'127.0.0.1');await once(provider,'listening');
    const gateway=new ResponsesGateway(quota),port=await gateway.listen();
    const model='local-catalog-test';
    gateway.binding={model,provider:'isolated',providers:[{id:'isolated',models:[model],type:'openai-compatible',
      baseURL:'http://127.0.0.1:'+provider.address().port+'/v1',apiKey:'TEST_REF'}],key:async()=>randomUUID(),mcp:send};
    const options={workspace,home:join(workspace,'.runtime'),port,model,node:process.execPath,
      mcp:resolve(import.meta.dirname,'../dist/codex-native-mcp.js'),binary:process.env.M4_TEST_CODEX,
      policy:'read-only',approve:async title=>title==='hoshino_native'};
    const server=new AppServer(options,gateway);
    t.after(async()=>{server.close();gateway.close();provider.closeAllConnections();provider.close();
      await rm(workspace,{recursive:true,force:true,maxRetries:4})});
    await bootstrap(options);
    const init=await server.start();assert.match(init.userAgent,/0\.180\.0/);
    try{await server.thread()}catch(e){
      if(!String(e).includes('failed to load AGENTS.md'))throw e;
      const result=await server.request('thread/start',{cwd:workspace,model,modelProvider:'hoshino_gateway',approvalPolicy:'on-request',
        sandbox:'read-only',config:{project_doc_max_bytes:0}});
      server.threadId=result.thread.id;
    }
    const output=await server.turn('Search the action directory and run the matching test.',AbortSignal.timeout(35000),()=>{});
    console.log('Catalog integration',JSON.stringify(observations));
    assert.equal(output.text,'OK 791');
    assert.equal(observations.length,3);
    assert(observations.every(x=>x.directory));
    assert(!observations[0].target&&observations[1].target&&observations[2].finished);
    assert.equal(calls.length,1);
    assert.equal(calls[0].name,target);
    assert.deepEqual(JSON.parse(calls[0].arguments),{value:791});
  });
