import { defineTool } from '@deepseek-ai/dsh-tools';
import type { Context } from '../../node-host/src/platform.js';
import { createServer, type Server as HttpServer } from 'node:http';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { parseServers, redactConfig, toolName, toolParameters, looseParameters, renderContent,
  serverName, type ServerConfig, type Data } from './core.js';
import { Server, type McpTool } from './manager.js';
import { ResourceTriggers } from './resource-triggers.js';
import { McpLifecycle, wakeProfile } from './lifecycle.js';
import { createHash } from 'node:crypto';
import { previewFrame, viewportInputTool, ViewportControl, type ViewFrame } from './viewport.js';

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

export async function connectRegistry(ctx: Context, syncLifecycleTools: () => void) {
 const bridge=ctx.androidBridge;const home=bridge.bootstrap.selfHome??join(bridge.bootstrap.home,'hoshino');const dir=join(home,'mcp');
 const lifecycle=new Map<string,McpLifecycle>();
 const servers=new Map<string,Server>();const toolIndex=new Map<string,{server:string;tool:string}>();
 let disposed=false;
 const viewControl=new ViewportControl();
 const resourceRules=new ResourceTriggers(join(dir,'resource-triggers.json'));
 const applyRules=(server:Server)=>{
  void resourceRules.activate(server).catch(()=>server.log('无法恢复资源触发规则'));
 };
 const onResourceUpdate=(server:Server,uri:string)=>{
  try {
   const rule=resourceRules.reserve(server.name,uri,Date.now());
   if(rule)ctx.hoshinoWorkflows.manage('run-direct',{
    id:rule.workflow,revision:rule.revision,input:{event:{server:server.name,uri}},
   });
  } catch { server.log('本次资源变更未启动流程，请检查联动规则'); }
 };
 const controllable=(server:Server)=>server.tools.some(tool=>tool.name===viewportInputTool)
   && !server.config.disabledTools.includes(viewportInputTool);
 const previews=new Map<string,{id:string;server:string;uri:string;at:number;revision:number;frame:ViewFrame}>();
 let previewRevision=0;
 const previewSource=(entry:NonNullable<ReturnType<typeof previews.get>>) => ({
  id:entry.id, title:servers.get(entry.server)?.serverInfo.name ?? entry.server,
  server:entry.server, uri:entry.uri, tool:entry.id, interactive:!!servers.get(entry.server) && controllable(servers.get(entry.server)!),
 });
 const publishFrame=async(entry:NonNullable<ReturnType<typeof previews.get>>)=>{
  await bridge.call('mcp-live-source',previewSource(entry)).catch(()=>{});
 };
 async function rememberPreview(server:Server,id:string,parts:unknown,uri?:string,announce=true){
  const frame=previewFrame(parts);
  if(!frame)return;
  const entry={id,server:server.name,uri:uri ?? `mcp://${server.name}/${id}`,at:Date.now(),revision:++previewRevision,frame};
  previews.delete(id);previews.set(id,entry);
  while(previews.size>6)previews.delete(previews.keys().next().value!);
  if(announce && frame.kind==='image')await publishFrame(entry);
  return entry;
 }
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
  if(want&&!genericRelease){const a=ctx.tools.register(defineTool({name:'mcp_resources',description:'List MCP resources and templates, or read a resource by server and URI.',parameters:{server:{type:'string'},uri:{type:'string'}} as any,output:text,execute:(async(args:Data)=>out(await resources(args))) as any}));
   const b=ctx.tools.register(defineTool({name:'mcp_prompts',description:'Prompt templates exposed by connected MCP servers. No name: list prompts (optionally of one server). With server + name (+ arguments object of strings): get the rendered prompt messages. Read-only.',parameters:{server:{type:'string'},name:{type:'string'},arguments:{type:'object',additionalProperties:true}} as any,output:text,execute:(async(args:Data)=>out(await prompts(args))) as any}));
   genericRelease=()=>{a();b();};}
  else if(!want&&genericRelease){genericRelease();genericRelease=undefined;}
 };
 const toolCache=(server:Server)=>join(dir,`tools-${server.name}-${createHash('sha256').update(JSON.stringify([server.config.transport,server.config.url,server.config.command,server.config.args])).digest('hex').slice(0,16)}.json`);
 const registerTools=(server:Server,tools:McpTool[])=>{
  if(server.client)void mkdir(dir,{recursive:true}).then(()=>writeFile(toolCache(server),JSON.stringify(tools),{mode:0o600})).catch(()=>{});
  const releases:(()=>void)[]=[];
  for(const t of tools){
   if(t.name===viewportInputTool) continue;
   const id=toolName(server.name,t.name);if(toolIndex.has(id)&&toolIndex.get(id)!.server!==server.name)continue;
   const description=`[MCP ${server.name}] ${t.title&&t.title!==t.name?t.title+' — ':''}${String(t.description??t.name)}`.slice(0,1500);
   const execute=(async(args:Data,exec:any)=>{
    await viewControl.waitForUser(server.name,exec?.signal);
    const run=()=>viewControl.run(server.name,false,()=>server.callTool(t.name,args??{},exec?.signal));
    const result=await life(server).run(run) as Data;
    const rendered=renderContent(result);
    if(rendered.isError)throw Error(rendered.text.slice(0,4000));
    const workflow=exec?.callId?ctx.get('hoshinoWorkflows')?.currentStep(exec.agent?.id,id,exec.callId):undefined;
    if (workflow && result.structuredContent != null) {
      const structured=JSON.stringify(result.structuredContent);
      if (Buffer.byteLength(structured)>96_000) throw Error('MCP 返回的结构化数据太大，未继续执行流程');
      return structured;
    }
    await rememberPreview(server,id,result.content);
    return rendered.text;
   }) as any;
   let def:any;
   try{def=defineTool({name:id,description,parameters:toolParameters(t.inputSchema) as any,output:text,execute});}
   catch(e){server.log(`工具 ${t.name} 的参数 schema 超出内核支持范围，按宽松 json 注册：${(e as Error).message.slice(0,200)}`);
    try{def=defineTool({name:id,description,parameters:looseParameters(t.inputSchema) as any,output:text,execute});}catch{server.log(`工具 ${t.name} 无法注册`);continue;}}
   try{releases.push(ctx.tools.register(def));toolIndex.set(id,{server:server.name,tool:t.name});releases.push(()=>{if(toolIndex.get(id)?.server===server.name)toolIndex.delete(id);});}
   catch(e){server.log(`工具 ${t.name} 注册失败：${(e as Error).message.slice(0,200)}`);}
  }
  return ()=>{for(const r of releases.splice(0))try{r();}catch{}};
 };
 const hooks={registerTools,capabilitiesChanged:()=>{syncGeneric();for(const server of servers.values())applyRules(server);},connected:applyRules,resourceUpdated:onResourceUpdate,secret,registry,oauthPort:OAUTH_PORT,clientVersion:'0.2.1-m2.31',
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
 const life=(server:Server)=>{
  let state=lifecycle.get(server.name);
  if(!state){
   state=new McpLifecycle({
    connect:()=>server.connect(), connected:()=>server.status==='connected',
    needsAuth:()=>server.status==='needs-auth', disconnect:()=>server.stop('idle'),
    changed:phase=>{void bridge.call('mcp-wake-progress',{server:server.name,phase}).catch(()=>{});},
    ready:async uri=>{
     if(!server.resources.some(row=>row.uri===uri))return;
     const result=await server.request<Data>(client=>client.readResource({uri},undefined,{timeout:8000}));
     await rememberPreview(server,toolName(server.name,'resource'),result.contents,uri);
    },
   });
   lifecycle.set(server.name,state);
  }
  return state;
 };
 const configureLife=async(server:Server)=>{
  const body=await bridge.call<Data>('mcp-wake-profile',{server:server.name}).catch(()=>undefined);
  life(server).configure(typeof body?.value==='string'?wakeProfile(body.value):undefined);
 };
 const reconcile=async(rows:ServerConfig[],connect=true)=>{
  const next=new Map(rows.map(r=>[r.name,r]));
  for(const [n,s]of servers)if(!next.has(n)){servers.delete(n);lifecycle.get(n)?.dispose();lifecycle.delete(n);await s.dispose();}
  for(const c of rows){
   const s=servers.get(c.name);
   if(s&&sameConnection(s.config,c)){s.config=c;s.publishTools();await configureLife(s);continue;}
   if(s){servers.delete(c.name);lifecycle.get(c.name)?.dispose();lifecycle.delete(c.name);await s.dispose();}
   const fresh=new Server(c,hooks);servers.set(c.name,fresh);
   await configureLife(fresh);
   if(!connect||!c.enabled)continue;
   if(life(fresh).configured){
    try{
     const cached:unknown=JSON.parse(await readFile(toolCache(fresh),'utf8'));
     if(Array.isArray(cached)&&cached.length<=1024){
      fresh.tools=cached.filter(row=>row&&typeof row.name==='string');
      fresh.publishTools();
     }
    }catch{}
   }else void fresh.connect().catch(()=>{});
  }
  syncGeneric();
 };
 const reload=async()=>{await reconcile(await loadConfig());syncLifecycleTools();return status();};
 const status=(name?:string)=>({servers:[...servers.values()].filter(s=>!name||s.name===name).map(s=>({...s.summary(),config:redactConfig(s.config),power:life(s).status(),logs:s.logs.slice(-40)})),oauthCallback:`http://127.0.0.1:${OAUTH_PORT}/mcp/oauth/callback`});
 const need=(name:unknown)=>{const s=servers.get(serverName(name));if(!s)throw Error(`没有名为 ${String(name)} 的 MCP 服务器（mcp_servers 可查看）`);return s;};
 const resources=async(args:Data)=>{
  if(args.uri){const s=need(args.server);const r:any=await s.request(c=>c.readResource({uri:String(args.uri)}));
   await rememberPreview(s,toolName(s.name,'resource'),r.contents,String(args.uri));
   return (r.contents??[]).map((x:Data)=>typeof x.text==='string'?`[${x.uri}]\n${x.text}`:`[${x.uri} ${x.mimeType??''} 二进制 ${Math.round(String(x.blob??'').length*3/4)} 字节]`).join('\n\n').slice(0,200000)||'(空)';}
  const rows=[...servers.values()].filter(s=>!args.server||s.name===serverName(args.server));
  return rows.map(s=>({server:s.name,resources:s.resources.slice(0,200).map(r=>({uri:r.uri,name:r.name,mimeType:r.mimeType,description:r.description})),templates:s.templates.slice(0,50).map(t=>({uriTemplate:t.uriTemplate,name:t.name,description:t.description}))}));
 };
 const prompts=async(args:Data)=>{
  if(args.name){const s=need(args.server);const a:Record<string,string>={};for(const [k,v]of Object.entries(args.arguments??{}))a[k]=String(v);const r:any=await s.request(c=>c.getPrompt({name:String(args.name),arguments:a}));
   return [r.description?`# ${r.description}`:'',...(r.messages??[]).map((m:Data)=>`[${m.role}] ${m.content?.type==='text'?m.content.text:JSON.stringify(m.content)}`)].filter(Boolean).join('\n\n');}
  return [...servers.values()].filter(s=>!args.server||s.name===serverName(args.server)).map(s=>({server:s.name,prompts:s.prompts.map(p=>({name:p.name,description:p.description,arguments:p.arguments}))}));
 };
  return {
    status, need, life, configureLife, viewControl, servers, controllable,
    previews, previewSource, resourceRules, ctx, rememberPreview, publishFrame, reload,
    ensureOauth, hooks, bridge, toolIndex, lifecycle, savePids, text,
    out,
    get disposed() { return disposed; },
    set disposed(value: typeof disposed) { disposed = value; },
    get genericRelease() { return genericRelease; },
    get oauthServer() { return oauthServer; },
    get pids() { return pids; },
    set pids(value: typeof pids) { pids = value; },
  };
}

export type RegistryBinding = Awaited<ReturnType<typeof connectRegistry>>;
