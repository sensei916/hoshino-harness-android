import {test} from 'node:test';
import {spawnSync} from 'node:child_process';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {once} from 'node:events';
import {mkdtemp,readFile,rm,stat,readdir} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {resolve,join} from 'node:path';
import {randomBytes} from 'node:crypto';
import {zstdCompressSync} from 'node:zlib';
import {bootstrap} from '../dist/plugins/hoshino-codex-native/bootstrap.js';
import {ResponsesGateway} from '../dist/plugins/hoshino-codex-native/responses-gateway.js';
import {AppServer} from '../dist/plugins/hoshino-codex-native/app-server.js';
import {QuotaRouter} from '../dist/plugins/hoshino-quota-router/index.js';
import {requestContext} from '../dist/plugins/hoshino-codex-native/responses-codec.js';
import {fusionRouter} from '../dist/plugins/hoshino-codex-native/fusion-router.js';

async function local(t,translate=false){
  const workspace=await mkdtemp(join(tmpdir(),'m4-codex-'));
  const seen=[],calls=[],credential=randomBytes(32).toString('hex');
  const upstream=createServer(async(req,res)=>{
    let raw='';for await(const chunk of req)raw+=chunk;
    const r=JSON.parse(raw);
    seen.push({url:req.url,input:r,auth:req.headers.authorization==='Bearer '+credential});
    if(req.url.startsWith('/busy/')){res.writeHead(429,{'Retry-After':'18000'}).end('{}');return;}
    res.writeHead(200,{'Content-Type':'text/event-stream','Cache-Control':'no-store'});
    if(translate==='interactive'){
      const native=r.tools?.find(x=>x.function?.name?.endsWith('m4_echo'))?.function;
      const answered=r.messages?.some(x=>x.role==='tool'&&JSON.stringify(x.content).includes('CONFIRMED_247'));
      const call=native&&!answered&&seen.length<=4;
      const event=(delta,finish_reason=null)=>res.write('data: '+JSON.stringify({id:'chatcmpl-fixture',model:r.model,
        object:'chat.completion.chunk',created:1699999999,choices:[{index:0,delta,finish_reason}]})+'\n\n');
      event({role:'assistant'});
      if(call){
        event({tool_calls:[{index:0,id:'call_echo',type:'function',function:{name:native.name,arguments:'{"text"'}}]});
        event({tool_calls:[{index:0,function:{arguments:':"hello"}'}}]});
        event({},'tool_calls');
      }else{
        event({content:answered?'M4 OK':'missing tool or result'});
        event({},'stop');
      }
      return res.end('data: [DONE]\n\n');
    }
    if(translate){
      for(const [delta,finish_reason] of [[{role:'assistant',content:'M4'},null],[{content:' OK'},null],[{},'stop']])
        res.write('data: '+JSON.stringify({id:'chatcmpl-m4',model:r.model,object:'chat.completion.chunk',created:1600000000,choices:[{delta,index:0,finish_reason}]})+'\n\n');
      return res.end('data: [DONE]\n\n');
    }
    const namespace=r.tools?.find(t=>t.type==='namespace'&&t.name==='mcp__hoshino_native');
    const tool=(namespace?.tools??r.tools)?.find(x=>x.name?.endsWith('m4_echo'));
    if(seen.length>5){res.write('data: [DONE]\n\n');return res.end();}
    const ask=tool && !JSON.stringify(r.input).includes('CONFIRMED_247');
    const item=ask?{id:'fc_1',type:'function_call',name:tool.name,namespace:namespace?.name,call_id:'call_1',arguments:'{"text":"hello"}',status:'completed'}:
      {id:'msg_1',type:'message',role:'assistant',status:'completed',content:[{type:'output_text',text:'M4 OK',annotations:[]}]};
    const event=(type,payload)=>res.write('event: '+type+'\ndata: '+JSON.stringify({type,...payload})+'\n\n');
    const response={id:'resp_'+seen.length,object:'response',created_at:1600000000,model:r.model,status:'in_progress',output:[]};
    event('response.created',{response});
    event('response.output_item.added',{output_index:0,item:ask?{...item,arguments:''}:{...item,content:[]}});
    if(!ask)event('response.output_text.delta',{output_index:0,content_index:0,item_id:item.id,delta:'M4 OK'});
    event('response.output_item.done',{item,output_index:0});
    event('response.completed',{response:{...response,output:[item],status:'completed',usage:{input_tokens:20,output_tokens:2,total_tokens:22}}});
    res.end('data: [DONE]\n\n');
  });
  upstream.listen(0,'127.0.0.1');await once(upstream,'listening');
  const quota=new QuotaRouter(),gateway=new ResponsesGateway(quota);
  const port=await gateway.listen();
  const model=translate==='interactive'?'deepseek-chat':'gpt-5.4',base='http://127.0.0.1:'+upstream.address().port;
  gateway.binding={model,provider:'first',providers:['first','second'].map((id,i)=>({
    type:translate?'openai-compatible':'openai-responses',id,baseURL:base+(i?'/v1':'/busy'),models:[model],apiKey:'keyref'
  })),key:async()=>credential,mcp:async({method,params})=>{
    if(method==='tools/list')return {tools:[{name:'m4_echo',description:'Return a test confirmation',inputSchema:{type:'object',properties:{text:{type:'string'}},required:['text'],additionalProperties:false}}]};
    calls.push(params);return {content:[{type:'text',text:'CONFIRMED_247'}]};
  }};
  const options={workspace,home:join(workspace,'.codex-private'),port,model,policy:process.env.M4_TEST_POLICY??'read-only',node:process.execPath,
    mcp:resolve(import.meta.dirname,'../dist/codex-native-mcp.js'),binary:process.env.M4_TEST_CODEX};
  options.approve=async title=>title==='hoshino_native';
  const server=new AppServer(options,gateway);
  t.after(async()=>{server.close();gateway.close();upstream.closeAllConnections();upstream.close();await rm(workspace,{recursive:true,force:true,maxRetries:5});});
  const file=await bootstrap(options);
  const content=await readFile(file,'utf8');
  assert.equal((await stat(file)).mode&0o777,0o600);
  for(const key of [credential,gateway.token,gateway.mcpToken])assert.ok(!content.includes(key));
  return {options,server,gateway,seen,calls,quota};
}
test('local translated Responses endpoint authenticates, decompresses and streams a real pi-ai call',async t=>{
  const {gateway,seen}=await local(t,true);
  const url=gateway.base+'/codex-v1/responses';
  assert.equal((await fetch(url,{method:'POST'})).status,401);
  const r=await fetch(url,{method:'POST',headers:{Authorization:'Bearer '+gateway.token,'Content-Encoding':'zstd'},
    body:zstdCompressSync(JSON.stringify({model:'other',input:'ping',stream:true}))});
  assert.equal(r.status,200);
  const wire=await r.text();
  assert.match(wire,/response\.completed/);assert.match(wire,/M4 OK/);
  assert.equal(seen.at(-1).input.model,'gpt-5.4');
  assert.equal(seen.at(-1).url,'/v1/chat/completions');
  assert.equal(seen.length,2);assert.ok(seen.every(x=>x.auth));
});
test('Responses to pi-ai preserves multi-image, functions and raw custom patch input',()=>{
  const image={type:'input_image',image_url:'data:image/png;base64,AAAA'};
  const x=requestContext({id:'foo',type:'anthropic',baseURL:'https://example.invalid/v1'},{
    instructions:'contract',tools:[{type:'custom',name:'apply_patch'}],
    input:[{role:'user',content:[image,image]},{type:'custom_tool_call',call_id:'one',name:'apply_patch',input:'patch\nbytes'},
      {type:'custom_tool_call_output',call_id:'one',output:'ok'}]},'model');
  assert.equal(x.context.messages[0].content.length,2);
  assert.equal(x.context.messages[1].content[0].arguments.input,'patch\nbytes');
  assert.equal(x.context.messages[2].toolName,'apply_patch');
  for(const [text,choice,out] of [['打开设置','auto','dsh'],['重构项目','auto','codex'],['聊天','codex','codex'],['调试','dsh','dsh']])
    assert.equal(fusionRouter({text,choice,available:true}),out);
});
for(const translated of [false,'interactive'])test(
  'official Codex 0.180.0 v2 → '+(translated?'pi-ai chat protocol':'native Responses')+' → MCP → completed turn',
  {timeout:90000,skip:!process.env.M4_TEST_CODEX},async t=>{
    const {server,seen,gateway,calls,quota}=await local(t,translated);
    const init=await server.start();assert.match(init.userAgent,/0\.180\.0/);
    const files=await readdir(server.o.home,{recursive:true});
    assert.equal(files.filter(f=>/^\.run-[^/\\]+$/.test(f)).length,1);
    const aliases=files.filter(f=>/(?:^|[/\\])(?:apply_patch|applypatch|codex-linux-sandbox)$/.test(f));
    console.log('Codex arg0 tools',aliases.map(f=>f.split(/[/\\]/).at(-1)).sort().join(','));
    if(process.platform==='linux')assert.ok(aliases.some(f=>f.endsWith('apply_patch')),'missing apply_patch helper');
    // The fixture has no AGENTS.md. A read-only host can deny workspace discovery inside a nested sandbox.
    // Restrict the test thread's document budget, keeping the production configuration unmodified.
    let threadId;
    try{threadId=await server.thread();}catch(e){
      if(!String(e).includes('failed to load AGENTS.md')||server.o.policy!=='read-only')throw e;
      const opened=await server.request('thread/start',{model:server.o.model,modelProvider:'hoshino_gateway',
        cwd:server.o.workspace,approvalPolicy:'on-request',sandbox:'read-only',config:{project_doc_max_bytes:0}});
      threadId=server.threadId=opened.thread.id;
      console.log('Host-only test restriction: AGENTS.md discovery unavailable in empty fixture');
    }
    const status=await server.request('mcpServerStatus/list',{threadId});
    const native=status.data.find(x=>x.name==='hoshino_native');
    assert.ok(native,'hoshino_native server absent');
    assert.ok(native.tools.m4_echo,'MCP tool not discovered');
    const deltas=[];
    const out=await server.turn('Run m4_echo locally.',AbortSignal.timeout(30000),d=>deltas.push(d));
    if(translated){
      assert.ok(seen.at(-1).url.endsWith('/v1/chat/completions'));
      assert.ok(seen[1].input.tools.some(x=>x.function.name.endsWith('m4_echo')));
      assert.ok(seen.at(-1).input.messages.some(x=>x.role==='tool'&&JSON.stringify(x.content).includes('CONFIRMED_247')));
      assert.ok(seen.every(x=>x.input.model==='deepseek-chat'));
    }
    assert.equal(out.text,'M4 OK');
    assert.equal(calls[0]?.name,'m4_echo');assert.equal(calls[0]?.arguments.text,'hello');
    assert.ok(seen.every(x=>x.auth));
    if(process.platform==='linux'&&!translated){
      // Verify the CLI helper itself on an isolated fixture, never on application files.
      const helper=join(server.o.home,aliases.find(name=>name.endsWith('apply_patch')));
      const testFile=join(server.o.workspace,'m4-patch-helper.txt');
      const patch='*** Begin Patch\n*** Add File: m4-patch-helper.txt\n+roundtrip 297\n*** End Patch\n';
      const arm=process.env.M4_TEST_ARM64_ROOT;
      const exe=arm?'qemu-aarch64':helper;
      const args=arm?['-L',arm,helper,patch]:[patch];
      const run=spawnSync(exe,args,{cwd:server.o.workspace,timeout:15000,env:{
        HOME:server.o.home,PATH:process.env.PATH,LANG:'C.UTF-8',CODEX_HOME:server.o.home}});
      assert.equal(run.status,0,'CLI helper failed in temporary workspace');
      assert.equal((await readFile(testFile,'utf8')).trim(),'roundtrip 297');
      console.log('apply_patch helper created verified fixture',arm?'ARM64 via QEMU':process.arch);
      await rm(testFile);
    }
    assert.equal(quota.pool.entry('first').switches,1);
    assert.ok(gateway.stats.requests>=2);
    console.log('Official Codex 0.180.0, local fixture',translated?'translated':'pass-through','requests',gateway.stats.requests,'MCP calls',gateway.stats.mcpCalls,'deltas',deltas.length);
});
