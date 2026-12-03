import {defineTool} from '@deepseek-ai/dsh-tools';
import type {Context} from '../../node-host/src/platform.js';
import {createServer,type Server as HttpServer} from 'node:http';
import {readFile,writeFile,mkdir,readdir} from 'node:fs/promises';
import {readFileSync,readdirSync} from 'node:fs';
import {join} from 'node:path';
import {parseServers,redactConfig,toolName,toolParameters,looseParameters,renderContent,serverName,type ServerConfig,type Data} from './core.js';
import {Server,type McpTool} from './manager.js';

/**
 * m2.31 MCP（Model Context Protocol）客户端插件。
 * 配置存在 App（Android Keystore 加密密钥），经桥 `mcp-config` 同步给内核；每台服务器的工具动态注册成
 * `mcp__<server>__<tool>`，tools/list_changed 时刷新。资源 / 提示词以通用工具 mcp_resources / mcp_prompts 暴露。
 * 管理工具 mcp_servers（只读）/ mcp_add / mcp_remove / mcp_restart。MCP 工具默认走现有审批（android-policy），
 * 用户在 App 里把服务器设为「信任」后免审批（AI 不能自己设信任）。详见 docs/m2.31-mcp.md。
 */
export const name='hoshino-mcp';
export const inject=['tools','androidBridge'];
export interface HoshinoMcp{invoke(op:string,args:Data):Promise<any>;trusted(tool:string):boolean;describe(tool:string):{server:string;tool:string}|undefined}
declare module '@deepseek-ai/cordis'{interface Context{hoshinoMcp:HoshinoMcp}}
const OAUTH_PORT=47816;
const out=(v:unknown)=>typeof v==='string'?v:JSON.stringify(v);
const text={schema:{type:'string'} as const,render:(_:unknown,value:string)=>[{type:'text' as const,text:value}]};

/** /proc 里 pid 的所有子孙（深度优先，先杀叶子）。 */
export function descendants(pid:number):number[]{
 const parent=new Map<number,number[]>();
 for(const d of (()=>{try{return readdirSync('/proc');}catch{return [];}})()){if(!/^\d+$/.test(d))continue;try{const stat=readFileSync(`/proc/${d}/stat`,'utf8');const ppid=Number(stat.slice(stat.lastIndexOf(')')+2).split(' ')[1]);(parent.get(ppid)??parent.set(ppid,[]).get(ppid)!).push(Number(d));}catch{}}
 const outList:number[]=[];const walk=(p:number,depth:number)=>{if(depth>20)return;for(const c of parent.get(p)??[]){walk(c,depth+1);outList.push(c);}};walk(pid,0);return outList;
}
const kill=(pid:number)=>{try{process.kill(pid,'SIGTERM');}catch{}};

export async function apply(ctx:Context){
 const bridge=ctx.androidBridge;const home=bridge.bootstrap.selfHome??join(bridge.bootstrap.home,'hoshino');const dir=join(home,'mcp');
 const servers=new Map<string,Server>();const toolIndex=new Map<string,{server:string;tool:string}>();
 let disposed=false;
 // ---- 孤儿子进程：上次内核被强杀留下的 stdio 服务器，按 pid 文件 + cmdline 核对后收掉 ----
 const pidFile=join(dir,'pids.json');let pids:Data={};
 const cmdline=(pid:number)=>{try{return readFileSync(`/proc/${pid}/cmdline`,'utf8').replace(/\0/g,' ').trim().slice(0,200);}catch{return '';}};
 const savePids=()=>{void mkdir(dir,{recursive:true}).then(()=>writeFile(pidFile,JSON.stringify(pids))).catch(()=>{});};
 try{const old=JSON.parse(await readFile(pidFile,'utf8')) as Data;for(const [pid,cmd]of Object.entries(old)){const n=Number(pid);if(n>1&&cmd&&cmdline(n)===cmd){for(const c of descendants(n))kill(c);kill(n);console.error(`hoshino-mcp: cleaned orphan stdio server pid ${n}`);}}if(Object.keys(old).length)savePids();}catch{}
 // ---- npm / uv 镜像：proot 里直连 registry.npmjs.org 在国内常被重置，先测速，npmmirror 更快就用它（与 m2.29 市场同一套源） ----
 let registryEnv:Promise<Record<string,string>>|undefined;
 const probe=async(url:string)=>{const t=Date.now();const r=await fetch(url,{method:'GET',signal:AbortSignal.timeout(4000)});if(!r.ok&&r.status!==404)throw Error(String(r.status));return Date.now()-t;};
 const registry=()=>registryEnv??=(async():Promise<Record<string,string>>=>{
  const cands=[{id:'npmjs',npm:'https://registry.npmjs.org/'},{id:'npmmirror',npm:'https://registry.npmmirror.com/'}];
  const timed=await Promise.all(cands.map(async c=>({c,ms:await probe(c.npm+'-/ping').catch(()=>Infinity)})));
  const best=timed.sort((a,b)=>a.ms-b.ms)[0]!;
  if(!Number.isFinite(best.ms)||best.c.id==='npmjs')return {};
  return {npm_config_registry:best.c.npm,UV_DEFAULT_INDEX:'https://pypi.tuna.tsinghua.edu.cn/simple',UV_INDEX_URL:'https://pypi.tuna.tsinghua.edu.cn/simple',PIP_INDEX_URL:'https://pypi.tuna.tsinghua.edu.cn/simple'};
 })();
 // ---- 秘密（OAuth 令牌等）：App 侧 Keystore 加密存 ----
 const secretCache=new Map<string,string|undefined>();
 const secret={
  async get(server:string,key:string){const k=server+'\n'+key;if(secretCache.has(k))return secretCache.get(k);const r=await bridge.call<Data>('mcp-secret',{op:'get',server,key}).catch(():Data=>({}));const v=typeof r?.value==='string'?r.value:undefined;secretCache.set(k,v);return v;},
  async put(server:string,key:string,value:string|undefined){secretCache.set(server+'\n'+key,value);await bridge.call('mcp-secret',{op:value===undefined?'delete':'put',server,key,...(value===undefined?{}:{value})}).catch(()=>{});},
 };
 // ---- 工具注册 ----
 let genericRelease:(()=>void)|undefined;
 const syncGeneric=()=>{
  const want=[...servers.values()].some(s=>s.resources.length||s.templates.length||s.prompts.length);
  if(want&&!genericRelease){const a=ctx.tools.register(defineTool({name:'mcp_resources',description:'Resources exposed by connected MCP servers. No uri: list resources and URI templates (optionally of one server). With server + uri: read that resource. Read-only.',parameters:{server:{type:'string'},uri:{type:'string'}} as any,output:text,execute:(async(args:Data)=>out(await resources(args))) as any}));
   const b=ctx.tools.register(defineTool({name:'mcp_prompts',description:'Prompt templates exposed by connected MCP servers. No name: list prompts (optionally of one server). With server + name (+ arguments object of strings): get the rendered prompt messages. Read-only.',parameters:{server:{type:'string'},name:{type:'string'},arguments:{type:'object',additionalProperties:true}} as any,output:text,execute:(async(args:Data)=>out(await prompts(args))) as any}));
   genericRelease=()=>{a();b();};}
  else if(!want&&genericRelease){genericRelease();genericRelease=undefined;}
 };
 const registerTools=(server:Server,tools:McpTool[])=>{
  const releases:(()=>void)[]=[];
  for(const t of tools){
   const id=toolName(server.name,t.name);if(toolIndex.has(id)&&toolIndex.get(id)!.server!==server.name)continue;
   const description=`[MCP ${server.name}] ${t.title&&t.title!==t.name?t.title+' — ':''}${String(t.description??t.name)}`.slice(0,1500);
   const execute=(async(args:Data,exec:any)=>{const r=renderContent(await server.callTool(t.name,args??{},exec?.signal) as Data);if(r.isError)throw Error(r.text.slice(0,4000));return r.text;}) as any;
   let def:any;
   try{def=defineTool({name:id,description,parameters:toolParameters(t.inputSchema) as any,output:text,execute});}
   catch(e){server.log(`工具 ${t.name} 的参数 schema 超出内核支持范围，按宽松 json 注册：${(e as Error).message.slice(0,200)}`);
    try{def=defineTool({name:id,description,parameters:looseParameters(t.inputSchema) as any,output:text,execute});}catch{server.log(`工具 ${t.name} 无法注册`);continue;}}
   try{releases.push(ctx.tools.register(def));toolIndex.set(id,{server:server.name,tool:t.name});releases.push(()=>{if(toolIndex.get(id)?.server===server.name)toolIndex.delete(id);});}
   catch(e){server.log(`工具 ${t.name} 注册失败：${(e as Error).message.slice(0,200)}`);}
  }
  return ()=>{for(const r of releases.splice(0))try{r();}catch{}};
 };
 const hooks={registerTools,capabilitiesChanged:syncGeneric,secret,registry,oauthPort:OAUTH_PORT,clientVersion:'0.2.1-m2.31',
  openUrl:async(url:string)=>{await bridge.call('mcp-open-url',{url});},
  pids:({add,remove}:{add?:number;remove?:number})=>{if(add)pids[add]=cmdline(add);if(remove)delete pids[remove];savePids();},
  killDescendants:(pid:number)=>{for(const c of descendants(pid))kill(c);}};
 // ---- OAuth 回环回调（http://127.0.0.1:47816/mcp/oauth/callback；浏览器跳回本机，proot 与系统共用网络） ----
 let oauthServer:HttpServer|undefined;
 const ensureOauth=()=>new Promise<void>((accept,reject)=>{
  if(oauthServer?.listening)return accept();
  oauthServer=createServer(async(req,res)=>{
   const u=new URL(req.url??'/','http://127.0.0.1');const page=(title:string,body:string)=>res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'}).end(`<!doctype html><meta name=viewport content="width=device-width"><title>${title}</title><body style="font-family:sans-serif;padding:32px"><h2>${title}</h2><p>${body}</p></body>`);
   if(u.pathname!=='/mcp/oauth/callback'){res.writeHead(404).end();return;}
   const state=u.searchParams.get('state')??'';const code=u.searchParams.get('code');const server=[...servers.values()].find(s=>s.status==='needs-auth'&&(!state||s.pendingState===state));
   if(u.searchParams.get('error')){page('授权未完成',String(u.searchParams.get('error_description')??u.searchParams.get('error')).replace(/[<>&]/g,''));return;}
   if(!server||!code){page('授权链接已失效','请回到 Hoshino 在 MCP 服务器详情里重新点「授权」。');return;}
   try{await server.finishAuth(code);page('授权完成','已连接 MCP 服务器 '+server.name+'，可以回到 Hoshino 了。');}
   catch(e){page('授权失败',String((e as Error).message).replace(/[<>&]/g,'').slice(0,300));}
  });
  oauthServer.once('error',reject);oauthServer.listen(OAUTH_PORT,'127.0.0.1',()=>accept());oauthServer.unref();
 });
 // ---- 配置同步 ----
 const loadConfig=async():Promise<ServerConfig[]>=>{const r=await bridge.call<Data>('mcp-config',{op:'list'});const map=r?.mcpServers??{};const rows:ServerConfig[]=[];for(const [n,row]of Object.entries(map)){try{rows.push(...parseServers({mcpServers:{[n]:row}}));}catch(e){console.error('hoshino-mcp: skip invalid server '+serverName(n));}}return rows;};
 const sameConnection=(a:ServerConfig,b:ServerConfig)=>{const strip=(c:ServerConfig)=>JSON.stringify({...c,trusted:false,disabledTools:[]});return strip(a)===strip(b);};
 const reconcile=async(rows:ServerConfig[],connect=true)=>{
  const next=new Map(rows.map(r=>[r.name,r]));
  for(const [n,s]of servers)if(!next.has(n)){servers.delete(n);await s.dispose();}
  for(const c of rows){
   const s=servers.get(c.name);
   if(s&&sameConnection(s.config,c)){s.config=c;s.publishTools();continue;}
   if(s){servers.delete(c.name);await s.dispose();}
   const fresh=new Server(c,hooks);servers.set(c.name,fresh);
   if(connect&&c.enabled)void fresh.connect().catch(()=>{});
  }
  syncGeneric();
 };
 const reload=async()=>{await reconcile(await loadConfig());return status();};
 const status=(name?:string)=>({servers:[...servers.values()].filter(s=>!name||s.name===name).map(s=>({...s.summary(),config:redactConfig(s.config),logs:s.logs.slice(-40)})),oauthCallback:`http://127.0.0.1:${OAUTH_PORT}/mcp/oauth/callback`});
 const need=(name:unknown)=>{const s=servers.get(serverName(name));if(!s)throw Error(`没有名为 ${String(name)} 的 MCP 服务器（mcp_servers 可查看）`);return s;};
 const resources=async(args:Data)=>{
  if(args.uri){const s=need(args.server);const r:any=await s.request(c=>c.readResource({uri:String(args.uri)}));return (r.contents??[]).map((x:Data)=>typeof x.text==='string'?`[${x.uri}]\n${x.text}`:`[${x.uri} ${x.mimeType??''} 二进制 ${Math.round(String(x.blob??'').length*3/4)} 字节]`).join('\n\n').slice(0,200000)||'(空)';}
  const rows=[...servers.values()].filter(s=>!args.server||s.name===serverName(args.server));
  return rows.map(s=>({server:s.name,resources:s.resources.slice(0,200).map(r=>({uri:r.uri,name:r.name,mimeType:r.mimeType,description:r.description})),templates:s.templates.slice(0,50).map(t=>({uriTemplate:t.uriTemplate,name:t.name,description:t.description}))}));
 };
 const prompts=async(args:Data)=>{
  if(args.name){const s=need(args.server);const a:Record<string,string>={};for(const [k,v]of Object.entries(args.arguments??{}))a[k]=String(v);const r:any=await s.request(c=>c.getPrompt({name:String(args.name),arguments:a}));
   return [r.description?`# ${r.description}`:'',...(r.messages??[]).map((m:Data)=>`[${m.role}] ${m.content?.type==='text'?m.content.text:JSON.stringify(m.content)}`)].filter(Boolean).join('\n\n');}
  return [...servers.values()].filter(s=>!args.server||s.name===serverName(args.server)).map(s=>({server:s.name,prompts:s.prompts.map(p=>({name:p.name,description:p.description,arguments:p.arguments}))}));
 };
 const invoke=async(op:string,args:Data):Promise<any>=>{
  switch(op){
   case 'status':return status(args.name?serverName(args.name):undefined);
   case 'reload':return reload();
   case 'restart':{const s=need(args.name);s.restarts=[];await s.stop('stopped');if(s.config.transport==='http')await ensureOauth().catch(()=>{});await s.connect(true).catch(()=>{});return status(s.name).servers[0];}
   case 'authorize':{const s=need(args.name);await ensureOauth();s.restarts=[];await s.stop('stopped');await s.connect(true).catch(()=>{});if(s.authUrl)await hooks.openUrl(s.authUrl).catch(()=>{});return status(s.name).servers[0];}
   case 'stop':{const s=need(args.name);await s.stop('stopped');return status(s.name).servers[0];}
   case 'logs':return {name:need(args.name).name,logs:need(args.name).logs};
   case 'add':{
    const rows=args.json!==undefined?parseServers(args.json):parseServers({mcpServers:{[String(args.name??'server')]:{command:args.command,args:args.args,env:args.env,url:args.url,headers:args.headers,type:args.transport,cwd:args.cwd}}});
    // AI 加的服务器一律不信任（免审批只能由用户在 App 里打开）。
    const saved=await bridge.call<Data>('mcp-config',{op:'put',servers:rows.map(r=>({...r,trusted:false})),source:args.source??'agent'});
    await reload();const names=rows.map(r=>r.name);
    await Promise.all(names.map(n=>servers.get(n)?.connect(true).catch(()=>{})));
    return {added:names,saved:saved?.ok!==false,servers:status().servers.filter(s=>names.includes(s.name)).map(({logs,...s})=>({...s,logs:logs.slice(-8)}))};
   }
   case 'remove':{const n=need(args.name).name;await bridge.call('mcp-config',{op:'remove',name:n});await reload();return {removed:n};}
   default:throw Error('Unknown MCP operation '+op);
  }
 };
 ctx.provide('hoshinoMcp',{invoke,trusted:(tool:string)=>{const hit=toolIndex.get(tool);return !!hit&&servers.get(hit.server)?.config.trusted===true;},describe:(tool:string)=>toolIndex.get(tool)});
 // ---- 管理工具 ----
 const tool=(name:string,description:string,parameters:Data,run:(args:Data)=>Promise<unknown>)=>ctx.tools.register(defineTool({name,description,parameters:parameters as any,output:text,execute:(async(args:Data)=>out(await run(args??{}))) as any}));
 tool('mcp_servers','List configured MCP servers: transport (stdio/http, streamable or legacy sse), connection status, error, tools (callable as mcp__<server>__<tool>), resource/prompt counts and the log tail; secrets are masked. name: one server. Read-only.',{name:{type:'string'}},async a=>status(a.name?serverName(a.name):undefined));
 tool('mcp_add','Add (or replace) MCP servers and connect them. Either json: a standard config such as {"mcpServers":{"name":{"command":"npx","args":["-y","@modelcontextprotocol/server-filesystem","/root/workspace"],"env":{}}}} or {"mcpServers":{"name":{"url":"https://host/mcp","headers":{"Authorization":"Bearer …"}}}} (Claude Desktop / Cursor format, string or object); or name + command/args/env for a local stdio server (runs inside the Alpine Linux environment; npx/uvx work) or name + url/headers (+ transport auto|http|sse) for a remote server. Remote URLs must be public https (http only for 127.0.0.1/localhost); LAN addresses are refused. Remote servers needing OAuth open a browser sign-in.',
  {json:{type:'json'},name:{type:'string'},command:{type:'string'},args:{type:'array',items:{type:'string'}},env:{type:'object',additionalProperties:true},cwd:{type:'string'},url:{type:'string'},headers:{type:'object',additionalProperties:true},transport:{type:'string',enum:['auto','http','sse']}},a=>invoke('add',a));
 tool('mcp_remove','Remove an MCP server: disconnect it, stop its process and delete its saved configuration and tokens.',{name:{type:'string',required:true}},a=>invoke('remove',a));
 tool('mcp_restart','Reconnect an MCP server (restarts a stdio process, re-detects the HTTP transport). authorize=true starts the browser OAuth sign-in for a remote server that needs it.',{name:{type:'string',required:true},authorize:{type:'boolean'}},a=>invoke(a.authorize===true?'authorize':'restart',a));
 // ---- 启动：等 App 就绪后拉配置并连接 ----
 // 安全模式（内核恢复模式）不启动任何用户配置的 MCP 服务器。
 void bridge.whenReady.then(async()=>{if(disposed||bridge.bootstrap.safeMode===true)return;await reload();}).catch((e:unknown)=>console.error('hoshino-mcp: config load failed '+String((e as Error)?.message??e).slice(0,200)));
 ctx.effect(()=>()=>{disposed=true;genericRelease?.();oauthServer?.close();return Promise.all([...servers.values()].map(s=>s.dispose().catch(()=>{}))).then(()=>{servers.clear();if(Object.keys(pids).length){pids={};savePids();}});});
}
