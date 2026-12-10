import test from 'node:test';
import assert from 'node:assert/strict';
import {apply} from '../dist/plugins/android-tweaks/index.js';
import {tierGate} from '../dist/plugins/android-policy/tier.js';
import {readFile} from 'node:fs/promises';

function setup() {
  const registry = new Map(), calls = [];
  apply({tools:{register:tool=>registry.set(tool.name,tool)},androidBridge:{call:async(name,body,signal)=>{
    calls.push({name,body,signal}); return {ok:true};
  }}});
  return {registry,calls,exec:{agent:{id:'fixture-session'},signal:new AbortController().signal}};
}
test('model registry has two narrow read-only diagnostics with fully closed roots', async () => {
  const {registry,calls,exec}=setup();
  const manifest=JSON.parse(await readFile('dist/generated-self-root/self/manifest.json','utf8'));
  for(const name of ['phone_app_configure_preview','phone_device_security_audit']){
    assert.ok(manifest.tools.some(t=>t.name===name));
    assert.equal(registry.get(name).parameters.additionalProperties,false);
    assert.equal(tierGate('read-only',false,name).kind,'continue');
  }
  assert.equal(tierGate('read-only',false,'phone_package_control').kind,'deny');
  const preview=registry.get('phone_app_configure_preview'), audit=registry.get('phone_device_security_audit');
  assert.deepEqual(preview.parameters.required,['packageName','profile']);
  assert.deepEqual(audit.parameters.required,['scope']);
  assert.deepEqual(preview.parameters.properties.profile.enum,['mt_workspace','developer_tools','accessibility_helper']);
  const data={packageName:'bin.mt.plus',profile:'mt_workspace'};
  assert.equal(await preview.execute(data,exec),'{"ok":true}');
  assert.deepEqual(calls.pop(),{name:'tweaks',body:{...data,op:'app_configure_preview',sessionId:'fixture-session'},signal:exec.signal});
  await audit.execute({scope:'patch_status'},exec);
  assert.equal(calls.pop().body.op,'device_security_audit');
  for(const invalid of [{...data,sessionId:'another'}, {...data,op:'anything'},{...data,other:1},{...data,packageName:'a.b\n'}, {...data,profile:'other'},
    {...data,packageName:'..'},{...data,packageName:'a.'+'Z'.repeat(254)}, {scope:'patch_status'}, {packageName:null,profile:'mt_workspace'}]){
    await assert.rejects(preview.execute(invalid,exec));
  }
  for (const invalid of [{scope:'all'}, {},{scope:'patch_status',op:'change'}]) await assert.rejects(audit.execute(invalid,exec));
  assert.deepEqual(calls,[]);
});
test('existing tweaks read cannot overwrite the bridge operation or session identity', async () => {
  const {registry,calls,exec}=setup();
  await registry.get('phone_device_status').execute({op:'target',sessionId:'other'},exec);
  assert.equal(calls[0].body.op,'status');assert.equal(calls[0].body.sessionId,'fixture-session');
});

test('installed Cordis tools reach only the two exact operations over the real loopback bridge', {timeout:35000}, async t=>{
  const {createServer}=await import('node:http'), {once}=await import('node:events');
  const {mkdtemp,mkdir,rm,writeFile}=await import('node:fs/promises'), {join}=await import('node:path');
  const {tmpdir}=await import('node:os'), {spawn}=await import('node:child_process');
  const dir=await mkdtemp(join(tmpdir(),'harness-diagnostics-')),workspace=join(dir,'workspace'),home=join(dir,'home');
  await mkdir(workspace);
  const {createMockLlm}=await import('../../tools/mock-llm/server.mjs');
  const previewArgs={packageName:'com.example.fixture',profile:'mt_workspace'};
  const mock=createMockLlm({toolFor:body=>{
    const text=JSON.stringify(body.messages);
    const name=text.includes('fixture-local-preview')?'phone_app_configure_preview':'phone_device_security_audit';
    assert.ok(body.tools.some(t=>t.function?.name===name),name+' must reach the provider');
    return {name,args:name==='phone_device_security_audit'?{scope:'patch_status'}:previewArgs};
  }});
  mock.server.listen(0,'127.0.0.1');await once(mock.server,'listening');
  await mkdir(join(home,'hoshino','config'),{recursive:true});
  await writeFile(join(home,'hoshino','config','modes.json'),JSON.stringify({modes:[{id:'inspect-fixture',name:'Inspect',description:'Fixture',systemPrompt:'Read only.',tools:['phone_app_configure_preview','phone_device_security_audit']}]}));
  const ready=Promise.withResolvers(),seen=[],auth='ephemeral-test-callback';
  const android=createServer(async(req,res)=>{
    if (req.headers.authorization!=='Bearer '+auth){res.writeHead(401).end(); return}
    let body=''; for await (const v of req) body+=v;
    const data=body?JSON.parse(body):{};let result={};
    if(req.url==='/ready')ready.resolve(data);
    if(req.url==='/approve')result={approved:true};
    if(req.url==='/providers')result=[{id:'mock',type:'openai-compatible',baseURL:`http://127.0.0.1:${mock.server.address().port}/v1/chat/completions`,apiKey:'KEY_DIAGNOSTICS_FIXTURE',models:['mock-model'],metadata:{models:[{id:'mock-model',reasoning:false}]}}];
    if(req.url==='/credential')result={value:'local-fixture',source:'test-memory'};
    if(req.url==='/tweaks'){seen.push(data);result={ok:true,op:data.op,scope:data.scope??data.profile};}
    res.writeHead(200,{'content-type':'application/json'}).end(JSON.stringify(result));
  });
  android.listen(0,'127.0.0.1'); await once(android,'listening');
  const kernel=spawn(process.execPath,['dist/node-host/src/main.js'],{stdio:['pipe','pipe','pipe']});let logs='';
  kernel.stdout.on('data',b=>logs+=b);kernel.stderr.on('data',b=>logs+=b);
  kernel.stdin.end(JSON.stringify({home,workspace,callbackPort:android.address().port,callbackToken:auth})+'\n');
  t.after(async()=>{if(kernel.exitCode===null&&kernel.signalCode===null){const ended=once(kernel,'exit');kernel.kill();await ended}
    mock.server.closeAllConnections();android.closeAllConnections();await Promise.all([new Promise(r=>android.close(r)),new Promise(r=>mock.server.close(r))]);await rm(dir,{recursive:true,force:true})});
  const info=await Promise.race([ready.promise,once(kernel,'exit').then(()=>{throw Error(logs.slice(-1200))})]);
  const base='http://127.0.0.1:'+info.port,reply=await fetch(base+'/mobile/connect?token='+info.token,{redirect:'manual'});
  const cookie=reply.headers.get('set-cookie').split(';')[0];
  const rpc=async(method,request)=>{
    const res=await fetch(base+'/api/'+method,{method:'POST',headers:{cookie,'content-type':'application/json'},body:JSON.stringify({type:'client-request',rpcId:crypto.randomUUID(),method,payload:{args:{request}}})});return (await res.json()).result;
  };
  for(const [index,marker] of ['fixture-local-patch','fixture-local-preview'].entries()){
    const session=(await rpc('session/create',{cwd:workspace})).value.sessionId;
    let selected;
    for(let i=0;i<50;i++){selected=await rpc('session/selectModel',{sessionId:session,provider:'mock',model:'mock-model'});if(selected.ok)break;await new Promise(r=>setTimeout(r,100))}
    assert.ok(selected.ok,JSON.stringify(selected)+' '+logs.slice(-2300));
    const opts=await fetch(base+'/mobile/control',{method:'POST',headers:{cookie,'content-type':'application/json'},body:JSON.stringify({action:'session-options',request:{sessionId:session,tier:'read-only',mode:'inspect-fixture'}})});
    assert.equal(opts.status,200);
    const prompt=await rpc('session/prompt',{sessionId:session,requestId:crypto.randomUUID(),mode:'queue',content:[{type:'text',text:marker}]});
    assert.ok(prompt.ok,JSON.stringify(prompt));
    const deadline=Date.now()+10_000;
    while(seen.length<index+1 && Date.now()<deadline)await new Promise(r=>setTimeout(r,30));
    assert.equal(seen.length,index+1,logs.slice(-700));
  }
  assert.deepEqual(seen.map(({sessionId,...rest})=>rest),[
    {op:'device_security_audit',scope:'patch_status'},
    {op:'app_configure_preview',profile:'mt_workspace',packageName:'com.example.fixture'},
  ]);
  assert.equal(typeof seen[0].sessionId,'string');
});
