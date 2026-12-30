
/**
 * m2.31 MCP（Model Context Protocol）客户端插件。
 * 配置存在 App（Android Keystore 加密密钥），经桥 `mcp-config` 同步给内核；每台服务器的工具动态注册成
 * `mcp__<server>__<tool>`，tools/list_changed 时刷新。资源 / 提示词以通用工具 mcp_resources / mcp_prompts 暴露。
 * 管理工具 mcp_servers（只读）/ mcp_add / mcp_remove / mcp_restart。MCP 工具默认走现有审批（android-policy），
 * 用户在 App 里把服务器设为「信任」后免审批（AI 不能自己设信任）。详见 docs/m2.31-mcp.md。
 */

import type {} from '../hoshino-workflows/index.js';
import { defineTool } from '@deepseek-ai/dsh-tools';
import type { Context } from '../../node-host/src/platform.js';
import { parseServers, toolName, serverName, type Data } from './core.js';
import { wakeProfile } from './lifecycle.js';
import { randomUUID } from 'node:crypto';
import { previewFrame, viewportEvent, viewportInputTool } from './viewport.js';

import { connectRegistry } from './mcp-connections.js';

/**
 * m2.31 MCP（Model Context Protocol）客户端插件。
 * 配置存在 App（Android Keystore 加密密钥），经桥 `mcp-config` 同步给内核；每台服务器的工具动态注册成
 * `mcp__<server>__<tool>`，tools/list_changed 时刷新。资源 / 提示词以通用工具 mcp_resources / mcp_prompts 暴露。
 * 管理工具 mcp_servers（只读）/ mcp_add / mcp_remove / mcp_restart。MCP 工具默认走现有审批（android-policy），
 * 用户在 App 里把服务器设为「信任」后免审批（AI 不能自己设信任）。详见 docs/m2.31-mcp.md。
 */
export const name='hoshino-mcp';

export const inject=['tools','androidBridge','hoshinoWorkflows'];

export interface HoshinoMcp{invoke(op:string,args:Data):Promise<any>;trusted(tool:string):boolean;describe(tool:string):{server:string;tool:string}|undefined}

declare module '@deepseek-ai/cordis'{interface Context{hoshinoMcp:HoshinoMcp}}

export async function apply(ctx: Context) {
  const binding = await connectRegistry(ctx, syncLifecycleTools);
  const {
    status, need, life, configureLife, viewControl, servers, controllable,
    previews, previewSource, resourceRules, rememberPreview, publishFrame, reload, ensureOauth,
    hooks, bridge, toolIndex, text, out, lifecycle, savePids,
  } = binding;
 const invoke=async(op:string,args:Data):Promise<any>=>{
  switch(op){
   case 'status':return status(args.name?serverName(args.name):undefined);
   case 'health':{
    const server=need(args.name);
    return {name:server.name,connection:server.status,...life(server).status()};
   }
   case 'wake-profile-check':wakeProfile(String(args.profile??''));return {ok:true};
   case 'wake-profile-refresh':await configureLife(need(args.name));return {ok:true};
   case 'wake':{
    const server=need(args.name);
    await life(server).run(async()=>{});
    return {ok:true,name:server.name,connection:server.status};
   }
   case 'sleep':{
    const server=need(args.name);
    if(viewControl.active(server.name))throw Error('等用户交还画面后才能休眠');
    if(server.config.transport!=='stdio'&&!life(server).canSleep)throw Error('先在设置中添加远程主机的休眠钩子');
    await life(server).sleep();
    return {ok:true,name:server.name,connection:server.status};
   }
   case 'viewport-list':return {
    resources:[...servers.values()].flatMap(s=>s.resources.slice(0,80).map(row=>({server:s.name,uri:row.uri,name:row.name,mime:row.mimeType,interactive:controllable(s),canTrigger:s.capabilities.resources?.subscribe===true}))),
    outputs:[...previews.values()].filter(row=>Date.now()-row.at<600_000).map(row=>({...previewSource(row),at:row.at})),
   };
   case 'resource-rules':return {items:resourceRules.list()};
   case 'resource-rule':{
    const server=need(args.server);
    const uri=String(args.uri??'');
    if(args.remove===true){
     resourceRules.set(undefined,server.name,uri);
     await server.unwatchResource(uri,'workflow');
     return {ok:true};
    }
    if(uri.length>2048||!server.resources.some(row=>row.uri===uri)||server.capabilities.resources?.subscribe!==true)
     throw Error('这个资源未提供变更订阅');
    const available=ctx.hoshinoWorkflows.manage('list',{}) as {items:Data[]};
    const workflow=available.items.find(row=>row.id===args.workflow);
    if(!workflow)throw Error('找不到要绑定的流程');
    const previous=resourceRules.list().some(row=>row.server===server.name&&row.uri===uri);
    if(await server.watchResource(uri,'workflow')===undefined)throw Error('服务器无法订阅这个资源');
    try { resourceRules.set({server:server.name,uri,workflow:workflow.id,revision:workflow.revision},server.name,uri); }
    catch(error) {
     if(!previous)await server.unwatchResource(uri,'workflow');
     throw error;
    }
    return {ok:true};
   }
   case 'push-frame':{
    const server=need(args.server);
    if(!server.config.enabled)throw Error('这台服务器已停用');
    if(args.resource){
     const uri=String(args.resource);
     if(!server.resources.some(row=>row.uri===uri))throw Error('请选择服务器已列出的资源');
     const result=await server.request<Data>(client=>client.readResource({uri},undefined,{timeout:8000}));
     const entry=await rememberPreview(server,toolName(server.name,'resource'),result.contents,uri);
     if(entry?.frame.kind!=='image')throw Error('该资源没有提供可显示的图片');
     return {ok:true,source:previewSource(entry)};
    }
    if(args.data){
     const entry=await rememberPreview(server,toolName(server.name,'pushed_frame'),[{type:'image',mimeType:args.mime,data:args.data}]);
     if(!entry)throw Error('图片格式无效或超出大小限制');
     return {ok:true,source:previewSource(entry)};
    }
    const entry=previews.get(String(args.tool??''));
    if(!entry||entry.server!==server.name||entry.frame.kind!=='image'||Date.now()-entry.at>=600_000)throw Error('没有可显示的近期截图');
    await publishFrame(entry);
    return {ok:true,source:previewSource(entry)};
   }
   case 'viewport-claim':{
    const server=need(args.server);
    const uri=String(args.uri??'');
    const latest=previews.get(String(args.tool??''));
    if(!controllable(server)||!(server.resources.some(row=>row.uri===uri)||latest?.server===server.name&&latest.uri===uri&&latest.frame.kind==='image'))
     throw Error('该画面未提供手动操作接口');
    const token=randomUUID();
    viewControl.claim(server.name,uri,token);
    return {token};
   }
   case 'viewport-release':{
    viewControl.release(serverName(args.server),String(args.token??''));
    return {ok:true};
   }
   case 'viewport-input':{
    const server=need(args.server);
    const uri=String(args.uri??'');
    const latest=previews.get(String(args.tool??''));
    const isResource=server.resources.some(row=>row.uri===uri);
    if(!controllable(server)||!(isResource||latest?.server===server.name&&latest.uri===uri&&latest.frame.kind==='image'))
     throw Error('画面已断开');
    viewControl.keep(server.name,uri,String(args.token??''));
    const input=viewportEvent(args);
    const schema=server.tools.find(tool=>tool.name===viewportInputTool)?.inputSchema;
    for(const key of ['pixelX','pixelY','frameWidth','frameHeight'])if(!schema?.properties?.[key])delete input[key];
    const result=await life(server).run(()=>{
     viewControl.keep(server.name,uri,String(args.token??''));
     return viewControl.run(server.name,true,()=>server.callTool(viewportInputTool,{uri,...input},AbortSignal.timeout(10_000),false));
    }) as Data;
    if(result.isError)throw Error('服务拒绝了这次操作');
    let refreshed=latest&&await rememberPreview(server,latest.id,result.content,uri,false);
    if(!refreshed&&latest&&isResource){
     const update=await server.request<Data>(client=>client.readResource({uri},undefined,{timeout:8000})).catch(()=>undefined);
     if(update)refreshed=await rememberPreview(server,latest.id,update.contents,uri,false);
    }
    return {ok:true,...(refreshed ? {frame:refreshed.frame,revision:refreshed.revision} : {})};
   }
   case 'viewport-unwatch':{
    const server=servers.get(serverName(args.server));
    await server?.unwatchResource(String(args.uri??''));
    return {ok:true};
   }
   case 'viewport-frame':{
    if (args.tool) {
     const preview=previews.get(String(args.tool));
     if(!preview||Date.now()-preview.at>=600_000)return {ok:false};
     if(args.token)viewControl.keep(preview.server,preview.uri,String(args.token));
     return args.since===preview.revision ? {unchanged:true,revision:preview.revision} : preview;
    }
    const s=need(args.server);
    const uri=String(args.uri??'');
    if(!s.resources.some(row=>row.uri===uri))throw Error('该资源已不在服务器列表中，请刷新');
    if(args.token)viewControl.keep(s.name,uri,String(args.token));
    const revision=args.watch===true?await s.watchResource(uri):undefined;
    if(revision!==undefined&&revision===args.since)return {unchanged:true,revision};
    const result=await s.request<Data>(client=>client.readResource({uri},undefined,{timeout:8000}));
    const frame=previewFrame(result.contents);
    return frame ? {frame,at:Date.now(),revision} : {ok:false};
   }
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
 tool('mcp_servers','List configured MCP servers, available tools, resources, connection status and recent redacted logs.',{name:{type:'string'}},async a=>status(a.name?serverName(a.name):undefined));
 tool('mcp_add','Connect MCP from mcpServers JSON, a local command, or a public HTTPS or loopback URL.',
  {json:{type:'json'},name:{type:'string'},command:{type:'string'},args:{type:'array',items:{type:'string'}},env:{type:'object',additionalProperties:true},cwd:{type:'string'},url:{type:'string'},headers:{type:'object',additionalProperties:true},transport:{type:'string',enum:['auto','http','sse']}},a=>invoke('add',a));
 tool('mcp_remove','Remove an MCP server: disconnect it, stop its process and delete its saved configuration and tokens.',{name:{type:'string',required:true}},a=>invoke('remove',a));
 tool('mcp_catalog','Find bundled free MCP presets. Search by name or query.',{query:{type:'string'}},async a=>{
  const directory=await bridge.call<Data>('mcp-config',{op:'directory'});
  const query=String(a.query??'').trim().toLowerCase();
  return Object.fromEntries(Object.entries(directory).map(([key,value])=>[
   key,Array.isArray(value)?value.filter(row=>JSON.stringify(row).toLowerCase().includes(query)).slice(0,20):value,
  ]));
 });
 tool('virtual_screen_push_frame','Show an MCP image in the native canvas.',
  {server:{type:'string',required:true},tool:{type:'string'},resource:{type:'string'},mime:{type:'string',enum:['image/png','image/jpeg','image/webp']},data:{type:'string'}},a=>invoke('push-frame',a));
 let lifecycleTools:(()=>void)[]=[];
 function syncLifecycleTools(){
  if(lifecycleTools.length>0&&servers.size===0){lifecycleTools.forEach(remove=>remove());lifecycleTools=[];return;}
  if(lifecycleTools.length||servers.size===0)return;
 for(const [operation,description] of [
  ['wake','Wake and reconnect a configured MCP server.'],
  ['sleep','Put an idle MCP server to sleep using its saved shutdown hook.'],
  ['health','Read MCP connection and lifecycle status without contacting the server.'],
 ] as const) lifecycleTools.push(tool('mcp_'+operation,description,{name:{type:'string',required:true}},a=>invoke(operation,a)));
 }
 tool('mcp_stop','Stop an MCP connection.',{name:{type:'string',required:true}},a=>invoke('stop',a));
 tool('mcp_resource_workflow','Attach a saved workflow to MCP resource updates, or remove the link.',
  {server:{type:'string',required:true},uri:{type:'string',required:true},workflow:{type:'string'},remove:{type:'boolean'}},a=>invoke('resource-rule',a));
 tool('mcp_restart','Reconnect an MCP server. authorize=true starts OAuth sign-in.',{name:{type:'string',required:true},authorize:{type:'boolean'}},a=>invoke(a.authorize===true?'authorize':'restart',a));
 // ---- 启动：等 App 就绪后拉配置并连接 ----
 // 安全模式（内核恢复模式）不启动任何用户配置的 MCP 服务器。
 void bridge.whenReady.then(async()=>{if(binding.disposed||bridge.bootstrap.safeMode===true)return;await reload();}).catch((e:unknown)=>console.error('hoshino-mcp: config load failed '+String((e as Error)?.message??e).slice(0,200)));
 ctx.effect(()=>()=>{binding.disposed=true;binding.genericRelease?.();lifecycleTools.forEach(remove=>remove());binding.oauthServer?.close();for(const power of lifecycle.values())power.dispose();lifecycle.clear();return Promise.all([...servers.values()].map(s=>s.dispose().catch(()=>{}))).then(()=>{servers.clear();previews.clear();if(Object.keys(binding.pids).length){binding.pids={};savePids();}});});
}
