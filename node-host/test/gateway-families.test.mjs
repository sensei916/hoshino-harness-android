// Wire-level contract tests. All upstreams run on this machine. No model account is contacted.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {once} from 'node:events';
import {randomBytes} from 'node:crypto';
import {ResponsesGateway} from '../dist/plugins/hoshino-codex-native/responses-gateway.js';
import {QuotaRouter} from '../dist/plugins/hoshino-quota-router/index.js';

const models=[
  ['deepseek','deepseek-chat'],['qwen','qwen3-coder-plus'],['glm','glm-4.6'],
  ['minimax','MiniMax-M2'],['openrouter','qwen/qwen3-coder'],['ollama','qwen3:8b'],
  ['claude','claude-sonnet-4-5','anthropic'],['google','gemini-2.5-flash','gemini-native']
];
function reply(res,type,model){
  res.writeHead(200,{'Content-Type':'text/event-stream'});
  function event(x){res.write('data: '+JSON.stringify(x)+'\n\n');}
  if(type==='anthropic'){
    const send=(type,data)=>res.write('event: '+type+'\ndata: '+JSON.stringify({type,...data})+'\n\n');
    const message={id:'test',type:'message',role:'assistant',content:[],model,usage:{input_tokens:19,output_tokens:0}};
    send('message_start',{message});
    send('content_block_start',{index:0,content_block:{type:'text',text:''}});
    send('content_block_delta',{index:0,delta:{type:'text_delta',text:'手机预览'}});
    send('content_block_stop',{index:0});
    send('message_delta',{delta:{stop_reason:'end_turn',stop_sequence:null},usage:{output_tokens:3}});
    send('message_stop',{});
  }else if(type==='gemini-native'){
    event({candidates:[{content:{role:'model',parts:[{text:'手机预览'}]},finishReason:'STOP',index:0}],
      usageMetadata:{promptTokenCount:19,candidatesTokenCount:3,totalTokenCount:22}});
  }else{
    for(const [delta,finish_reason] of [[{role:'assistant',content:'手机'},null],[{content:'预览'},null],[{},'stop']]){
      event({id:'chatcmpl-fixture',model,object:'chat.completion.chunk',created:1700000000,
        choices:[{index:0,delta,finish_reason}],...(finish_reason?{usage:{prompt_tokens:19,completion_tokens:3,total_tokens:22}}:{})});
    }
    res.write('data: [DONE]\n\n');
  }
  res.end();
}
async function onLoopback(t,id,model,type,handle){
  const random=()=>randomBytes(16).toString('hex');
  const initial=id==='ollama'?'ollama':random(),renewed=random();
  const requests=[],lookups=[];
  const server=createServer(async(req,res)=>{
    try{
      const bufs=[];
      for await(const chunk of req)bufs.push(chunk);
      const wire=JSON.parse(Buffer.concat(bufs).toString('utf8'));
      const url=new URL(req.url,'http://localhost');
      const bearer=req.headers.authorization?.replace(/^Bearer /,'')??req.headers['x-api-key']??req.headers['x-goog-api-key']??url.searchParams.get('key');
      const auth=bearer===initial?'initial':bearer===renewed?'renewed':'unrecognized';
      requests.push({path:url.pathname,auth,body:wire});
      handle(res,requests.length);
    }catch{res.writeHead(500).end();}
  });
  server.listen(0,'127.0.0.1');await once(server,'listening');
  const gateway=new ResponsesGateway(new QuotaRouter());
  await gateway.listen();
  t.after(()=>{gateway.close();server.closeAllConnections();server.close();});
  const baseURL='http://127.0.0.1:'+server.address().port+(type==='gemini-native'?'/v1beta':'/v1');
  const p={id,models:[model],type,baseURL,apiKey:'reference',metadata:{models:[{id:model,vision:true,reasoning:false}]}};
  gateway.binding={model,provider:id,providers:[p],key:async (_,fresh)=>{lookups.push(fresh);return fresh?renewed:initial;},mcp:async()=>({})};
  const call=async input=>fetch(gateway.base+'/codex-v1/responses',{method:'POST',
    headers:{Authorization:'Bearer '+gateway.token},body:JSON.stringify(input),signal:AbortSignal.timeout(18000)});
  return {requests,lookups,call};
}
for(const [id,model,type='openai-compatible'] of models)test(id+' · multimodal input, custom tool schema and SSE completion',async t=>{
  const {requests,lookups,call}=await onLoopback(t,id,model,type,r=>reply(r,type,model));
  const image={type:'input_image',image_url:'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aKukAAAAASUVORK5CYII='};
  const res=await call({model:'ignored',stream:true,instructions:'项目说明',input:[{role:'user',content:[
    {type:'input_text',text:'预览真实图片'},image,image]}],tools:[{type:'custom',name:'apply_patch',description:'patch input'}]});
  const body=await res.text();
  assert.equal(res.status,200,id+' status '+res.status+' requests='+requests.length);
  assert.deepEqual(lookups,[false]);
  assert.equal(requests.length,1);
  const {auth,path,body:wire}=requests[0];
  assert.equal(auth,'initial');
  const encoded=JSON.stringify(wire);
  assert.ok(encoded.includes('预览真实图片')&&encoded.includes('项目说明')&&encoded.includes('apply_patch'));
  assert.equal(encoded.split('iVBORw0KGgo').length-1,2,'both input images');
  if(type==='anthropic')assert.equal(path,'/v1/messages');
  else if(type==='gemini-native')assert.equal(path,'/v1beta/models/'+model+':streamGenerateContent');
  else assert.equal(path,'/v1/chat/completions');
  const chunks=body.split(/\r?\n/).filter(l=>l.startsWith('data: {')).map(l=>JSON.parse(l.slice(6)));
  assert.equal(chunks[0]?.type,'response.created');
  assert.ok(chunks.some(e=>e.type==='response.output_text.delta'));
  assert.equal(chunks.at(-1)?.type,'response.completed');
  assert.equal(chunks.at(-1).response.output[0].content[0].text,'手机预览');
  assert.deepEqual(chunks.map(r=>r.sequence_number),chunks.map((_,i)=>i));
});
for(const type of ['openai-codex','openai-responses'])test(type+' · 401 refresh is restricted to the OAuth provider',async t=>{
  const {requests,lookups,call}=await onLoopback(t,'openai','test-gpt',type,(r,n)=>{
    if(n===1)return r.writeHead(401).end('{}');
    r.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify({output_text:'已续接'}));
  });
  const input={model:'test-gpt',input:'继续',stream:false,reasoning:{effort:'high'},text:{verbosity:'low'},prompt_cache_key:'fixture-v1'};
  const reply=await call(input);
  const oauth=type==='openai-codex';
  assert.equal(reply.status,oauth?200:401);
  assert.deepEqual(lookups,oauth?[false,true]:[false]);
  assert.deepEqual(requests.map(x=>x.auth),oauth?['initial','renewed']:['initial']);
  for(const record of requests){assert.deepEqual(record.body,input);assert.equal(record.path,'/v1/responses');}
  if(oauth)assert.equal((await reply.json()).output_text,'已续接');
  else await reply.text();
});
test('a persistent OAuth rejection refreshes only once',async t=>{
  const {call,requests}=await onLoopback(t,'openai','test-gpt','openai-codex',r=>r.writeHead(401).end('{}'));
  const res=await call({input:'继续'});
  assert.equal(res.status,401);assert.equal(requests.length,2);await res.text();
});
