/**
 * m2.31 MCP 连接管理：每台服务器一个官方 SDK Client。
 * - stdio：StdioClientTransport 起子进程（proot Alpine 里的 npx / uvx / 任意命令），stderr 收进日志尾部；
 * - 远程：Streamable HTTP（2025-03-26 起，Mcp-Session-Id / SSE 流式响应由 SDK 处理）；mode=auto 时 POST initialize
 *   得到 400/404/405 就按规范「Backwards Compatibility」回退旧版 HTTP+SSE（GET 等 endpoint 事件）；
 * - 401 → OAuth 2.1（SDK 的 auth：受保护资源元数据发现、动态客户端注册、PKCE），浏览器授权回到本机回环端口；
 * - 意外断开自动重连（指数退避，10 分钟内最多 5 次）；会话 404 时重新 initialize 并重试一次；
 * - stdio 空闲 10 分钟自动停（工具仍保留，下次调用自动拉起），退后台/内核重启时随 ctx 清理，被强杀遗留的子进程下次启动按 pid 文件收掉。
 */
import {Client,StdioClientTransport,StreamableHTTPClientTransport,SSEClientTransport,UnauthorizedError,ToolListChangedNotificationSchema,ResourceListChangedNotificationSchema,ResourceUpdatedNotificationSchema,PromptListChangedNotificationSchema,getDefaultEnvironment} from './vendor/mcp-sdk.js';
import {lookup} from 'node:dns/promises';
import {checkUrl,isLoopback,isPrivateAddress,redactText,secretsOf,restartAllowed,backoffMs,type ServerConfig,type Data} from './core.js';

export type Status='disabled'|'idle'|'connecting'|'connected'|'needs-auth'|'error'|'stopped';
export interface McpTool{name:string;description?:string;inputSchema?:Data;annotations?:Data;title?:string}
export interface Hooks{
 /** 把一台服务器的工具注册成 AI 工具，返回注销函数。 */
 registerTools(server:Server,tools:McpTool[]):()=>void;
 /** 资源/提示词能力有无变化时通知（index 决定要不要挂通用工具）。 */
 capabilitiesChanged?():void;
 connected?(server:Server):void;
 resourceUpdated?(server:Server,uri:string):void;
 /** OAuth 等需要持久化的秘密（App 侧 Keystore 加密存）。 */
 secret:{get(server:string,key:string):Promise<string|undefined>;put(server:string,key:string,value:string|undefined):Promise<void>};
 openUrl(url:string):Promise<void>;
 registry?():Promise<Record<string,string>>;
 pids?(change:{add?:number;remove?:number}):void;
 /** 关 stdio 子进程前先收掉它的子孙进程（npx → node 等），避免孤儿。 */
 killDescendants?(pid:number):void;
 oauthPort?:number;
 now?():number;
 clientVersion?:string;
}
const CLIENT_INFO=(v:string)=>({name:'hoshino-harness',title:'Hoshino Harness',version:v});
const IDLE_MS=10*60*1000;
const LOG_LINES=200;

/** 本机回环地址才允许 http；远程主机解析出的所有地址都必须是公网（防 DNS 重绑定指向局域网）。 */
export async function assertPublicHost(url:string):Promise<void>{
 const problem=checkUrl(url);if(problem)throw Error(problem);
 const host=new URL(url).hostname.replace(/^\[|\]$/g,'');
 if(isLoopback(host))return;
 const rows=await lookup(host,{all:true}).catch(()=>[] as {address:string}[]);
 for(const r of rows)if(isPrivateAddress(r.address)||(isLoopback(r.address)))throw Error(`域名 ${host} 解析到私有/本机地址 ${r.address}，已拒绝`);
}
/** 给 SDK 用的 fetch：手动跟随重定向，每一跳都过地址校验。 */
export function guardedFetch(base:typeof fetch=fetch):typeof fetch{
 return (async(input:any,init?:any)=>{
  let url=typeof input==='string'?input:input instanceof URL?input.href:input.url;let opts={...(init??{}),redirect:'manual' as const};
  for(let hop=0;hop<6;hop++){
   await assertPublicHost(url);
   const res=await base(url,opts);
   if(res.status>=300&&res.status<400&&res.headers.get('location')){url=new URL(res.headers.get('location')!,url).href;if(res.status===303||((res.status===301||res.status===302)&&opts.method==='POST'))opts={...opts,method:'GET',body:undefined};continue;}
   return res;
  }
  throw Error('重定向次数过多');
 }) as typeof fetch;
}

export class Server{
 status:Status='idle';error='';kind:'stdio'|'streamable'|'sse'|''='';
 tools:McpTool[]=[];resources:Data[]=[];templates:Data[]=[];prompts:Data[]=[];
 capabilities:Data={};serverInfo:Data={};instructions='';
 logs:string[]=[];restarts:number[]=[];authUrl='';lastUsed=0;
 client?:any;transport?:any;private unregister?:()=>void;private closing=false;private connecting?:Promise<void>;private idle?:NodeJS.Timeout;private retry?:NodeJS.Timeout;private attempt=0;pid?:number;
 private readonly subscriptions=new Map<string,{revision:number;client:any;consumers:Set<string>}>();
 private resourceRevision=0;
 private oauthState='';private authTransport?:any;
 constructor(public config:ServerConfig,private hooks:Hooks){if(!config.enabled)this.status='disabled';}
 get name(){return this.config.name;}
 log(line:string){const secrets=secretsOf(this.config);for(const l of String(line).split(/\r?\n/))if(l.trim())this.logs.push(`${new Date(this.hooks.now?.()??Date.now()).toISOString().slice(11,19)} ${redactText(l,secrets).slice(0,600)}`);if(this.logs.length>LOG_LINES)this.logs.splice(0,this.logs.length-LOG_LINES);}
 /** 连接（已连上直接返回；并发调用共用一次）。interactive=用户/AI 主动发起：需要授权时直接打开浏览器。 */
 connect(interactive=false):Promise<void>{
  if(!this.config.enabled)return Promise.reject(Error(`MCP 服务器 ${this.name} 已停用`));
  if(this.status==='connected'&&this.client)return Promise.resolve();
  return this.connecting??=this.doConnect(interactive).finally(()=>{this.connecting=undefined;});
 }
 private newClient(){
  const client=new Client(CLIENT_INFO(this.hooks.clientVersion??'0.2.1'),{capabilities:{}});
  client.setNotificationHandler(ToolListChangedNotificationSchema,async()=>{this.log('收到 tools/list_changed，刷新工具');await this.refreshTools().catch(e=>this.log('刷新工具失败：'+e.message));});
  client.setNotificationHandler(ResourceListChangedNotificationSchema,async()=>{await this.refreshResources().catch(()=>{});});
  client.setNotificationHandler(ResourceUpdatedNotificationSchema,(notice:Data)=>{
   const resource=this.subscriptions.get(String(notice.params?.uri??''));
   if(resource&&resource.client===client){
    resource.revision=++this.resourceRevision;
    if(resource.consumers.has('workflow'))this.hooks.resourceUpdated?.(this,String(notice.params.uri));
   }
  });
  client.setNotificationHandler(PromptListChangedNotificationSchema,async()=>{await this.refreshPrompts().catch(()=>{});});
  return client;
 }
 private async stdioTransport(){
  const c=this.config;const registry=await this.hooks.registry?.().catch(()=>({}))??{};
  const inherited:Record<string,string>={};for(const [k,v]of Object.entries(process.env))if(v!==undefined&&!/^(DSH_|HOSHINO_)/.test(k))inherited[k]=v;
  const env={...getDefaultEnvironment(),...inherited,npm_config_yes:'true',npm_config_update_notifier:'false',npm_config_fund:'false',...registry,...(c.env??{})};
  const t=new StdioClientTransport({command:c.command!,args:c.args??[],env,stderr:'pipe',...(c.cwd?{cwd:c.cwd}:{})});
  t.stderr?.on('data',(chunk:Buffer)=>this.log('stderr: '+chunk.toString('utf8')));
  return t;
 }
 private authProvider(){
  const c=this.config;if(c.transport!=='http')return undefined;const port=this.hooks.oauthPort??47816;const self=this;const key=(k:string)=>`oauth.${k}`;
  const read=async(k:string)=>{const v=await self.hooks.secret.get(c.name,key(k));try{return v?JSON.parse(v):undefined;}catch{return undefined;}};
  const write=(k:string,v:unknown)=>self.hooks.secret.put(c.name,key(k),v===undefined?undefined:JSON.stringify(v));
  return {
   get redirectUrl(){return `http://127.0.0.1:${port}/mcp/oauth/callback`;},
   get clientMetadata(){return {client_name:'Hoshino Harness',redirect_uris:[`http://127.0.0.1:${port}/mcp/oauth/callback`],grant_types:['authorization_code','refresh_token'],response_types:['code'],token_endpoint_auth_method:c.oauth?.clientSecret?'client_secret_post':'none',...(c.oauth?.scope?{scope:c.oauth.scope}:{})};},
   state(){self.oauthState=Math.random().toString(36).slice(2)+Date.now().toString(36);return self.oauthState;},
   async clientInformation(){if(c.oauth?.clientId)return {client_id:c.oauth.clientId,...(c.oauth.clientSecret?{client_secret:c.oauth.clientSecret}:{})};return read('client');},
   async saveClientInformation(info:Data){await write('client',info);},
   async tokens(){return read('tokens');},
   async saveTokens(tokens:Data){await write('tokens',tokens);self.log('OAuth 令牌已保存（加密存于 App）');},
   async redirectToAuthorization(url:URL){self.authUrl=url.href;self.log('需要浏览器授权');},
   async saveCodeVerifier(v:string){await write('verifier',v);},
   async codeVerifier(){const v=await read('verifier');if(!v)throw Error('缺少 PKCE verifier，请重新授权');return v;},
   async invalidateCredentials(scope:string){if(scope==='all'||scope==='tokens')await write('tokens',undefined);if(scope==='all'||scope==='client')await write('client',undefined);if(scope==='all'||scope==='verifier')await write('verifier',undefined);},
  };
 }
 get pendingState(){return this.oauthState;}
 private httpTransport(kind:'streamable'|'sse'){
  const c=this.config;const url=new URL(c.url!);const requestInit={headers:{...(c.headers??{})}};const fetchFn=guardedFetch();const authProvider=this.authProvider();
  return kind==='streamable'?new StreamableHTTPClientTransport(url,{requestInit,fetch:fetchFn,authProvider}):new SSEClientTransport(url,{requestInit,fetch:fetchFn,authProvider,eventSourceInit:{fetch:fetchFn}});
 }
 private async doConnect(interactive:boolean){
  clearTimeout(this.retry);this.closing=false;this.status='connecting';this.error='';
  const c=this.config;const timeout=c.transport==='stdio'?Math.max(c.timeoutMs??0,180000):Math.max(c.timeoutMs??0,30000);
  try{
   if(c.transport==='stdio'){
    this.log(`启动 ${c.command} ${(c.args??[]).join(' ')}`);
    await this.attach(await this.stdioTransport(),'stdio',timeout);
   }else{
    await assertPublicHost(c.url!);
    const order:('streamable'|'sse')[]=c.mode==='sse'?['sse']:c.mode==='streamable'?['streamable']:['streamable','sse'];
    let last:unknown;
    for(const kind of order){
     try{await this.attach(this.httpTransport(kind),kind,timeout);last=undefined;break;}
     catch(e){
      last=e;if(e instanceof UnauthorizedError||(e as Data)?.code===401)throw e;
      const code=Number((e as Data)?.code);
      // 规范：POST InitializeRequest 返回 400/404/405 时回退旧版 HTTP+SSE。其它错误（网络、5xx）也试一次 SSE，便于对付不规范的老服务器。
      if(kind==='streamable'&&order.length>1){this.log(`Streamable HTTP 失败（${Number.isFinite(code)&&code>0?'HTTP '+code:(e as Error).message}），回退旧版 HTTP+SSE`);continue;}
      throw e;
     }
    }
    if(last)throw last;
   }
   this.attempt=0;this.status='connected';this.authUrl='';this.touch();
   // Discovery runs while still connecting; persisted subscriptions must wait for the live session.
   this.hooks.connected?.(this);
   this.log(`已连接（${this.kind}，协议 ${this.client?.getNegotiatedProtocolVersion?.()??''}）${this.serverInfo?.name?' · '+this.serverInfo.name+' '+(this.serverInfo.version??''):''}，工具 ${this.tools.length} 个`);
  }catch(e){
   await this.dropClient();
   if(e instanceof UnauthorizedError||(e as Data)?.code===401){
    this.status='needs-auth';this.error='需要授权：'+(this.authUrl?'在浏览器中完成登录':'服务器返回 401，请检查令牌/请求头');
    if(this.authUrl&&interactive)await this.hooks.openUrl(this.authUrl).catch(()=>{});
    throw Error(this.error);
   }
   this.status='error';this.error=redactText(String((e as Error)?.message??e),secretsOf(this.config)).slice(0,600);this.log('连接失败：'+this.error);
   throw Error(`MCP 服务器 ${this.name} 连接失败：${this.error}`);
  }
 }
 private async attach(transport:any,kind:'stdio'|'streamable'|'sse',timeout:number){
  const client=this.newClient();
  this.client=client;this.transport=transport;this.kind=kind;
  client.onclose=()=>{if(this.client!==client)return;const was=this.status;this.client=undefined;this.transport=undefined;if(this.pid){this.hooks.pids?.({remove:this.pid});this.pid=undefined;}
   if(this.closing||was!=='connected')return;this.status='error';this.error='连接意外断开';this.log('连接意外断开');this.scheduleRestart();};
  client.onerror=(e:Error)=>this.log('传输错误：'+(e?.message??e));
  try{await client.connect(transport,{timeout});}catch(e){if(this.client===client){this.client=undefined;this.transport=undefined;}if(e instanceof UnauthorizedError)this.authTransport=transport;try{await transport.close?.();}catch{}throw e;}
  if(kind==='stdio'&&transport.pid){this.pid=transport.pid;this.hooks.pids?.({add:transport.pid});}
  this.capabilities=client.getServerCapabilities?.()??{};this.serverInfo=client.getServerVersion?.()??{};this.instructions=String(client.getInstructions?.()??'').slice(0,2000);
  await this.refreshTools();await this.refreshResources().catch(()=>{});await this.refreshPrompts().catch(()=>{});
 }
 private scheduleRestart(){
  const now=this.hooks.now?.()??Date.now();
  if(!restartAllowed(this.restarts,now)){this.status='error';this.error='10 分钟内自动重启已达 5 次上限，已停止；可手动重连';this.log(this.error);return;}
  this.restarts.push(now);const wait=backoffMs(this.attempt++);this.log(`${Math.round(wait/1000)}s 后自动重连`);
  clearTimeout(this.retry);this.retry=setTimeout(()=>{void this.connect().catch(()=>{});},wait);this.retry.unref?.();
 }
 async refreshTools(){
  if(!this.client)return;const out:McpTool[]=[];
  if(this.capabilities?.tools||!this.capabilities||!Object.keys(this.capabilities).length){let cursor:string|undefined;for(let i=0;i<50;i++){const page=await this.client.listTools(cursor?{cursor}:{});out.push(...(page.tools??[]));cursor=page.nextCursor;if(!cursor)break;}}
  this.tools=out;this.publishTools();
 }
 publishTools(){this.unregister?.();this.unregister=undefined;const visible=this.tools.filter(t=>!this.config.disabledTools.includes(t.name));if(this.config.enabled&&visible.length)this.unregister=this.hooks.registerTools(this,visible);}
 async refreshResources(){if(!this.client||!this.capabilities?.resources){this.resources=[];this.templates=[];return;}const rows:Data[]=[];let cursor:string|undefined;for(let i=0;i<20;i++){const p=await this.client.listResources(cursor?{cursor}:{});rows.push(...(p.resources??[]));cursor=p.nextCursor;if(!cursor)break;}this.resources=rows;this.templates=(await this.client.listResourceTemplates({}).catch(()=>({resourceTemplates:[]}))).resourceTemplates??[];this.hooks.capabilitiesChanged?.();}
 async refreshPrompts(){if(!this.client||!this.capabilities?.prompts){this.prompts=[];return;}const rows:Data[]=[];let cursor:string|undefined;for(let i=0;i<20;i++){const p=await this.client.listPrompts(cursor?{cursor}:{});rows.push(...(p.prompts??[]));cursor=p.nextCursor;if(!cursor)break;}this.prompts=rows;this.hooks.capabilitiesChanged?.();}
 async watchResource(uri:string,consumer="viewport"){
  await this.connect();
  if(this.capabilities.resources?.subscribe!==true)return;
  const existing=this.subscriptions.get(uri);
  if(existing&&existing.client===this.client){
   existing.consumers.add(consumer);
   return existing.revision;
  }
  if(this.subscriptions.size>=4)return;
  const client=this.client;
  const resource={revision:++this.resourceRevision,client,consumers:new Set([consumer])};
  this.subscriptions.set(uri,resource);
  try { await client.subscribeResource({uri},{timeout:3000}); return resource.revision; }
  catch { if(this.subscriptions.get(uri)===resource)this.subscriptions.delete(uri); }
 }
 async unwatchResource(uri:string,consumer="viewport"){
  const resource=this.subscriptions.get(uri);
  if(!resource)return;
  resource.consumers.delete(consumer);
  if(resource.consumers.size>0)return;
  this.subscriptions.delete(uri);
  if(resource.client===this.client)await this.client.unsubscribeResource({uri},{timeout:3000}).catch(()=>{});
  this.touch();
 }
 private touch(){this.lastUsed=this.hooks.now?.()??Date.now();if(this.config.transport!=='stdio')return;clearTimeout(this.idle);this.idle=setTimeout(()=>{if(this.status==='connected'&&![...this.subscriptions.values()].some(row=>row.consumers.has('workflow'))){this.log('空闲 10 分钟，暂停子进程（下次调用自动拉起）');void this.stop('idle');}},IDLE_MS);this.idle.unref?.();}
 /** 带重连的请求：会话失效（404）或连接断了就重新 initialize 再试一次。 */
 async request<T>(fn:(client:any)=>Promise<T>, retry=true):Promise<T>{
  await this.connect();this.touch();
  try{return await fn(this.client);}
  catch(e){
   const code=Number((e as Data)?.code);const gone=code===404||!this.client||/session|not connected|closed/i.test(String((e as Error)?.message));
   if(!retry||!gone)throw e;this.log('会话失效或连接已断，重新连接后重试');await this.stop('stopped',false);await this.connect();return fn(this.client);
  }
 }
 callTool(name:string,args:Data,signal?:AbortSignal,retry=true){const timeout=this.config.timeoutMs??120000;return this.request(c=>c.callTool({name,arguments:args},undefined,{timeout,signal,resetTimeoutOnProgress:true,onprogress:()=>{}}),retry);}
 private async dropClient(){this.subscriptions.clear();const t=this.transport;if(this.pid)try{this.hooks.killDescendants?.(this.pid);}catch{}this.client=undefined;this.transport=undefined;if(t){try{await t.close();}catch{}}if(this.pid){this.hooks.pids?.({remove:this.pid});this.pid=undefined;}}
 /** 停止连接。keepTools=true（默认）时 AI 工具保留，下次调用自动重连。 */
 async stop(status:Status='stopped',keepTools=true){
  this.closing=true;clearTimeout(this.idle);clearTimeout(this.retry);
  const t=this.transport;
  // Streamable HTTP：按规范 DELETE 结束会话（服务器可回 405）。
  if(t&&this.kind==='streamable'&&t.sessionId)await Promise.race([t.terminateSession?.().catch(()=>{}),new Promise(r=>setTimeout(r,1500))]);
  await this.dropClient();
  if(!keepTools){this.unregister?.();this.unregister=undefined;}
  this.status=this.config.enabled?status:'disabled';this.closing=false;
 }
 async dispose(){await this.stop('stopped',false);}
 /** OAuth 回调拿到 code：用同一个 transport 换令牌，然后重新连接。 */
 async finishAuth(code:string){
  const t=this.authTransport??this.httpTransport(this.config.mode==='sse'?'sse':'streamable') as any;this.authTransport=undefined;
  await t.finishAuth(code);this.log('授权完成，重新连接');this.authUrl='';this.restarts=[];await this.connect(true);
 }
 summary(){return {name:this.name,transport:this.config.transport,kind:this.kind||undefined,status:this.status,error:this.error||undefined,trusted:this.config.trusted,enabled:this.config.enabled,
  tools:this.tools.map(t=>({name:t.name,title:t.title,description:String(t.description??'').slice(0,300),enabled:!this.config.disabledTools.includes(t.name),readOnly:t.annotations?.readOnlyHint===true})),
  resources:this.resources.length,prompts:this.prompts.length,server:this.serverInfo?.name?`${this.serverInfo.name} ${this.serverInfo.version??''}`.trim():undefined,needsAuth:this.status==='needs-auth',authUrl:this.authUrl||undefined};}
}
