import { readFile, writeFile, mkdir, lstat, open } from 'node:fs/promises';
import { join, dirname } from 'node:path';
import { modes, defaults, atomic, scopePolicy, withApprovalMode, APPROVAL_MODES, type ApprovalMode,
  type Data } from './config.js';
import { stopSummary, exportSession, forgetSessions } from './sessions.js';
import { approval, policyFor } from './approval.js';
import { fetchPage, search, webUrl } from './web.js';
import { safePublicPath, checkpoint, restoreCheckpoint, installPlugin, installPluginZip, gitOperation,
  ensureTools, exportBackup, selfSnapshot, command } from './operations.js';
import { marketInvoke, agentQuery, type MarketHooks } from './market.js';
import { writeHandoff } from './handoff.js';
import { deliverRequest } from './deliver.js';
import { createRequire } from 'node:module';
import { inactiveBuiltinPlugins } from './tool-mask.js';

import type { MobileBinding } from './index.js';

export function createMobileCommands(binding: MobileBinding) {
  const {
    originalCall, control, config, ctx, root, SKILL_FILE, skillVersion,
    refresh, workspace, bridge, toolMasks, syncTools, promptLayers, remoteBuild,
    github, workspacePath, validateOverrides, UI_SCHEMA,
  } = binding;
 const marketHooks:MarketHooks={
  fetchIndex:async(url)=>{const r=await originalCall('market-index',{url}) as Data;return typeof r?.file==='string'?r.file:null;},
  fetchPackage:async(spec)=>await originalCall('market-fetch',spec) as Data,
  reload:async(id)=>{await control().invoke('reload',{plugin:id});},
  remove:async(id)=>{await control().invoke('remove-plugin',{id});await originalCall('self-changed',{}).catch(()=>{});},
 };
 const invoke=async(action:string,args:Data,signal?:AbortSignal):Promise<any>=>{
  switch(action){
   case 'state':return {version:ctx.androidBridge.release.info.appVersion,runtime:ctx.androidBridge.release.info,modes:config.get('modes.json').modes,configuration:Object.fromEntries(config.values),errors:Object.fromEntries(config.errors),schema:UI_SCHEMA,safeMode:ctx.androidBridge.bootstrap.safeMode??false};
   case 'read':{const path=await safePublicPath(root,String(args.path));const s=await lstat(path);if(s.size>2*1024*1024)throw Error('Read in smaller pages');const content=await readFile(path,'utf8');
    // 技能文件附带版本指纹：self_create_skill 改已有技能时要带上它（hoshino-self/skill-check.ts）。
    return SKILL_FILE.test(String(args.path))?{path:args.path,content,version:skillVersion(content)}:{path:args.path,content};}
   case 'write':case 'apply':{
    // 技能只能经 self_create_skill 写（结构校验、版本指纹、读回核对），不能用通用写入绕过。
    if(SKILL_FILE.test(String(args.path)))throw Error('Skills are saved with self_create_skill (validated, versioned, read back); self_write cannot write SKILL.md');
    const path=await safePublicPath(root,String(args.path));const content=String(args.content??'');if(Buffer.byteLength(content)>2*1024*1024)throw Error('Public text edit exceeds 2 MiB');
    if(/(?:api[_-]?key|authorization|access[_-]?token|password)\s*["']?\s*:/i.test(content))throw Error('Store credentials in Android Keystore');
    if(String(args.path).endsWith('.json')){const parsed=JSON.parse(content);if(args.path==='ui/overrides.json')validateOverrides(parsed);}
    const id=await selfSnapshot(root);const before=await readFile(path,'utf8').catch(()=>null);await mkdir(dirname(path),{recursive:true});await writeFile(path,content);await refresh();await originalCall('self-changed',{});return {written:args.path,snapshot:id,before,after:content};
   }
   case 'diff':{const current=await readFile(await safePublicPath(root,String(args.path)),'utf8').catch(()=>'');return {path:args.path,before:current,after:String(args.content??''),changed:current!==String(args.content??'')};}
   case 'reload':await refresh();await originalCall('self-changed',{});return {reloaded:true,errors:Object.fromEntries(config.errors)};
   case 'snapshot':return {id:await selfSnapshot(root),workspaceCheckpoint:await checkpoint(root,workspace)};
   case 'rollback-workspace':{try{await lstat(join(root,'checkpoints',String(args.id)));return restoreCheckpoint(root,workspace,String(args.id));}catch(e){if((e as NodeJS.ErrnoException).code!=='ENOENT')throw e;return ctx.hoshinoControl.invoke('rollback',{id:args.id});}}
   case 'doctor':{
    const inactive=inactiveBuiltinPlugins(ctx.tools.getAll().map(t=>t.name));
    const mcp=ctx.get('hoshinoMcp') as {invoke(op:string,args:Data):Promise<any>}|undefined;
    const connectors=ctx.get('hoshinoConnectors') as {invoke(op:string,args:Data):Promise<any>}|undefined;
    const servers=await mcp?.invoke('status',{}).catch(()=>undefined);
    const configured=await connectors?.invoke('list',{}).catch(()=>undefined);
    return {kernel:inactive.length?'degraded':'ready',inactivePlugins:inactive,
     ...(inactive.length?{inactiveHint:'A built-in plugin failed to register. Inspect the kernel logs.'}:{}),
     version:ctx.androidBridge.release.info.appVersion,runtime:ctx.androidBridge.release.info,
     dsh:ctx.androidBridge.release.info.dshVersion,node:process.version,configErrors:Object.fromEntries(config.errors),bridge:await bridge('capabilities'),
     safeMode:ctx.androidBridge.bootstrap.safeMode??false,
     device:await originalCall('ga-health',{}).catch(()=>({})),
     mcp:(servers?.servers??[]).map(({name,status,power}:Data)=>({name,status,power})),
     connectors:(configured?.items??[]).map(({id,title,endpoints}:Data)=>({id,title,endpoints:endpoints.length})),
    };
   }
   case 'config':{const name=String(args.name);if(args.value!==undefined){await config.write(name,args.value);if(name==='modes.json')for(const id of toolMasks.keys())syncTools(id);await originalCall('self-changed',{});}return config.get(name);}
   case 'prompt-preview':{const sid=String(args.sessionId??'');const assembly=await ctx.systemPrompt.assemble({hoshinoSessionId:sid} as any);return {layers:await promptLayers(sid),sections:assembly.sections,contexts:assembly.contexts,tools:assembly.tools.map(t=>t.name),variables:assembly.variables,tokenEstimate:Math.ceil(JSON.stringify(assembly.sections).length/4),tokenCountKind:'estimate'};}
   case 'search':return search(String(args.query),config.get('search.json'));
   case 'fetch':return fetchPage(String(args.url),{...config.get('search.json'),workspace});
   case 'export-handoff': {
    const revision=await command('git',['rev-parse','HEAD'],workspace,3000).catch(()=>undefined);
    const commit=revision?.code===0 ? /^[a-f0-9]{40,64}$/i.exec(revision.output.trim())?.[0] : undefined;
    return writeHandoff(workspace,path=>workspacePath(workspace,path),args,commit);
   }
   case 'inspect-render': {
    const path=await workspacePath(workspace,String(args.path));
    const result=await bridge('web.inspect',{...args,path},signal);
    const deliverPreview=async (view:Data,name:string)=>{
     if(typeof view.screenshot!=='string')return;
     const screenshot=await workspacePath(workspace,view.screenshot);
     const meta=await lstat(screenshot);
     if(meta.isFile())view.preview=await bridge('file.deliver',deliverRequest({sessionId:args.sessionId,callId:args.callId,name},screenshot,meta.size),signal);
    };
    if(args.deliver_preview===false)return result;
    await deliverPreview(result,'渲染预览.png');
    if(result.views){
     if(result.views.phone)await deliverPreview(result.views.phone,'手机预览.png');
     if(result.views.desktop)await deliverPreview(result.views.desktop,'宽屏预览.png');
    }
    return result;
   }
   case 'browser-session':if(args.operation==='open')webUrl(String(args.url));return bridge('web.session',args);
   case 'render':webUrl(String(args.url));return bridge('web.render',args);
   case 'question':return originalCall('question',args);
   case 'deliver':{const path=await workspacePath(workspace,String(args.path));const s=await lstat(path);if(!s.isFile())throw Error('Deliver a regular workspace file');return bridge('file.deliver',deliverRequest(args,path,s.size),signal);}
   case 'ensure-tools':return ensureTools(String(args.group),workspace);
   case 'install-plugin':return installPlugin(ctx,config,String(args.spec));
   case 'market':return marketInvoke(ctx,config,String(args.op),args,marketHooks);
   // m2.29：AI 可调用的插件市场（搜索/详情/已装 · 安装 · 更新 · 卸载）。下载走 App（多源测速 + 校验），安装后热加载。
   case 'plugin-market':return agentQuery(ctx,config,args,marketHooks);
   // m2.31：App 的 MCP 页面（状态/重载/重连/授权/日志）转给 hoshino-mcp 插件。
   case 'connectors':{const service=ctx.get('hoshinoConnectors') as {invoke(op:string,args:Data):Promise<unknown>}|undefined;if(!service)throw Error('连接器插件尚未启动');return service.invoke(String(args.op??'list'),args);}
   case 'mcp':{const mcp=ctx.get('hoshinoMcp') as {invoke(op:string,args:Data):Promise<any>}|undefined;if(!mcp)throw Error('MCP plugin not loaded');return mcp.invoke(String(args.op??'status'),args);}
   case 'plugin-market-install':return marketInvoke(ctx,config,'agent-install',args,marketHooks);
   case 'plugin-market-update':return marketInvoke(ctx,config,'agent-update',args,marketHooks);
   case 'plugin-market-uninstall':return marketInvoke(ctx,config,'agent-uninstall',args,marketHooks);
   case 'install-plugin-zip':return installPluginZip(ctx,config,String(args.dir),String(args.name??''));
   case 'plugin-search':return fetchPage('https://registry.npmjs.org/-/v1/search?text='+encodeURIComponent(String(args.query??'dsh-plugin'))+'&size=20',config.get('search.json'));
   case 'git':return gitOperation(workspace,String(args.operation),args);
   case 'build':return remoteBuild(args);
   case 'build-status':{const cfg=config.get('build.json');return github('/repos/'+cfg.repository+'/actions/runs?branch='+encodeURIComponent(String(args.branch??cfg.branch))+'&per_page=5');}
   case 'update':{
    if(args.url)return bridge('update.install',args);
    const last=JSON.parse(await readFile(join(root,'config','last-build.json'),'utf8'));const repo='/repos/'+last.repository;
    const runs=await github(repo+'/actions/runs?branch='+encodeURIComponent(last.branch)+'&per_page=10');const run=runs.workflow_runs?.find((r:Data)=>r.head_sha===last.sha);
    if(!run)return {status:'waiting',reason:'Workflow has not appeared yet',branch:last.branch};
    if(run.status!=='completed')return {status:'waiting',runId:run.id,runStatus:run.status,url:run.html_url};
    if(run.conclusion!=='success')throw Error('Build did not pass; inspect '+run.html_url);
    const artifacts=await github(repo+'/actions/runs/'+run.id+'/artifacts');const artifact=artifacts.artifacts?.find((a:Data)=>a.name==='hoshino-m2-development'&&!a.expired);if(!artifact)throw Error('Signed APK artifact missing or expired');
    return bridge('update.artifact',{artifactId:artifact.id,runId:run.id});
   }
   case 'backup':{
    await atomic(join(root,'config/android-metadata.json'),await bridge('backup.metadata'));
    const output=args.private===true?join(root,'.capsule-cache'):workspace;
    if(args.private===true)await mkdir(output,{recursive:true,mode:0o700});
    return exportBackup(root,output,ctx.androidBridge.bootstrap.home);
   }
   case 'restore-backup':throw Error('Use native Settings → M2 → Diagnostics backup restoration; it stops the kernel before replacing session logs.');
   case 'schedules':return {items:await ctx.schedule.catalog()};
   case 'schedule-create':return ctx.schedule.create(String(args.sessionId) as any,args.request as any);
   case 'schedule-delete':return ctx.schedule.edit({action:'delete',id:String(args.id) as any},args.sessionId as any);
   case 'undo-turn':return restoreCheckpoint(root,workspace,String(args.id));
   case 'import-config':{
    const text=String(args.content);let data:unknown;try{data=JSON.parse(text);}catch{const require=createRequire(import.meta.url);data=(require('yaml') as {parse(s:string):unknown}).parse(text);}
    if(Array.isArray(data)){
     const loaded:Data[]=[];
     for(const row of data as Data[]){if(typeof row.name!=='string')throw Error('Cordis rows require a package name');try{const require=createRequire(import.meta.url);const entry=require.resolve(row.name);const module=await import('file://'+entry);const fiber=ctx.plugin(module,row.config??{});await fiber;loaded.push({id:row.id??row.name,status:'loaded'});}catch(e){loaded.push({id:row.id??row.name,status:'incompatible',reason:e instanceof Error?e.message:'Plugin activation failed'});}}
     await atomic(join(root,'config','desktop.cordis.json'),data);return {items:loaded};
    }
    if(data&&typeof data==='object'){for(const [key,value]of Object.entries(data))if(key in defaults)await config.write(key,value as Data);return {imported:true};}
    throw Error('Import an original Cordis row array or exported Hoshino configuration object');
   }
   case 'export-config':return Object.fromEntries(config.values);
   case 'sync-push':{const cfg=config.get('build.json');const path='/repos/'+cfg.repository+'/contents/hoshino-config.json';let sha:string|undefined;try{sha=(await github(path)).sha;}catch{}return github(path,'PUT',{message:'chore: sync public Hoshino configuration',content:Buffer.from(JSON.stringify(Object.fromEntries(config.values),null,2)).toString('base64'),...(sha?{sha}:{})});}
   case 'sync-pull':{const cfg=config.get('build.json');const result=await github('/repos/'+cfg.repository+'/contents/hoshino-config.json');return invoke('import-config',{content:Buffer.from(result.content,'base64').toString('utf8')});}
   case 'bridge':return bridge(String(args.action),args.request??{});
   // ---- approval level and session management; see sessions.ts
   case 'approval-state':{const sid=String(args.sessionId??'');const policy=config.get('approval.json');const mode=String((ctx.mobilePolicy.options.get(sid) as Data|undefined)?.mode??'standard');return {defaultMode:String(policy.mode??'none'),sessionMode:sid?policy.scopes?.sessions?.[sid]?.mode??null:null,effective:String((sid?policyFor(ctx,config,sid).policy:scopePolicy(policy,sid,workspace,mode)).mode??'none'),modes:APPROVAL_MODES};}
   case 'approval-mode':{
    const sid=typeof args.sessionId==='string'&&args.sessionId?args.sessionId:undefined;const scope=String(args.scope??'session');const mode=args.mode==null?null:String(args.mode) as ApprovalMode;
    let next=config.get('approval.json');
    if(scope==='default'){if(mode===null)throw Error('Choose an approval mode');next=withApprovalMode(next,mode);if(sid)next=withApprovalMode(next,null,sid);}
    else{if(!sid)throw Error('Missing session');next=withApprovalMode(next,scope==='clear'?null:mode,sid);}
    await config.write('approval.json',next);return invoke('approval-state',{sessionId:sid??''});
   }
   case 'stop-summary':return stopSummary(ctx,config,args);
   case 'session-export':return exportSession(ctx,root,args);
   case 'sessions-forget':return forgetSessions(ctx,config,args);
   default:throw Error('Unknown M2 operation');
  }
 };
  return invoke;
}
