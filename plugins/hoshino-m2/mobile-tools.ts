import { defineTool } from '@deepseek-ai/dsh-tools';
import { open } from 'node:fs/promises';
import type { ImageAttachmentRef } from '@deepseek-ai/dsh-attachment';
import { join, dirname } from 'node:path';
import { type Data } from './config.js';
import { approval, isNoApproval } from './approval.js';
import { search } from './web.js';
import { checkpoint } from './operations.js';
import { modeAllows } from './tool-mask.js';

import type { MobileBinding } from './index.js';
import type { createMobileCommands } from './mobile-commands.js';

export function installMobileTools(binding: MobileBinding, invoke: ReturnType<typeof createMobileCommands>) {
  const {
    ctx, config, syncTools, modeFor, originalCall, workspace, workspacePath,
  } = binding;
 ctx.provide('mobileM2',{config,invoke,syncTools,cardAllows:(sid,tool)=>{
  const opts=ctx.mobilePolicy.options.get(sid),mode=modeFor(sid);
  if(!opts||ctx.get('hoshinoSquadPolicy')?.locked(sid)||!modeAllows(mode,tool)||!ctx.tools.getAll().some(t=>t.name===tool))return false;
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

  ['browser_session','Open an isolated browser page or use snapshot, click, wait, and close. Click takes an exact ref from the current snapshot and a stable operation_id. A sent receipt means click was dispatched; use snapshot or wait to verify effects. For local projects use engine=cdp with path or a loopback url, then browser_act or browser_snapshot.',{engine:{type:'string',enum:['cdp','isolated']},path:{type:'string'},tab:{type:'string'},out:{type:'string'},width:{type:'number'},height:{type:'number'},operation:{type:'string',enum:['open','snapshot','click','wait','close'],required:true},url:{type:'string'},ref:{type:'string'},operation_id:{type:'string'},text:{type:'string'},timeout_ms:{type:'number'}},'browser-session'],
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
  if(action==='browser-session'&&(args.engine==='cdp'||args.path||args.tab)){
    const preview=ctx.get('browserPreview');
    if(!preview)throw Error('浏览器工坊尚未激活');
    return JSON.stringify(await preview(args,exec));
  }
  const anchored=action==='deliver';
  const step=anchored?ctx.get('hoshinoWorkflows')?.currentStep(exec.agent?.id,exec.name,exec.callId):undefined;
  const callId=step?step.outerCallId:exec.rootCallId;
  return JSON.stringify(await invoke(action,{...args,sessionId:exec.agent?.id,...(anchored&&callId?{callId}: {})},exec.signal));
 }}));
}
