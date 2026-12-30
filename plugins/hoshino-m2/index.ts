import type {} from '../hoshino-squad/index.js';
import type {} from '../hoshino-delivery-gate/index.js';
import type {} from '../hoshino-workflows/index.js';
import { hasNonTextInput, hasRetainedAttachment, keepsVisionAdmission, modelPhase, routeFrom,
  TurnRoutes, type ModelRoute } from './model-routing.js';
import type {} from '../android-api/index.js';
import type {} from '../hoshino-unified/index.js';
import type { Context } from '../../node-host/src/platform.js';
import { readFile, writeFile, mkdir, readdir, lstat, appendFile } from 'node:fs/promises';
import { join } from 'node:path';
import { Configuration, modes, defaults, interpolate, treeStamp, atomic, type Data } from './config.js';
import { approval } from './approval.js';
import { checkpoint, selfSnapshot } from './operations.js';
import { UI_SCHEMA, validateOverrides } from '../hoshino-self/overrides.js';
import { createHash } from 'node:crypto';
import { workspacePath } from '../android-policy/paths.js';
import type {} from '@deepseek-ai/dsh-goal';
import type {} from '@deepseek-ai/dsh-schedule';
import type {} from '@deepseek-ai/dsh-subagent';
import { createScope, type Scope } from '@deepseek-ai/dsh-scope';
import { sessionToolDeny, modeAllows } from './tool-mask.js';

import { createMobileCommands } from './mobile-commands.js';
import { installMobileTools } from './mobile-tools.js';

// 与 hoshino-self/skill-check.ts skillVersion 同口径（跨插件不做值导入，见 architecture.test）：整份 SKILL.md 的 SHA-256 前 12 位。
const SKILL_FILE=/^skills\/[^/]+\/SKILL\.md$/i;

const skillVersion=(markdown:string)=>createHash('sha256').update(markdown,'utf8').digest('hex').slice(0,12);

export interface MobileM2 {config:Configuration;cardAllows:(sessionId:string,tool:string)=>boolean;syncTools(sessionId:string):void;invoke(action:string,args:Data):Promise<any>;approve(action:Data,ask:()=>Promise<{approved:boolean;remember?:boolean}>):Promise<{approved:boolean;remember?:boolean}>;
 /** 286/m2.9.2: no-approval mode governs this session (own override, else the nearest parent's, else the default). */
 noApproval(sessionId:string):boolean;
}

declare module '@deepseek-ai/cordis'{interface Context{mobileM2:MobileM2}}

export const name='hoshino-m2';

export const inject=['androidBridge','mobilePolicy','systemPrompt','tools','agents','llm','attachments','hoshinoUnified'];

export async function loadMobile(ctx: Context) {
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
 const syncTools=(id:string)=>{if(syncingTools)return;const item=toolMasks.get(id);if(!item)return;syncingTools=true;try{item.release?.();item.release=undefined;const mode=modeFor(id);const deny=sessionToolDeny(ctx.tools.getAll().map(t=>t.name),mode,ctx.mobilePolicy.options.get(id)?.tier,ctx.mobilePolicy.options.get(id)?.reasoning);if(deny.length)item.release=item.scope.ctx.tools.restrict({deny});}finally{syncingTools=false;}};
 ctx.on('agent/created',({agent})=>{toolMasks.set(agent.id,{scope:createScope(ctx,agent)});syncTools(agent.id);return undefined;});
 ctx.on('agent/disposed',({agent})=>{const item=toolMasks.get(agent.id);toolMasks.delete(agent.id);if(item)void item.scope.dispose();});
 ctx.on('tools/change',()=>{if(!syncingTools)for(const id of toolMasks.keys())syncTools(id);});
 ctx.effect(()=>()=>Promise.all([...toolMasks.values()].map(v=>v.scope.dispose())).then(()=>{}));
 const kernel=ctx.hoshinoUnified;
 type Selection={provider:string;model:string;reasoningEffort?:any};
 type RouteState={agent:any;plan:TurnRoutes;original:Selection;applied:ModelRoute;key:string;retryOffered:boolean};
 const routes=new WeakMap<object,RouteState>();
 let failovers=0;
 const routeTap=(seam:'agent/request'|'agent/request-finish'|'agent/inbox/claimed'|'session/event',fn:(...args:any[])=>any)=>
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
 const offError=routeTap('agent/request-finish',async(payload,next)=>{
    if(payload.reason?.kind !== 'error') return next();
    payload = { ...payload, failure:payload.reason.failure, provider:payload.config?.provider };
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
  for(const [order,layer] of layers.entries()){if(layer.operation==='replace')assembly.sections=[];if(layer.text)assembly.sections.push({order:500+order,name:'hoshino-'+layer.source,text:interpolate(String(layer.text),variables),interpolate:false});}
  if(p.injectTools!==false&&!plainChat)assembly.sections.push({order:515,name:'hoshino-tool-protocol',text:'Use native tool calls and declared schemas. Report only confirmed changes. A saved file is not delivered until its file card is confirmed.',interpolate:false});
  assembly.variables={cwd:workspace,home:workspace,os:'Android',platform:'android',...assembly.variables,...Object.fromEntries(Object.entries(variables).map(([k,v])=>[k,String(v)]))};
  // A persona/agent text carrying a {{name}} this Android kernel never registers (e.g. {{cwd}} from a desktop preset) must not fail the whole turn: keep it literal.
  const tolerate=(target:Data)=>{if(!target||typeof target!=='object')return;const vars=(target.variables??={}) as Record<string,string>;for(const item of [...(target.sections??[]),...(target.contexts??[])] as Data[]){if(item?.interpolate===false||typeof item?.text!=='string')continue;for(const m of item.text.matchAll(/\{\{([a-z][a-z0-9_]*)\}\}/g))if(!Object.hasOwn(vars,m[1]))vars[m[1]]='{{'+m[1]+'}}';}};
  tolerate(assembly as Data);
  const result=await next();
  tolerate(result as Data);
  // Only present this metadata in the UI preview. In the actual call the request
  // prefix owns it, so updating the host never appends a user-role reminder to history.
  if(!(context as Data).hoshinoSessionId)return result;
  const sections=[...result.sections,{name:'hoshino-current-runtime',order:560,
    text:ctx.androidBridge.release.statement,interpolate:false}];
  return {...result,sections};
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
  return {
    originalCall, control, config, ctx, root, refresh, workspace,
    bridge, toolMasks, syncTools, promptLayers, remoteBuild, github, modeFor,
    workspacePath, validateOverrides, UI_SCHEMA, SKILL_FILE, skillVersion,
  };
}

export type MobileBinding = Awaited<ReturnType<typeof loadMobile>>;

export async function apply(ctx: Context) {
  const binding = await loadMobile(ctx);
  installMobileTools(binding, createMobileCommands(binding));
}
