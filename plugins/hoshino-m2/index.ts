import type {} from '../hoshino-squad/index.js';
import type {} from '../hoshino-delivery-gate/index.js';
import type {} from '../hoshino-workflows/index.js';
import {hasNonTextInput,hasRetainedAttachment,keepsVisionAdmission,modelPhase,routeFrom,TurnRoutes,type ModelRoute} from './model-routing.js';
import type {} from '../android-api/index.js';
import type {} from '../hoshino-unified/index.js';
import type {Context} from '../../node-host/src/platform.js';
import {defineTool} from '@deepseek-ai/dsh-tools';
import {readFile,writeFile,mkdir,readdir,lstat,appendFile,open} from 'node:fs/promises';
import type { ImageAttachmentRef } from '@deepseek-ai/dsh-attachment';
import {join,dirname,relative} from 'node:path';
import {Configuration,modes,defaults,interpolate,treeStamp,atomic,scopePolicy,withApprovalMode,APPROVAL_MODES,type ApprovalMode,type Data} from './config.js';
import {stopSummary,exportSession,forgetSessions} from './sessions.js';
import {approval,isNoApproval,policyFor} from './approval.js';
import {fetchPage,search,webUrl} from './web.js';
import {safePublicPath,checkpoint,restoreCheckpoint,installPlugin,installPluginZip,gitOperation,ensureTools,exportBackup,restoreBackup,selfSnapshot,command} from './operations.js';
import {marketInvoke,agentQuery,type MarketHooks} from './market.js';
import {writeHandoff} from './handoff.js';
import {deliverRequest} from './deliver.js';
import {UI_SCHEMA,validateOverrides} from '../hoshino-self/overrides.js';
import {createHash} from 'node:crypto';
// 与 hoshino-self/skill-check.ts skillVersion 同口径（跨插件不做值导入，见 architecture.test）：整份 SKILL.md 的 SHA-256 前 12 位。
const SKILL_FILE=/^skills\/[^/]+\/SKILL\.md$/i;const skillVersion=(markdown:string)=>createHash('sha256').update(markdown,'utf8').digest('hex').slice(0,12);
import {workspacePath} from '../android-policy/paths.js';
import type {} from '@deepseek-ai/dsh-goal';
import type {} from '@deepseek-ai/dsh-schedule';
import type {} from '@deepseek-ai/dsh-subagent';
import {createRequire} from 'node:module';
import {createScope,type Scope} from '@deepseek-ai/dsh-scope';
import {sessionToolDeny,modeAllows,inactiveBuiltinPlugins} from './tool-mask.js';
export interface MobileM2 {config:Configuration;cardAllows:(sessionId:string,tool:string)=>boolean;syncTools(sessionId:string):void;invoke(action:string,args:Data):Promise<any>;approve(action:Data,ask:()=>Promise<{approved:boolean;remember?:boolean}>):Promise<{approved:boolean;remember?:boolean}>;
 /** 286/m2.9.2: no-approval mode governs this session (own override, else the nearest parent's, else the default). */
 noApproval(sessionId:string):boolean;
}
declare module '@deepseek-ai/cordis'{interface Context{mobileM2:MobileM2}}
export const name='hoshino-m2';
export const inject=['androidBridge','mobilePolicy','systemPrompt','tools','agents','llm','attachments','hoshinoUnified'];
export async function apply(ctx:Context){
 const root=ctx.androidBridge.bootstrap.selfHome??join(ctx.androidBridge.bootstrap.home,'hoshino');const workspace=ctx.androidBridge.bootstrap.workspace;
 const config=new Configuration(root);await config.reload();
 const safe=ctx.androidBridge.bootstrap.safeMode===true;
 void ctx.androidBridge.whenReady.then(async()=>{
 const sdk=join(root,'plugin-packages','node_modules','@hh','bridge');await mkdir(sdk,{recursive:true});
 await atomic(join(sdk,'package.json'),{name:'@hh/bridge',version:'1.0.0',type:'module',main:'index.js',types:'index.d.ts',license:'MIT'});
 await writeFile(join(sdk,'index.js'),await readFile(new URL('../hh-bridge/index.js',import.meta.url)));
 await writeFile(join(sdk,'index.d.ts'),await readFile(new URL('../hh-bridge/index.d.ts',import.meta.url)).catch(()=>Buffer.from('export declare function createBridge(ctx:any):any;')));
 await mkdir(join(root,'ui'),{recursive:true});await atomic(join(root,'self','ui.schema.json'),UI_SCHEMA);
 }).catch(()=>{});
 const originalCall=ctx.androidBridge.call.bind(ctx.androidBridge);
 const bridge=async<T=Data>(action:string,request:Data={},signal?:AbortSignal):Promise<T>=>{const result=await originalCall<T>('bridge-v1',{version:1,action,request},signal);if(result&&(result as Data).ok===false&&(result as Data).error)throw Error(String((result as Data).error));return result;};
 // All existing plugins retain their approval seam, now backed by the selected policy.
 ctx.androidBridge.call=async function<T>(method:string,body:unknown={},signal?:AbortSignal):Promise<T>{
  if(method==='approve')return approval(ctx,config,body as Data,()=>originalCall('approve',body,signal)) as Promise<T>;
  return originalCall<T>(method,body,signal);
 };
 ctx.effect(()=>()=>{ctx.androidBridge.call=originalCall;});
 const modeFor=(sid:string)=>{
   // Room's local presentation tool has no file, device or network capability. Do not allow a
   // whole readonly preset (or all tools) through this path. Sandbox A/B masks even this one.
   if(ctx.get('hoshinoSquadPolicy')?.locked(sid))return {...(modes.find((m:Data)=>m.id==='chat')??{}),id:'chat',readOnly:true,tools:['render_interactive_ui']} as Data;
   const o=ctx.mobilePolicy.options.get(sid) as Data|undefined;return (config.get('modes.json').modes??modes).find((m:Data)=>m.id===o?.mode)??modes[1]!;};
 const toolMasks=new Map<string,{scope:Scope;release?:()=>void}>();let syncingTools=false;
 const syncTools=(id:string)=>{if(syncingTools)return;const item=toolMasks.get(id);if(!item)return;syncingTools=true;try{item.release?.();item.release=undefined;const mode=modeFor(id);const deny=sessionToolDeny(ctx.tools.definitions().map(t=>t.name),mode,ctx.mobilePolicy.options.get(id)?.tier,ctx.mobilePolicy.options.get(id)?.reasoning);if(deny.length)item.release=item.scope.ctx.tools.restrict({deny});}finally{syncingTools=false;}};
 ctx.on('agent/created',({agent})=>{toolMasks.set(agent.id,{scope:createScope(ctx,agent)});syncTools(agent.id);return undefined;});
 ctx.on('agent/disposed',({agent})=>{const item=toolMasks.get(agent.id);toolMasks.delete(agent.id);if(item)void item.scope.dispose();});
 ctx.on('tools/change',()=>{if(!syncingTools)for(const id of toolMasks.keys())syncTools(id);});
 ctx.effect(()=>()=>Promise.all([...toolMasks.values()].map(v=>v.scope.dispose())).then(()=>{}));
 const kernel=ctx.hoshinoUnified;
 type Selection={provider:string;model:string;reasoningEffort?:any};
 type RouteState={agent:any;plan:TurnRoutes;original:Selection;applied:ModelRoute;key:string;retryOffered:boolean};
 const routes=new WeakMap<object,RouteState>();
 let failovers=0;
 const routeTap=(seam:'agent/request'|'agent/request-error'|'agent/inbox/claimed'|'session/event',fn:(...args:any[])=>any)=>
  kernel.tap(ctx,seam,fn,{name:'model-routing '+seam,layer:'dialect',component:'phase-router'});
 const locallyRegistered=(route:ModelRoute)=>ctx.llm.listProviders().some(provider=>provider.id===route.providerId)&&Boolean(ctx.get('androidModelProfile')?.(route.providerId,route.modelId));
 const profile=(route:ModelRoute)=>ctx.get('androidModelProfile')?.(route.providerId,route.modelId);
 const localEndpoint=(p:string,m:string)=>profile({providerId:p,modelId:m})?.localEndpoint===true;
 const preservesVision=(original:Selection,candidate:ModelRoute)=>
  keepsVisionAdmission(profile({providerId:original.provider,modelId:original.model})?.vision,profile(candidate)?.vision);
 const sameRoute=(current:Selection|undefined, route:ModelRoute)=>current?.provider===route.providerId&&current.model===route.modelId;
 const restore=(state:RouteState)=>{
  const current=state.agent.model.current();
  if(current?.reasoningEffort===undefined&&sameRoute(current,state.applied)&&!sameRoute(current,{providerId:state.original.provider,modelId:state.original.model})){
   state.agent.model.select(state.original);
   return true;
  }
  return false;
 };
 const pinToPrimary=(state:RouteState)=>{
  if(restore(state))state.applied=state.plan.current={providerId:state.original.provider,modelId:state.original.model};
  state.key='';
  state.retryOffered=false;
 };
 const offPhase=kernel.component('phase-router','dialect','本地任务分流和受控备援',
  ['plugins/hoshino-m2/model-routing.ts','plugins/hoshino-m2/index.ts'],{status:()=>({failovers})});
 // The original loop claims the inbox before freezing the model, tools and system prompt for this step.
 const offClaim=routeTap('agent/inbox/claimed',({agent,message,turn})=>{
  if(message?.source?.kind!=='user'||ctx.get('hoshinoSquadPolicy')?.locked(agent.id))return;
  const previous=routes.get(agent.session);
  const content=message.content??[];
  const carriesAttachment=hasNonTextInput(content);
  if(previous&&previous.plan.turn===turn){
   // A claimed batch may contain a later message, and a running turn can admit a media steer.
   // Return to the original route before DSH freezes this step. Do not overwrite a manual selection.
   if(carriesAttachment)pinToPrimary(previous);
   return;
  }
  if(previous)restore(previous);
  const original=agent.model.current() as Selection|undefined;
  if(!original)return;
  const primary={providerId:original.provider,modelId:original.model};
  const mode=modeFor(agent.id);
  const text=content.filter((b:any)=>b?.type==='text').map((b:any)=>String(b.text??'')).join(' ');
  const phase=modelPhase(text.slice(0,8000),mode.id);
  const cfg=config.get('routing.json');
  // An explicitly chosen Studio persona never silently inherits global phase routing or fallbacks.
  const studio=ctx.get('hoshinoCustomAi')?.profileForSession(agent.id);
  const fallback=studio ? studio.fallback.slice(0,2) : cfg.fallback;
  const requested=studio ? undefined : (routeFrom(mode.model)??routeFrom(cfg.phases?.[phase]));
  const hasAlternates=Boolean(requested || (Array.isArray(fallback)&&fallback.length));
  // A named reasoning effort is model-specific (even 'off' may differ across protocols). Do not
  // reinterpret it or forward retained image/file content to a different automatically chosen route.
  const pinned=carriesAttachment||original.reasoningEffort!==undefined||
    (hasAlternates&&hasRetainedAttachment(agent.session.deriveMessages()));
  const key=!pinned&&text?createHash('sha256').update(text).digest('hex'):'';
  const permitted=(route:ModelRoute)=>!pinned&&locallyRegistered(route)&&preservesVision(original,route)&&
    (!localEndpoint(primary.providerId,primary.modelId)||localEndpoint(route.providerId,route.modelId));
  const resume=!!key&&previous?.retryOffered&&previous.key===key&&previous.plan.turn===turn-1&&
    previous.original.provider===original.provider&&previous.original.model===original.model&&permitted(previous.plan.current);
  const plan=resume?previous.plan:new TurnRoutes(turn,phase,requested&&permitted(requested)?requested:primary,fallback);
  plan.turn=turn;
  const applied=plan.current;
  routes.set(agent.session,{agent,plan,original,applied,key,retryOffered:false});
  if(!sameRoute(original,applied)){agent.model.select({provider:applied.providerId,model:applied.modelId});if(resume)failovers++;}
 });
 const offRoute=routeTap('agent/request',async(payload,next)=>{
  const mode=modeFor(payload.agent.id);
  if(typeof mode.maxSteps==='number'&&payload.step>=mode.maxSteps)throw Error('Configured maximum Agent steps reached');
  const call={...await next()};
  if(typeof mode.temperature==='number')call.temperature=Math.min(2,Math.max(0,mode.temperature));
  if(typeof mode.maxOutputTokens==='number')call.maxTokens=Math.max(1,Math.floor(mode.maxOutputTokens));
  return call;
 });
 const offError=routeTap('agent/request-error',async(payload,next)=>{
  const original=await next(); // Native schema fixes, compaction and same-provider retry retain priority.
  if(original||payload.signal.aborted)return original;
  const route=routes.get(payload.agent.session);
  if(!route||!route.key||route.plan.turn!==payload.turn||route.applied.providerId!==payload.provider)return original;
  const isLocal=localEndpoint(route.applied.providerId,route.applied.modelId);
  const backup=route.plan.failover(payload.failure,candidate=>locallyRegistered(candidate)&&preservesVision(route.original,candidate)&&
    (!isLocal||localEndpoint(candidate.providerId,candidate.modelId)));
  if(backup){
   route.retryOffered=true;
   // DSH captures one adapter per step, including same-step retries. Re-enter only after a fresh user retry.
   void originalCall('context-notice',{sessionId:payload.agent.id,kind:'stability',text:'当前模型暂时不可用。如果重试这条消息，将使用你配置的备用模型；没有自动重跑。'}).catch(()=>{});
  }
  return original;
 });
 const offRouteEvent=routeTap('session/event',(session,event)=>{
  if(event.type!=='turn/end'&&event.type!=='tool/result')return;
  const state=routes.get(session);
  if(!state||state.plan.turn!==event.data.turn)return;
  if(event.type==='turn/end'){
   queueMicrotask(()=>{if(routes.get(session)===state)restore(state);});
   return;
  }
  const message=event.data.message;
  if(!hasRetainedAttachment([message]))return;
  // A durable tool result can introduce media even when no user input is claimed before the
  // next step. A Session observer cannot append while its event is being published.
  state.key='';
  state.retryOffered=false;
  if(sameRoute(state.original,state.applied))return;
  queueMicrotask(()=>{
   if(routes.get(session)!==state)return;
   const primary={providerId:state.original.provider,modelId:state.original.model};
   const primaryProfile=profile(primary);
   if(!locallyRegistered(primary)||!primaryProfile)return;
   if(message.content.some((part:{type:string})=>part.type==='image')&&primaryProfile.vision!==true)return;
   // Do not move a media-producing LAN/offline step to a public endpoint.
   if(localEndpoint(state.applied.providerId,state.applied.modelId)&&!primaryProfile.localEndpoint)return;
   pinToPrimary(state);
  });
 });
 ctx.effect(()=>()=>{offPhase();offClaim();offRoute();offError();offRouteEvent();});
 const promptLayers=async(sid:string)=>{
  const p=config.get('prompts.json');const mode=modeFor(sid);const layers:Data[]=[{source:'global',...(p.global??{})}];
  for(const name of ['AGENTS.md','HOSHINO.md'])try{layers.push({source:name,operation:'append',text:await readFile(await workspacePath(workspace,name),'utf8')});}catch{}
  layers.push({source:'mode:'+mode.id,operation:mode.promptOperation??'append',text:mode.systemPrompt??''},{source:'session',...(p.sessions?.[sid]??{})});return layers;
 };
 const workspacePrompts=new Map<string,string>();
 async function refresh(){if(safe){for(const [k,v]of Object.entries(defaults))config.values.set(k,structuredClone(v));workspacePrompts.clear();}else{await config.reload();for(const file of ['AGENTS.md','HOSHINO.md'])workspacePrompts.set(file,await readFile(join(workspace,file),'utf8').catch(()=>''));}}
 await refresh();
 ctx.on('system-prompt/assemble',async(assembly,context,next)=>{
  const sid=ctx.agents.currentInitiator()?.id??(context as Data).hoshinoSessionId??'';const p=config.get('prompts.json');const mode=modeFor(sid);
  // An unavailable tool is not a writing style. Drop only our known tool manuals; never
  // strip the user's prompt, a custom role, permissions or the untrusted-content boundary.
  const plainChat=mode.id==='chat'&&Array.isArray(mode.tools)&&mode.tools.length===0;
  if(!modeAllows(mode,'bash'))assembly.sections=assembly.sections.filter(s=>s.name!=='tool:bash');
  if(plainChat)assembly.sections=assembly.sections.filter(s=>s.name!=='hoshino-self-index');
  const variables={date:new Date().toISOString().slice(0,10),time:new Date().toISOString(),workspace,mode:mode.id,model:String((ctx.mobilePolicy.options.get(sid) as Data)?.model??''),device:'Android',language:'zh-CN',memory:'',...p.variables};
  const layers=[{source:'base-custom',...(p.base??{})},{source:'global',...(p.global??{})},...Array.from(workspacePrompts,([source,text])=>({source,operation:'append',text})),{source:'mode:'+mode.id,operation:mode.promptOperation??'append',text:mode.systemPrompt??''},{source:'session',...(p.sessions?.[sid]??{})}];
  for(const layer of layers){if(layer.operation==='replace')assembly.sections=[];if(layer.text)assembly.sections.push({name:'hoshino-'+layer.source,text:interpolate(String(layer.text),variables),interpolate:false});}
  if(p.injectTools!==false&&!plainChat)assembly.sections.push({name:'hoshino-tool-protocol',text:'Use native tool calls and declared schemas. Report only confirmed changes. A saved file is not delivered until its file card is confirmed.',interpolate:false});
  assembly.variables={cwd:workspace,home:workspace,os:'Android',platform:'android',...assembly.variables,...Object.fromEntries(Object.entries(variables).map(([k,v])=>[k,String(v)]))};
  // A persona/agent text carrying a {{name}} this Android kernel never registers (e.g. {{cwd}} from a desktop preset) must not fail the whole turn: keep it literal.
  const tolerate=(target:Data)=>{if(!target||typeof target!=='object')return;const vars=(target.variables??={}) as Record<string,string>;for(const item of [...(target.sections??[]),...(target.contexts??[])] as Data[]){if(item?.interpolate===false||typeof item?.text!=='string')continue;for(const m of item.text.matchAll(/\{\{([a-z][a-z0-9_]*)\}\}/g))if(!Object.hasOwn(vars,m[1]))vars[m[1]]='{{'+m[1]+'}}';}};
  tolerate(assembly as Data);const result=await next();tolerate(result as Data);return result;
 });
 ctx.on('tools/pre-execute',async(exec,next)=>{const mode=modeFor(exec.agent?.id??'');if(!modeAllows(mode,exec.name))return {kind:'deny',reason:'Tool excluded by Agent mode'};if(mode.readOnly&&!['custom_ai_list','custom_ai_get','custom_ai_propose_patch','custom_ai_read_knowledge','render_interactive_ui','pin_interactive_ui','read','read_image','get_device_info','self_read','self_inspect','self_doctor','self_diff','skill','self_config_read','plugin_market'].includes(exec.name))return {kind:'deny',reason:'Read-only mode'};return next();});
 let stamp='';let checking=false;let backgroundReady=false;void ctx.androidBridge.whenReady.then(async()=>{stamp=await treeStamp(root);backgroundReady=true;}).catch(()=>{});
 const timer=setInterval(()=>{if(!backgroundReady||checking)return;checking=true;void(async()=>{const current=await treeStamp(root);if(current!==stamp){const previous=stamp;stamp=current;await refresh();if(!safe){const control=ctx.get('hoshinoControl');if(control){await control.invoke('reload',{plugin:'skills'});const disabled=JSON.parse(await readFile(join(root,'config/disabled-plugins.json'),'utf8').catch(()=>'[]'));for(const entry of await readdir(join(root,'plugins'),{withFileTypes:true}).catch(()=>[])){if(!entry.isDirectory()||disabled.includes(entry.name))continue;const prefix=join(root,'plugins',entry.name);if(current.split('\n').filter(s=>s.startsWith(prefix)).join('\n')!==previous.split('\n').filter(s=>s.startsWith(prefix)).join('\n'))await control.invoke('reload',{plugin:entry.name}).catch(()=>{});}}}await originalCall('self-changed',{});}})().catch(()=>{}).finally(()=>{checking=false;});},1500).unref();
 ctx.effect(()=>()=>clearInterval(timer));
 ctx.on('schedule/changed',()=>{if(!ctx.get('schedule'))return;void ctx.schedule.catalog().then(entries=>bridge('scheduler.sync',{entries})).catch(()=>{});});
 ctx.on('tools/execute',async(exec,next)=>{const start=Date.now();try{return await next();}finally{await mkdir(join(root,'audit'),{recursive:true});await appendFile(join(root,'audit','actions.jsonl'),JSON.stringify({at:new Date().toISOString(),sessionId:exec.agent?.id,tool:exec.name,durationMs:Date.now()-start})+'\n');}});
 async function sourceFiles(dir:string,prefix=''):Promise<Data[]>{
  const out:Data[]=[];
  for(const e of await readdir(dir,{withFileTypes:true})){if(['.git','node_modules','build','.gradle','.research','local.properties','.hoshino-source-manifest.json'].includes(e.name)||/\.(keystore|jks)$/.test(e.name))continue;const path=join(dir,e.name);const s=await lstat(path);if(s.isSymbolicLink())continue;const rel=prefix+e.name;if(e.isDirectory())out.push(...await sourceFiles(path,rel+'/'));else if(s.isFile()){if(s.size>4*1024*1024)throw Error('Source file exceeds 4 MiB; split it before remote build: '+rel);const bytes=await readFile(path);out.push({path:rel,...(bytes.includes(0)?{binary:bytes.toString('base64')}:{content:bytes.toString('utf8')}),mode:e.name==='gradlew'?'100755':'100644',type:'blob'});}}
  if(out.length>3000)throw Error('Source tree too large');return out;
 }
 const github=(path:string,method='GET',body?:Data)=>bridge<Data>('github.request',{path,method,...(body?{body}:{})});
 async function remoteBuild(args:Data){
  const cfg=config.get('build.json');if(!/^[\w.-]+\/[\w.-]+$/.test(cfg.repository))throw Error('Set your GitHub repository in credentials/build settings');
  const repo='/repos/'+cfg.repository;const info=await github(repo);const base=String(args.base??info.default_branch);const ref=await github(repo+'/git/ref/heads/'+encodeURIComponent(base));const commit=await github(repo+'/git/commits/'+ref.object.sha);
  const selfSnap=await selfSnapshot(root);
  const gradle=join(root,'source/app/build.gradle.kts');const previous=await readFile(gradle,'utf8').catch(()=>'');
  if(previous){const code=Number(previous.match(/versionCode\s*=\s*(\d+)/)?.[1]??200);const caps=await bridge('capabilities');await writeFile(gradle,previous.replace(/versionCode\s*=\s*\d+/,`versionCode = ${Math.max(code,Number(caps.versionCode??0))+1}`));}
  const files=await sourceFiles(join(root,'source'));if(!files.length)throw Error('Harness source working copy is not installed');
  const original=JSON.parse(await readFile(join(root,'source/.hoshino-source-manifest.json'),'utf8').catch(()=>'[]')) as string[];const present=new Set(files.map(f=>f.path));for(const path of original)if(!present.has(path))files.push({path,mode:'100644',type:'blob',sha:null});
  for(const file of files)if(file.binary){const blob=await github(repo+'/git/blobs','POST',{content:file.binary,encoding:'base64'});file.sha=blob.sha;delete file.binary;}
  const snap=await checkpoint(root,workspace);const tree=await github(repo+'/git/trees','POST',{base_tree:commit.tree.sha,tree:files});const next=await github(repo+'/git/commits','POST',{message:String(args.message??'feat: self update Hoshino Harness'),tree:tree.sha,parents:[ref.object.sha]});
  const branch=String(cfg.branch??'hoshino/self-update')+'-'+Date.now();await github(repo+'/git/refs','POST',{ref:'refs/heads/'+branch,sha:next.sha});await github(repo+'/actions/workflows/'+encodeURIComponent(cfg.workflow??'m2.yml')+'/dispatches','POST',{ref:branch});
  await atomic(join(root,'config','last-build.json'),{repository:cfg.repository,branch,sha:next.sha,snapshot:snap,selfSnapshot:selfSnap});return {repository:cfg.repository,branch,sha:next.sha,snapshot:snap,selfSnapshot:selfSnap,url:`https://github.com/${cfg.repository}/actions`,status:'queued'};
 }
 const control=()=>{const c=ctx.get('hoshinoControl') as {invoke(action:string,request:Data):Promise<any>}|undefined;if(!c)throw Error('Hoshino control unavailable');return c;};
 const marketHooks:MarketHooks={
  fetchIndex:async(url)=>{const r=await originalCall('market-index',{url}) as Data;return typeof r?.file==='string'?r.file:null;},
  fetchPackage:async(spec)=>await originalCall('market-fetch',spec) as Data,
  reload:async(id)=>{await control().invoke('reload',{plugin:id});},
  remove:async(id)=>{await control().invoke('remove-plugin',{id});await originalCall('self-changed',{}).catch(()=>{});},
 };
 const invoke=async(action:string,args:Data,signal?:AbortSignal):Promise<any>=>{
  switch(action){
   case 'state':return {version:'0.2.0-m2',modes:config.get('modes.json').modes,configuration:Object.fromEntries(config.values),errors:Object.fromEntries(config.errors),schema:UI_SCHEMA,safeMode:ctx.androidBridge.bootstrap.safeMode??false};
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
    const inactive=inactiveBuiltinPlugins(ctx.tools.definitions().map(t=>t.name));
    const mcp=ctx.get('hoshinoMcp') as {invoke(op:string,args:Data):Promise<any>}|undefined;
    const connectors=ctx.get('hoshinoConnectors') as {invoke(op:string,args:Data):Promise<any>}|undefined;
    const servers=await mcp?.invoke('status',{}).catch(()=>undefined);
    const configured=await connectors?.invoke('list',{}).catch(()=>undefined);
    return {kernel:inactive.length?'degraded':'ready',inactivePlugins:inactive,
     ...(inactive.length?{inactiveHint:'A built-in plugin failed to register. Inspect the kernel logs.'}:{}),
     dsh:'0.2.2-alpha.2',node:process.version,configErrors:Object.fromEntries(config.errors),bridge:await bridge('capabilities'),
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
   case 'schedule-delete':return ctx.schedule.delete({sessionId:String(args.sessionId),id:String(args.id)} as any);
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
 ctx.provide('mobileM2',{config,invoke,syncTools,cardAllows:(sid,tool)=>{
  const opts=ctx.mobilePolicy.options.get(sid),mode=modeFor(sid);
  if(!opts||ctx.get('hoshinoSquadPolicy')?.locked(sid)||!modeAllows(mode,tool)||!ctx.tools.definitions().some(t=>t.name===tool))return false;
  if(tool==='audio_master_switch_profile')return opts.tier!=='read-only' && !opts.planMode && !mode.readOnly;
  return tool==='audio_master_status'||tool==='phone_device_status';
 },approve:(action,ask)=>approval(ctx,config,action,ask),noApproval:(sid:string)=>isNoApproval(ctx,config,sid)});
 const tools:Array<[string,string,Data,string]>=[
  ['self_read','Read a public self file, including source working copy.',{path:{type:'string',required:true}},'read'],
  ['self_write','Write public self configuration, DSL, plugin or source, with checkpoint.',{path:{type:'string',required:true},content:{type:'string',required:true}},'write'],
  ['self_diff','Preview a proposed text change without writing.',{path:{type:'string',required:true},content:{type:'string',required:true}},'diff'],
  ['self_apply','Apply a proposed self file edit after policy approval.',{path:{type:'string',required:true},content:{type:'string',required:true}},'apply'],
  ['self_snapshot','Take a workspace checkpoint before changing files.',{},'snapshot'],
  ['self_rollback','Restore a workspace checkpoint, preserving a safety snapshot.',{id:{type:'string',required:true}},'rollback-workspace'],
  ['self_doctor','Inspect kernel, schema errors and native bridge capabilities.',{},'doctor'],
  ['self_build','Push the Harness source working copy to your configured GitHub fork and dispatch a signed build.',{message:{type:'string'}},'build'],
  ['self_update','Poll the last self-build and install its matching signed artifact. Or supply a direct HTTPS APK URL and SHA256.',{url:{type:'string'},sha256:{type:'string'}},'update'],
  ['web_search','Search free sources with automatic fallback; returns source URLs.',{query:{type:'string',required:true}},'search'],
  ['web_fetch','Fetch a page as text/Markdown without a service key.',{url:{type:'string',required:true}},'fetch'],
  ['export_handoff','Write a portable, local task handoff with completed operation IDs, evidence, the current Git revision when available, and hashes of explicitly selected workspace attachments. Completed operations must not be replayed.',{goal:{type:'string',required:true},completed:{type:'array',items:{type:'object',additionalProperties:false,properties:{id:{type:'string'},evidence:{type:'string'}}}},attachments:{type:'array',items:{type:'string'}}},'export-handoff'],

  ['browser_session','Open an isolated browser page or use snapshot, click, wait, and close. Click takes an exact ref from the current snapshot and a stable operation_id. A sent receipt means click was dispatched; use snapshot or wait to verify effects.',{operation:{type:'string',enum:['open','snapshot','click','wait','close'],required:true},url:{type:'string'},ref:{type:'string'},operation_id:{type:'string'},text:{type:'string'},timeout_ms:{type:'number'}},'browser-session'],
  ['web_render','Render a remote page using Android WebView; optionally click/input/scroll under approval.',{url:{type:'string',required:true},script:{type:'string'},screenshot:{type:'boolean'}},'render'],
  ['ask_user','Ask the user a question with optional choices; the card and notification remain outside process folding.',{question:{type:'string',required:true},options:{type:'array',items:{type:'string'}}},'question'],
  ['deliver_file','Deliver a generated workspace file as a native file card.',{path:{type:'string',required:true},name:{type:'string'}},'deliver'],
  ['ensure_tools','Install optional free local media/document/speech/git/native-build tools on demand.',{group:{type:'string',required:true}},'ensure-tools'],
  ['plugin_market','Read-only plugin market: search every configured DSH plugin index (query, category, sort=popular|latest), show one plugin by exact name (versions, install source, compatibility), or list market-installed plugins with available updates (installed=true). Web-UI-only plugins are hidden unless include_web=true.',{query:{type:'string'},name:{type:'string'},source:{type:'string'},category:{type:'string'},sort:{type:'string'},limit:{type:'number'},installed:{type:'boolean'},include_web:{type:'boolean'}},'plugin-market'],
  ['plugin_market_install','Install a plugin listed in the plugin market by exact package name (from plugin_market). The app downloads it from the fastest reachable mirror with integrity check, then it is installed and hot-loaded. Optional version, source (index URL), force=true to install a version whose DSH engine range does not match.',{name:{type:'string',required:true},version:{type:'string'},source:{type:'string'},force:{type:'boolean'}},'plugin-market-install'],
  ['plugin_market_update','Update market-installed plugins to their recommended version: name for one plugin, or all=true for every plugin with an update.',{name:{type:'string'},all:{type:'boolean'}},'plugin-market-update'],
  ['plugin_market_uninstall','Uninstall a market-installed plugin by package name (unloads it and deletes its files).',{name:{type:'string',required:true}},'plugin-market-uninstall'],
  ['plugin_install','Install an original Cordis/dsh plugin from npm, git, local directory or tgz.',{spec:{type:'string',required:true}},'install-plugin'],
 ];
 const localTools: Array<[string, string, Data]> = [
  ['preference_list', 'Read user-approved local preferences. The user controls access in Settings.', {}],
  ['preference_save', 'Save a preference only when the user explicitly asks. Never store credentials or private identifiers.', {name:{type:'string',required:true},description:{type:'string',required:true}}],
  ['tracker_list', 'List the native local trackers pinned to the Hoshino workbench.', {}],
  ['tracker_create', 'Create and pin a local tracker, such as water, spending, or habits. An optional daily target shares the specified unit.', {title:{type:'string',required:true},unit:{type:'string',required:true},target:{type:'number'}}],
  ['tracker_record', 'Record a positive quantity in a local tracker.', {id:{type:'string',required:true},value:{type:'number',required:true},note:{type:'string'}}],
  ['tracker_read', 'Read the last seven days of totals and the most recent entries for a tracker.', {id:{type:'string',required:true}}],
 ];
 for (const [tool, description, parameters] of localTools) {
  ctx.tools.register(defineTool({name:tool,description,parameters:parameters as any,output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
   async execute(args,exec) { return JSON.stringify(await originalCall('workbench',{...args,action:tool},exec.signal)); }}));
 }
 // Forward the vetted native JPEG as a real tool image. A pathname alone cannot be seen by a model.
 ctx.tools.register(defineTool({
  name: 'inspect_render',
  description: 'Render a workspace SVG or HTML offline and check clipping, overflow and blank areas. responsive=true checks 390×844 and 1280×800. Remote assets are blocked. Only a bounded local button assertion (verify_click_id plus verify_text) allows inline scripts, still offline; it measures console errors and checks new visible text. vision=true gives an image directly to an image-capable model, once per file content; deliver_preview=false avoids temporary chat cards.',
  parameters: {path:{type:'string',required:true},width:{type:'number'},height:{type:'number'},screenshot:{type:'boolean'},vision:{type:'boolean'},responsive:{type:'boolean'},deliver_preview:{type:'boolean'},verify_click_id:{type:'string'},verify_text:{type:'string'}},
  output: {
   schema:{type:'string'},
   render:(_,value)=>{
    const {modelAttachment, ...data} = JSON.parse(value) as Data & {modelAttachment?: ImageAttachmentRef};
    return [{type:'text',text:JSON.stringify(data)},...(modelAttachment?[{type:'image' as const,attachment:modelAttachment}]:[])];
   },
  },
  async execute(args,exec) {
   const sessionId=exec.agent?.id;
   const step=ctx.get('hoshinoWorkflows')?.currentStep(sessionId,exec.name,exec.callId);
   const callId=step?step.outerCallId:exec.rootCallId;
   const route=exec.agent?.session.requestHeader()?.config;
   const provider=route?.provider ?? exec.agent?.options.provider;
   const model=route?.model ?? exec.agent?.options.model;
   const canSee = args.vision === true && args.screenshot !== false && !!provider && !!model
    && !!await ctx.llm.resolveModelInfo(provider,model,exec.signal).then(m=>m.inputModalities?.includes('image'),()=>false);
   exec.signal.throwIfAborted();
   const gate=ctx.get('hoshinoDeliveryGate');
   const proofFile=gate && exec.agent && args.responsive===true
    ? await workspacePath(workspace,String(args.path)) : undefined;
   const ticket=exec.agent&&proofFile&&gate?.begin(exec.agent,dirname(proofFile),proofFile);
   const result=await invoke('inspect-render',{...args,vision:canSee,sessionId,...(callId?{callId}:{})},exec.signal);
   if (ticket && gate && args.responsive === true && args.screenshot !== false) {
    const file=String(args.path).split('/').at(-1)?.slice(0,95)??'workspace document';
    const phone=result.views?.phone, desktop=result.views?.desktop;
    function clean(v: any, w: number) {
      return !!v && typeof v.screenshot==='string' && v.cssWidth===w &&
        Array.isArray(v.findings) && v.findings.length===0;
    }
    gate.record(ticket,'mobile',clean(phone,390),`${file}: measured Android WebView 390 px`);
    gate.record(ticket,'desktop',clean(desktop,1280),`${file}: measured Android WebView 1280 px`);
    if (args.verify_click_id && args.verify_text) {
     const measured=[phone,desktop].every(v=>!!v&&v.consoleErrors===0&&v.blockedRequests===0);
     gate.record(ticket,'telemetry',measured,`${file}: isolated offline WebView console and blocked requests`);
     gate.record(ticket,'interaction',measured&&phone.localInteraction===true&&desktop.localInteraction===true,
      `${file}: local button changed visible text in both viewports`);
    }
   }
   const source=result.views?.phone ?? result;
   let image: ImageAttachmentRef | undefined;
   if (canSee && typeof source.visionImage==='string') {
    try {
     // Only the renderer's capped JPEG, not any image or other file named by a tool response.
     const folder=await workspacePath(workspace,join(workspace,'web-captures'));
     const path=await workspacePath(workspace,source.visionImage);
     if (dirname(path)!==folder || !/^vision-[a-f0-9-]{36}\.jpg$/i.test(path.split('/').at(-1)??'')) throw Error('Invalid render attachment');
     const file=await open(path,'r');
     try {
      const meta=await file.stat();
      if (!meta.isFile() || meta.size<4 || meta.size>256*1024 || meta.size!==source.visionBytes) throw Error('Invalid render attachment size');
      const bytes=Buffer.alloc(meta.size);
      let offset=0;
      while(offset<bytes.length) {
       const part=await file.read(bytes,offset,bytes.length-offset,offset);
       if(!part.bytesRead) throw Error('Incomplete render attachment');
       offset+=part.bytesRead;
      }
      if(bytes[0]!==0xff || bytes[1]!==0xd8 || bytes.at(-2)!==0xff || bytes.at(-1)!==0xd9) throw Error('Invalid render JPEG');
      exec.signal.throwIfAborted();
      image=await ctx.attachments.saveImage({data:bytes,mediaType:'image/jpeg',name:'visual-review.jpg'});
     } finally { await file.close(); }
    } catch {
     exec.signal.throwIfAborted();
     result.visionStatus='attachment_unavailable';
    }
   }
   result.visionAttached=!!image;
   return JSON.stringify({...result,...(image?{modelAttachment:image}:{})});
  },
 }));
 for(const [tool,description,parameters,action]of tools)ctx.tools.register(defineTool({name:tool,description,parameters:parameters as any,output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},async execute(args,exec){
  const anchored=action==='deliver';
  const step=anchored?ctx.get('hoshinoWorkflows')?.currentStep(exec.agent?.id,exec.name,exec.callId):undefined;
  const callId=step?step.outerCallId:exec.rootCallId;
  return JSON.stringify(await invoke(action,{...args,sessionId:exec.agent?.id,...(anchored&&callId?{callId}: {})},exec.signal));
 }}));
}



