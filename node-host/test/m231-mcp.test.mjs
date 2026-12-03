// m2.31 MCP 客户端：纯逻辑 + 用官方 SDK 起的真服务器（stdio、Streamable HTTP、旧版 HTTP+SSE，均 127.0.0.1）端到端验证
// initialize、tools/list、tools/call、tools/list_changed、断线重连、Streamable → SSE 回退探测，以及插件 apply 后工具真的注册进 dsh。
// 需要先 build（读 dist/）；服务器端用官方 @modelcontextprotocol/sdk：MCP_SDK_ROOT 指向它的包目录
// （例如 MCP_SDK_ROOT=/path/node_modules/@modelcontextprotocol/sdk node --test test/m231-mcp.test.mjs），没有则跳过端到端部分。
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {mkdtemp,writeFile} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join,dirname,resolve} from 'node:path';
import {fileURLToPath,pathToFileURL} from 'node:url';
import {createRequire} from 'node:module';
import {existsSync} from 'node:fs';

const here=dirname(fileURLToPath(import.meta.url));
const dist=resolve(here,'../dist/plugins/hoshino-mcp');
const core=await import(pathToFileURL(join(dist,'core.js')).href);
const {Server}=await import(pathToFileURL(join(dist,'manager.js')).href);
const SDK=process.env.MCP_SDK_ROOT;
const haveSdk=!!SDK&&existsSync(join(SDK,'package.json'));
const sdk=p=>pathToFileURL(join(SDK,'dist/esm',p)).href;
const zodPath=haveSdk?createRequire(join(SDK,'package.json')).resolve('zod'):'';
const wait=(ms)=>new Promise(r=>setTimeout(r,ms));
async function until(fn,ms=15000){const end=Date.now()+ms;while(Date.now()<end){if(await fn())return true;await wait(50);}throw Error('timeout');}

test('地址规则：只许 https 公网与本机回环', ()=>{
  assert.equal(core.checkUrl('https://mcp.example.com/mcp'),null);
  assert.equal(core.checkUrl('http://127.0.0.1:3000/mcp'),null);
  assert.equal(core.checkUrl('http://localhost:8080/sse'),null);
  assert.equal(core.checkUrl('https://[::1]/mcp'),null);
  for(const bad of ['http://mcp.example.com/mcp','https://10.0.0.5/mcp','https://172.20.1.1/','https://192.168.1.2/mcp','https://169.254.1.1/','https://printer.local/mcp','https://nas/mcp','https://[fe80::1]/','https://[fd00::2]/','ftp://x.com/','https://u:p@x.com/'])
    assert.notEqual(core.checkUrl(bad),null,bad);
  assert.equal(core.isPrivateAddress('172.15.0.1'),false);assert.equal(core.isPrivateAddress('172.31.0.1'),true);
});

test('导入 Claude Desktop / Cursor / VS Code 风格配置', ()=>{
  const rows=core.parseServers(JSON.stringify({mcpServers:{
    fs:{command:'npx',args:['-y','@modelcontextprotocol/server-filesystem','/root'],env:{API_KEY:'secret-123',DEBUG:'1'}},
    remote:{url:'https://api.example.com/mcp',headers:{Authorization:'Bearer abcdefgh'}},
    old:{url:'https://old.example.com/sse',type:'sse',disabled:true},
    vs:{type:'http',url:'https://vs.example.com/mcp'}}}));
  assert.deepEqual(rows.map(r=>[r.name,r.transport,r.mode??null,r.enabled]),[['fs','stdio',null,true],['remote','http','auto',true],['old','http','sse',false],['vs','http','streamable',true]]);
  assert.equal(core.parseServers({servers:{a:{command:'uvx',args:['mcp-server-time']}}})[0].command,'uvx');
  assert.equal(core.parseServers({name:'one',url:'http://127.0.0.1:9/mcp'})[0].name,'one');
  assert.throws(()=>core.parseServers({mcpServers:{lan:{url:'https://192.168.0.2/mcp'}}}),/局域网/);
  assert.throws(()=>core.parseServers('{bad'),/JSON/);
  const red=core.redactConfig(rows[0]);assert.equal(red.env.API_KEY,'***');assert.equal(red.env.DEBUG,'1');
  assert.equal(core.redactConfig(rows[1]).headers.Authorization,'***');
  assert.equal(core.redactText('token=Bearer abcdefgh x',core.secretsOf(rows[1])).includes('abcdefgh'),false);
});

test('工具名与 schema 转换能被 dsh defineTool 接受', async()=>{
  assert.equal(core.toolName('my server!','read-file'),'mcp__my_server__read-file');
  const long=core.toolName('s','x'.repeat(100));assert.ok(long.length<=64);assert.notEqual(long,core.toolName('s','x'.repeat(99)));
  const {defineTool}=await import('@deepseek-ai/dsh-tools');
  const schema={type:'object',properties:{
    path:{type:'string',description:'p'},mode:{enum:['a','b']},n:{type:['integer','null']},
    opts:{type:'object',properties:{deep:{type:'boolean'}},required:['deep']},
    list:{type:'array',items:{anyOf:[{type:'string'},{type:'number'}]}},
    ref:{$ref:'#/defs/x'},any:{},tuple:{type:'array',items:[{type:'string'}]},nullable:{anyOf:[{type:'string'},{type:'null'}],description:'d'},
    fmt:{type:'string',format:'uri',minLength:1,pattern:'^h'}},required:['path','opts'],additionalProperties:false,$schema:'http://json-schema.org/draft-07/schema#'};
  const parameters=core.toolParameters(schema);
  assert.equal(parameters.path.required,true);assert.equal(parameters.n.type,'integer');assert.equal(parameters.opts.additionalProperties,true);
  assert.equal(parameters.mode.type,'string');assert.equal(parameters.nullable.type,'string');assert.equal(parameters.ref.type,'json');
  const tool=defineTool({name:'mcp__s__t',description:'d',parameters,output:{schema:{type:'string'},render:(_,v)=>[{type:'text',text:v}]},execute:async()=>'ok'});
  assert.deepEqual(tool.parameters.required,['path','opts']);
  assert.equal(await tool.execute({path:'/a',opts:{deep:true,extra:1}},{}),'ok');
  await assert.rejects(()=>tool.execute({opts:{deep:true}},{}),/invalid arguments/);
  defineTool({name:'x',description:'d',parameters:core.looseParameters(schema),output:{schema:{type:'string'},render:(_,v)=>[{type:'text',text:v}]},execute:async()=>'ok'});
  assert.equal(core.renderContent({content:[{type:'text',text:'a'},{type:'image',data:'AAAA',mimeType:'image/png'}]}).text,'a\n[image image/png 3 字节]');
  assert.equal(core.restartAllowed([1,2,3,4,5],10),false);assert.equal(core.restartAllowed([1,2],10),true);
});

// ---- 端到端 ----
const fakeHooks=(extra={})=>{const registered=new Map();return {registered,hooks:{registerTools:(s,tools)=>{registered.set(s.name,tools.map(t=>t.name));return ()=>registered.delete(s.name);},
  secret:{store:new Map(),async get(s,k){return this.store.get(s+k);},async put(s,k,v){this.store.set(s+k,v);}},openUrl:async()=>{},...extra}};};

async function serverModule(){
  const {McpServer}=await import(sdk('server/mcp.js'));const {z}=await import(pathToFileURL(zodPath).href);return {McpServer,z};
}
function buildServer(McpServer,z){
  const s=new McpServer({name:'hoshino-test',version:'1.0.0'},{capabilities:{tools:{listChanged:true}}});
  s.registerTool('echo',{description:'Echo text',inputSchema:{text:z.string()}},async({text})=>({content:[{type:'text',text:'echo:'+text}]}));
  s.registerTool('add_tool',{description:'Register another tool',inputSchema:{}},async()=>{s.registerTool('late',{description:'Late tool',inputSchema:{}},async()=>({content:[{type:'text',text:'late!'}]}));return {content:[{type:'text',text:'added'}]};});
  s.registerResource('readme','test://readme',{mimeType:'text/plain'},async(uri)=>({contents:[{uri:uri.href,text:'hello resource'}]}));
  s.registerPrompt('greet',{description:'Greet',argsSchema:{who:z.string()}},({who})=>({messages:[{role:'user',content:{type:'text',text:'Hi '+who}}]}));
  return s;
}

test('stdio：initialize / tools/list / tools/call / list_changed / 崩溃自动重连', {skip:!haveSdk&&'MCP_SDK_ROOT not set'}, async()=>{
  const dir=await mkdtemp(join(tmpdir(),'mcp-stdio-'));const script=join(dir,'server.mjs');
  await writeFile(script,`import {McpServer} from ${JSON.stringify(sdk('server/mcp.js'))};import {StdioServerTransport} from ${JSON.stringify(sdk('server/stdio.js'))};import {z} from ${JSON.stringify(pathToFileURL(zodPath).href)};
const s=new McpServer({name:'stdio-test',version:'1.0.0'},{capabilities:{tools:{listChanged:true}}});
s.registerTool('echo',{description:'Echo',inputSchema:{text:z.string()}},async({text})=>({content:[{type:'text',text:'echo:'+text}]}));
s.registerTool('add_tool',{description:'add',inputSchema:{}},async()=>{s.registerTool('late',{description:'late',inputSchema:{}},async()=>({content:[{type:'text',text:'late!'}]}));return {content:[{type:'text',text:'added'}]};});
s.registerTool('crash',{description:'crash',inputSchema:{}},async()=>{setTimeout(()=>process.exit(3),20);return {content:[{type:'text',text:'bye'}]};});
console.error('stderr hello with SECRET-TOKEN-1234');
await s.connect(new StdioServerTransport());`);
  const {registered,hooks}=fakeHooks();
  const cfg=core.parseServers({mcpServers:{local:{command:process.execPath,args:[script],env:{API_TOKEN:'SECRET-TOKEN-1234'}}}})[0];
  const srv=new Server(cfg,hooks);
  await srv.connect();
  assert.equal(srv.status,'connected');assert.equal(srv.kind,'stdio');
  assert.deepEqual(registered.get('local').sort(),['add_tool','crash','echo']);
  assert.equal(core.renderContent(await srv.callTool('echo',{text:'hi'})).text,'echo:hi');
  await srv.callTool('add_tool',{});
  await until(()=>registered.get('local')?.includes('late'));
  await until(()=>srv.logs.some(l=>l.includes('stderr hello')));
  assert.ok(!srv.logs.join('\n').includes('SECRET-TOKEN-1234'),'stderr secrets redacted');
  const pid=srv.pid;assert.ok(pid>0);
  await srv.callTool('crash',{});
  await until(()=>srv.status!=='connected'||srv.pid!==pid,5000);
  await until(()=>srv.status==='connected'&&srv.pid!==pid,10000);
  assert.equal(core.renderContent(await srv.callTool('echo',{text:'again'})).text,'echo:again');
  await srv.dispose();assert.equal(registered.has('local'),false);
});

test('Streamable HTTP：会话 ID、tools/call、资源与提示词、list_changed、会话失效后重新 initialize', {skip:!haveSdk&&'MCP_SDK_ROOT not set'}, async()=>{
  const {McpServer,z}=await serverModule();const {StreamableHTTPServerTransport}=await import(sdk('server/streamableHttp.js'));const {randomUUID}=await import('node:crypto');
  const sessions=new Map();let seenAuth='';
  const http=createServer(async(req,res)=>{
    seenAuth=req.headers.authorization??seenAuth;
    if(!req.url.startsWith('/mcp')){res.writeHead(404).end();return;}
    let body;if(req.method==='POST'){const chunks=[];for await(const c of req)chunks.push(c);body=JSON.parse(Buffer.concat(chunks).toString());}
    const sid=req.headers['mcp-session-id'];
    let t=sid?sessions.get(sid):undefined;
    if(sid&&!t){res.writeHead(404).end(JSON.stringify({jsonrpc:'2.0',error:{code:-32001,message:'Session not found'},id:null}));return;}
    if(!t){t=new StreamableHTTPServerTransport({sessionIdGenerator:()=>randomUUID(),onsessioninitialized:id=>sessions.set(id,t)});await buildServer(McpServer,z).connect(t);}
    await t.handleRequest(req,res,body);
  });
  await new Promise(r=>http.listen(0,'127.0.0.1',r));const port=http.address().port;
  const {registered,hooks}=fakeHooks();
  const srv=new Server(core.parseServers({mcpServers:{web:{url:`http://127.0.0.1:${port}/mcp`,headers:{Authorization:'Bearer test-token-xyz'}}}})[0],hooks);
  await srv.connect();
  assert.equal(srv.kind,'streamable');assert.equal(seenAuth,'Bearer test-token-xyz');assert.ok(srv.transport.sessionId);
  assert.deepEqual(registered.get('web').sort(),['add_tool','echo']);
  assert.equal(core.renderContent(await srv.callTool('echo',{text:'net'})).text,'echo:net');
  assert.equal(srv.resources[0].uri,'test://readme');assert.equal(srv.prompts[0].name,'greet');
  const read=await srv.request(c=>c.readResource({uri:'test://readme'}));assert.equal(read.contents[0].text,'hello resource');
  await srv.callTool('add_tool',{});await until(()=>registered.get('web')?.includes('late'));
  sessions.clear(); // 服务器丢掉会话 → 下次请求 404 → 客户端按规范重新 initialize
  assert.equal(core.renderContent(await srv.callTool('echo',{text:'after-404'})).text,'echo:after-404');
  await srv.dispose();await new Promise(r=>http.close(r));http.closeAllConnections?.();
});

test('旧版 HTTP+SSE：Streamable POST 404/405 时自动回退', {skip:!haveSdk&&'MCP_SDK_ROOT not set'}, async()=>{
  const {McpServer,z}=await serverModule();const {SSEServerTransport}=await import(sdk('server/sse.js'));
  const transports=new Map();
  const http=createServer(async(req,res)=>{
    const u=new URL(req.url,'http://x');
    if(req.method==='GET'&&u.pathname==='/sse'){const t=new SSEServerTransport('/messages',res);transports.set(t.sessionId,t);res.on('close',()=>transports.delete(t.sessionId));await buildServer(McpServer,z).connect(t);return;}
    if(req.method==='POST'&&u.pathname==='/messages'){const t=transports.get(u.searchParams.get('sessionId'));if(!t){res.writeHead(404).end();return;}await t.handlePostMessage(req,res);return;}
    res.writeHead(405).end();
  });
  await new Promise(r=>http.listen(0,'127.0.0.1',r));const port=http.address().port;
  const {registered,hooks}=fakeHooks();
  const srv=new Server(core.parseServers({mcpServers:{legacy:{url:`http://127.0.0.1:${port}/sse`}}})[0],hooks);
  await srv.connect();
  assert.equal(srv.kind,'sse');assert.ok(srv.logs.some(l=>l.includes('回退旧版 HTTP+SSE')));
  assert.equal(core.renderContent(await srv.callTool('echo',{text:'old'})).text,'echo:old');
  await srv.callTool('add_tool',{});await until(()=>registered.get('legacy')?.includes('late'));
  // 强制 SSE 模式也能直连
  const direct=new Server(core.parseServers({mcpServers:{d:{url:`http://127.0.0.1:${port}/sse`,type:'sse'}}})[0],fakeHooks().hooks);
  await direct.connect();assert.equal(direct.kind,'sse');await direct.dispose();
  await srv.dispose();http.closeAllConnections?.();await new Promise(r=>http.close(r));
});

test('插件 apply：配置从 App 拉取，工具以 mcp__<server>__<tool> 注册进 dsh 并可执行；管理工具与信任判定', {skip:!haveSdk&&'MCP_SDK_ROOT not set'}, async()=>{
  const dir=await mkdtemp(join(tmpdir(),'mcp-plugin-'));const script=join(dir,'server.mjs');
  await writeFile(script,`import {McpServer} from ${JSON.stringify(sdk('server/mcp.js'))};import {StdioServerTransport} from ${JSON.stringify(sdk('server/stdio.js'))};import {z} from ${JSON.stringify(pathToFileURL(zodPath).href)};
const {SubscribeRequestSchema,UnsubscribeRequestSchema}=await import(${JSON.stringify(sdk('types.js'))});
const s=new McpServer({name:'p',version:'1.0.0'},{capabilities:{resources:{subscribe:true}}});
s.server.setRequestHandler(SubscribeRequestSchema,async()=>({}));
s.server.setRequestHandler(UnsubscribeRequestSchema,async()=>({}));s.registerTool('echo',{description:'Echo',inputSchema:{text:z.string(),opts:z.object({loud:z.boolean().optional()}).optional()}},async({text,opts})=>({content:[{type:'text',text:(opts?.loud?text.toUpperCase():text)}]}));
let position='start';
s.registerResource('screen','test://interactive',{mimeType:'text/plain'},async(uri)=>({contents:[{uri:uri.href,text:position}]}));
s.registerTool('hoshino_viewport_input',{description:'Input',inputSchema:{uri:z.string(),event:z.string(),x:z.number(),y:z.number()}},async({uri,event,x,y})=>{
  if(uri!=='test://interactive'||event!=='tap')return {isError:true,content:[{type:'text',text:'Unexpected input'}]};
  position='clicked:'+x+','+y;
  await s.server.sendResourceUpdated({uri});
  return {content:[{type:'text',text:'ok'}]};
});
await s.connect(new StdioServerTransport());`);
  const plugin=await import(pathToFileURL(join(dist,'index.js')).href);
  const tools=new Map();let provided;const effects=[];const calls=[];const workflowRuns=[];
  let config={mcpServers:{demo:{command:process.execPath,args:[script],trusted:true}}};
  const ctx={tools:{register(def){tools.set(def.name,def);return ()=>tools.delete(def.name);}},
    androidBridge:{bootstrap:{home:dir,selfHome:join(dir,'self'),workspace:dir},whenReady:Promise.resolve(),
      async call(method,body){calls.push(method);if(method==='mcp-config'){if(body.op==='list')return config;if(body.op==='put'){for(const s of body.servers)config.mcpServers[s.name]={...s,type:s.mode};return {ok:true};}if(body.op==='remove'){delete config.mcpServers[body.name];return {ok:true};}}return {};}},
    hoshinoWorkflows:{manage(op,data){
      if(op==='list')return {items:[{id:'resource-job',revision:'test-revision'}]};
      workflowRuns.push({op,data});
      return {ok:true};
    }},
    provide(name,v){provided=v;},effect(fn){effects.push(fn());}};
  await plugin.apply(ctx);
  for(const n of ['mcp_servers','mcp_add','mcp_remove','mcp_restart'])assert.ok(tools.has(n),n);
  await until(()=>tools.has('mcp__demo__echo'));
  assert.equal(await tools.get('mcp__demo__echo').execute({text:'hey',opts:{loud:true}},{}),'HEY');
  assert.equal(provided.trusted('mcp__demo__echo'),true);assert.deepEqual(provided.describe('mcp__demo__echo'),{server:'demo',tool:'echo'});
  const source={server:'demo',uri:'test://interactive'};
  await until(async()=> (await provided.invoke('viewport-list',{})).resources.some(x=>x.interactive));
  const first=await provided.invoke('viewport-frame',{...source,watch:true});
  assert.deepEqual(first.frame,{kind:'text',text:'start'});
  const link=await provided.invoke('resource-rule',{...source,workflow:'resource-job'});
  assert.equal(link.ok,true);
  assert.equal((await provided.invoke('viewport-frame',{...source,watch:true,since:first.revision})).unchanged,true);
  const {token}=await provided.invoke('viewport-claim',source);
  await assert.rejects(()=>provided.invoke('viewport-input',{...source,token:'bad',event:'tap',x:0.4,y:0.2}),/接管/);
  let agentDone=false;
  const echo=tools.get('mcp__demo__echo').execute({text:'waiting'},{}).then(value=>{agentDone=true;return value;});
  await wait(100);
  assert.equal(agentDone,false);
  await provided.invoke('viewport-input',{...source,token,event:'tap',x:0.4,y:0.2});
  assert.deepEqual((await provided.invoke('viewport-frame',{...source,token})).frame,{kind:'text',text:'clicked:0.4,0.2'});
  await until(()=>workflowRuns.length===1);
  assert.deepEqual(workflowRuns[0],{op:'run-direct',data:{id:'resource-job',revision:'test-revision',
    input:{event:{server:'demo',uri:'test://interactive'}}}});
  await provided.invoke('viewport-unwatch',source);
  await provided.invoke('resource-rule',{...source,remove:true});
  await provided.invoke('viewport-release',{...source,token});
  assert.equal(await echo,'waiting');
  assert.equal(tools.has('mcp__demo__hoshino_viewport_input'),false);
  const status=JSON.parse(await tools.get('mcp_servers').execute({},{}));assert.equal(status.servers[0].status,'connected');
  // AI 添加的服务器不信任
  const added=JSON.parse(await tools.get('mcp_add').execute({json:{mcpServers:{second:{command:process.execPath,args:[script]}}}},{}));
  assert.deepEqual(added.added,['second']);await until(()=>tools.has('mcp__second__echo'));
  assert.equal(config.mcpServers.second.trusted,false);assert.equal(provided.trusted('mcp__second__echo'),false);
  await assert.rejects(()=>tools.get('mcp_add').execute({name:'lan',url:'https://192.168.1.9/mcp'},{}),/局域网/);
  JSON.parse(await tools.get('mcp_remove').execute({name:'second'},{}));assert.equal(tools.has('mcp__second__echo'),false);
  for(const e of effects)await e?.();
  assert.equal(tools.has('mcp__demo__echo'),false);
});

test('OAuth 2.1：401 → 受保护资源元数据 → 动态注册 → PKCE 授权链接 → 回调换令牌 → 带 Bearer 重连', {skip:!haveSdk&&'MCP_SDK_ROOT not set'}, async()=>{
  const {McpServer,z}=await serverModule();const {StreamableHTTPServerTransport}=await import(sdk('server/streamableHttp.js'));const {randomUUID,createHash}=await import('node:crypto');
  const sessions=new Map();let challenge='';let registered=0;
  const http=createServer(async(req,res)=>{
    const u=new URL(req.url,'http://x');const base=`http://127.0.0.1:${http.address().port}`;
    const json=(code,v)=>res.writeHead(code,{'Content-Type':'application/json'}).end(JSON.stringify(v));
    if(u.pathname==='/.well-known/oauth-protected-resource/mcp'||u.pathname==='/.well-known/oauth-protected-resource')return json(200,{resource:base+'/mcp',authorization_servers:[base]});
    if(u.pathname==='/.well-known/oauth-authorization-server')return json(200,{issuer:base,authorization_endpoint:base+'/authorize',token_endpoint:base+'/token',registration_endpoint:base+'/register',response_types_supported:['code'],code_challenge_methods_supported:['S256'],grant_types_supported:['authorization_code','refresh_token']});
    const body=async()=>{const chunks=[];for await(const c of req)chunks.push(c);return Buffer.concat(chunks).toString();};
    if(u.pathname==='/register'){registered++;const meta=JSON.parse(await body());return json(201,{...meta,client_id:'client-1'});}
    if(u.pathname==='/token'){const p=new URLSearchParams(await body());const ok=p.get('code')==='good-code'&&createHash('sha256').update(p.get('code_verifier')).digest('base64url')===challenge;return ok?json(200,{access_token:'tok-123',token_type:'Bearer',expires_in:3600}):json(400,{error:'invalid_grant'});}
    if(u.pathname.startsWith('/mcp')){
      if(req.headers.authorization!=='Bearer tok-123'){res.writeHead(401,{'WWW-Authenticate':`Bearer resource_metadata="${base}/.well-known/oauth-protected-resource/mcp"`}).end();return;}
      let b;if(req.method==='POST')b=JSON.parse(await body());const sid=req.headers['mcp-session-id'];let t=sid?sessions.get(sid):undefined;
      if(!t){t=new StreamableHTTPServerTransport({sessionIdGenerator:()=>randomUUID(),onsessioninitialized:id=>sessions.set(id,t)});await buildServer(McpServer,z).connect(t);}
      await t.handleRequest(req,res,b);return;
    }
    res.writeHead(404).end();
  });
  await new Promise(r=>http.listen(0,'127.0.0.1',r));const port=http.address().port;
  const opened=[];const {registered:tools,hooks}=fakeHooks({openUrl:async u=>{opened.push(u);}});
  const srv=new Server(core.parseServers({mcpServers:{secure:{url:`http://127.0.0.1:${port}/mcp`}}})[0],hooks);
  await assert.rejects(()=>srv.connect(true),/需要授权/);
  assert.equal(srv.status,'needs-auth');assert.equal(registered,1);assert.equal(opened.length,1);
  const auth=new URL(srv.authUrl);challenge=auth.searchParams.get('code_challenge');
  assert.equal(auth.searchParams.get('code_challenge_method'),'S256');assert.equal(auth.searchParams.get('redirect_uri'),'http://127.0.0.1:47816/mcp/oauth/callback');
  assert.equal(auth.searchParams.get('state'),srv.pendingState);
  await srv.finishAuth('good-code');
  assert.equal(srv.status,'connected');assert.deepEqual(tools.get('secure').sort(),['add_tool','echo']);
  assert.ok(JSON.parse(hooks.secret.store.get('secureoauth.tokens')).access_token==='tok-123','token persisted via secret hook');
  await srv.dispose();http.closeAllConnections?.();await new Promise(r=>http.close(r));
});
