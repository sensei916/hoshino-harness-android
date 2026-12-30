import {judgeCandidate} from './candidates.js';
import {Reviews} from './review.js';
import {StudioReceipts} from './receipts.js';
import {registerProbes} from './probes.js';
import type {} from '../hoshino-unified/studio.js';
import {defineTool} from '@deepseek-ai/dsh-tools';
import {createUserMessage} from '@deepseek-ai/dsh-llm';
import {relative,resolve,dirname,isAbsolute} from 'node:path';
import {realpath} from 'node:fs/promises';
import type {Server} from 'node:http';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/index.js';
import type {} from '../hoshino-context/index.js';
import type {} from '../hoshino-outcome/index.js';
import type {} from '../hoshino-code-intel/index.js';
import type {} from '@deepseek-ai/dsh-working-directory';
import {DeliveryLedger,domainsFor,isMutation,projectRequest,type Ticket,type Check,type Domain} from './engine.js';
import {verifyLocal,ownedApi,scoped,type ApiSuite} from './validators.js';
import type {} from '../hoshino-craft-loop/index.js';
export const name='hoshino-delivery-gate';
export const inject=['studioRuntime','androidBridge','tools','agents','workingDirectory','hoshinoUnified','hoshinoContext','hoshinoGrounding','hoshinoCodeIntel'];
export interface DeliveryService{
 judge(sid:string,root:string,tests:string[],signal:AbortSignal):ReturnType<typeof judgeCandidate>;
 latest(id:string):ReturnType<DeliveryLedger['latest']>;
 observeStudio(a:any,root:string,tool:string,args:any):((r:unknown)=>Promise<void>)|undefined;
 wantsWorkspaceGuidance(human:string):boolean;
 begin(agent:any,project?:string,sourceFile?:string):Ticket;
 record(t:Ticket,key:Check,ok:boolean,detail:string):boolean;
 snapshot(agent:any):ReturnType<DeliveryLedger['snapshot']>;
 verifyApprovedApi(agent:any,project:string,server:Server,suite:ApiSuite,signal:AbortSignal):Promise<void>;
}
declare module '@deepseek-ai/cordis'{interface Context{hoshinoDeliveryGate:DeliveryService}}
const asArgs=(v:any)=>{if(typeof v!=='string')return v??{};try{return JSON.parse(v);}catch{return {};}};
const text=(a:any)=>Array.isArray(a)?a.filter(x=>x?.type==='text').map(x=>String(x.text)).join('\n'):'';
function events(a:any){
  const list:any[]=[];
  for(let i=(a?.session?.seq??0)-1;i>=0&&list.length<8192;i--){const e=a.session.eventAt(i);if(!e)break;list.push(e);if(e.type==='turn/start')break;}
  return list.reverse();
}
const turnOf=(a:any)=>Number(events(a)[0]?.data?.turn??0);
function summarize(es:any[]){
  const html:string[]=[],files:string[]=[],materials:string[]=[],users:string[]=[];let last='',ended=false;
  const calls=new Map<string,{n:string;a:any}>();
  for(const e of es){
    if(e.type==='user/message'&&e.data?.source?.kind==='user')users.push(text(e.data.content).slice(0,4000));
    if(e.type==='assistant/message')last=text(e.data.message?.content);
    if(e.type==='tool/call')calls.set(e.data.callId,{n:e.data.name,a:asArgs(e.data.arguments)});
    if(e.type!=='tool/result'||e.data?.message?.isError)continue;
    const m=e.data.message,c=calls.get(m.toolCallId);if(!c)continue;const raw=text(m.content);
    if(c.n==='end_not_done')ended=true;
    if(['read','self_read','project_symbol_index','repo_map_snapshot','lsp_diagnostics','web_search','web_fetch','fetch_url','read_file','mcp_resource_read'].includes(c.n))materials.push(raw.slice(0,25000));
    if(isMutation(c.n,c.a)){
      const changed:string[]=[];
      if(c.n==='apply_structured_patch')changed.push(...(c.a.edits??[]).map((x:any)=>x.path));
      else if(c.n==='artifact'){try{const p=JSON.parse(raw).published;if(typeof p==='string')changed.push(p);}catch{}}
      else if(typeof c.a.file_path==='string')changed.push(c.a.file_path);
      else if(typeof c.a.path==='string')changed.push(c.a.path);
      for(const p of changed.filter(x=>typeof x==='string')){files.push(p);if(/\.html?$/i.test(p))html.push(p);}
    }
  }
  return {human:users.join('\n'),files:files.slice(-128),entry:html.at(-1),last:last.slice(0,24000),materials:materials.slice(-12),ended};
}
const output={schema:{type:'string'} as const,render:(_:unknown,v:string)=>[{type:'text' as const,text:v}]};
export function apply(ctx:Context){
  const led=new DeliveryLedger(), ws=ctx.androidBridge.bootstrap.workspace;
  const observed=new Map<string,{turn:number;rev:number;key:string}>(),disclosures=new Map<string,string>();
  const tap=(seam:any,fn:(...a:any[])=>any)=>ctx.hoshinoUnified.tap(ctx as any,seam,fn,{name:'delivery '+seam,component:'delivery-gate',layer:'lifecycle'});
  const off=ctx.hoshinoUnified.component('delivery-gate','lifecycle','交付前的本地证据门禁',['plugins/hoshino-delivery-gate/index.ts','plugins/hoshino-delivery-gate/validators.ts']);ctx.effect(()=>off);
  const receipts=new StudioReceipts(led),reviews=new Reviews();
  const svc:DeliveryService={
    latest:id=>led.latest(id),
    judge:(sid,root,tests,signal)=>judgeCandidate(ctx.studioRuntime,sid,root,tests,signal),
    observeStudio(agent,root,tool,args){
      if(!agent||!/^((model3d_(build|qa|turntable))|browser_verify|media_(cut_compose|qa_frames)|service_(launch|probe|teardown))$/.test(tool))return;
      const source=tool==='browser_verify'&&args.path?resolve(root,args.path):undefined;
      const t=led.begin(agent.id,turnOf(agent),root,source);
      return result=>receipts.accept(ctx.studioRuntime,t,tool,args,result);
    },
    wantsWorkspaceGuidance:human=>!!projectRequest(human),
    begin(a,p,sourceFile){
      if(!a?.id)throw Error('Agent-bound receipt required');
      const project=p===undefined?undefined:resolve(ws,p);
      if(sourceFile&&(!project||!isAbsolute(sourceFile)||dirname(sourceFile)!==project))throw Error('Visual receipt needs its resolved source file and exact parent directory');
      return led.begin(a.id,turnOf(a),project,sourceFile);
    },
    record:(t,k,ok,detail)=>led.record(t,k,ok,detail),
    snapshot:a=>led.snapshot(a.id,turnOf(a)),
    async verifyApprovedApi(a,project,server,suite,signal){const p=await scoped(ws,project),t=svc.begin(a,p);await ownedApi(server,suite,(k,ok,d)=>{led.record(t,k,ok,d);},AbortSignal.any([signal,AbortSignal.timeout(60000)]));},
  };
  ctx.provide('hoshinoDeliveryGate',svc);
  if(ctx.studioRuntime)registerProbes(ctx,svc,led,turnOf);
  // Changes by another agent in a shared workspace invalidate old receipts too. Failed commands may partially write.
  tap('tools/post-execute',async(e,_r,next)=>{try{return await next();}finally{if(isMutation(e.name,asArgs(e.arguments)))led.dirty();}});
  tap('agent/disposed',({agent})=>{reviews.forget(agent.id);receipts.forget(agent.id);led.dispose(agent.id);observed.delete(agent.id);disclosures.delete(agent.id);});
  // The owner can explicitly choose Chat (no tools). A chat-only turn should never
  // spin up project validators or paid repair turns for an inline answer about code.
  const textOnly=(a:any)=>{const id=(ctx as any).get?.('mobilePolicy')?.options?.get(a.id)?.mode;
    if(id!=='chat')return false;
    const modes=(ctx as any).get?.('mobileM2')?.config?.get('modes.json')?.modes;
    const chosen=Array.isArray(modes)?modes.find((m:any)=>m.id===id):undefined;
    return chosen?.id==='chat'&&Array.isArray(chosen.tools)&&chosen.tools.length===0;
  };
  const domainOf=(a:any,e:ReturnType<typeof summarize>)=>domainsFor(textOnly(a)?'':e.human,e.files);
  const verify=async(a:any,sub:string|undefined,entry:string|undefined,signal:AbortSignal,force=false)=>{
    const e=summarize(events(a)),domains=domainOf(a,e),turn=turnOf(a);
    const cwd=await scoped(ws,await ctx.workingDirectory.ensure(a,signal)),prev=led.snapshot(a.id,turn);
    let root=await scoped(cwd,sub?resolve(cwd,sub):(prev.subject||cwd));
    // Never verify a sibling instead of edited sources. Absolute paths from dsh and relative tool paths are both accepted.
    const edits=e.files.map(f=>resolve(cwd,f));
    if(edits.some(p=>{const r=relative(root,p);return r==='..'||r.startsWith('../');})){if(sub)throw Error('Selected project excludes files changed in this turn');root=cwd;}
    const t=svc.begin(a,root);
    if(e.entry && entry && resolve(root,entry)!==resolve(cwd,e.entry))throw Error('Entry must match the HTML changed in this turn');
    if(!entry&&e.entry)entry=relative(root,resolve(cwd,e.entry));
    if(domains.includes('web')&&!entry) {
      const named=Array.from(e.human.matchAll(/(?:^|[\s\x60「“(])([A-Za-z0-9_/-]+\.html?)\b/gi)).at(-1)?.[1];
      entry=named??'index.html';
    }
    if(domains.includes('web')&&entry&&/\.html?$/i.test(entry)){
      const source=resolve(root,entry);
      // Bind browser receipts to the actual canonical file; same-directory siblings are not interchangeable.
      const target=await realpath(source).catch(()=>source);
      led.expected(a.id,turn,target);
    }
    if(!entry&&domains.includes('script'))entry=e.files.map(f=>relative(root,resolve(cwd,f))).filter(f=>/\.(?:sh|py)$/.test(f)).at(-1);
    const key=JSON.stringify([root,entry,domains]);
    const memo=observed.get(a.id);
    if(force||memo?.turn!==turn||memo.rev!==t.revision||memo.key!==key){
      const taken=led.snapshot(a.id,turn).proof;
      const script=taken.execution?.ok&&taken.execution.sha256&&taken.deps?.sha256===taken.execution.sha256;
      await verifyLocal(root,domains,entry,ctx.hoshinoCodeIntel,(k,ok,detail)=>{
        if(script&&domains.length===1&&domains[0]==='script'&&(k==='static'||k==='deps'))return;
        led.record(t,k,ok,detail);
      },signal);
      observed.set(a.id,{turn,rev:t.revision,key});
    }
    if(domains.includes('research')){
      const result=ctx.hoshinoGrounding(e.last,e.materials,e.human),corpus=e.materials.join('\n')+'\n'+e.human;
      const named=[...e.last.matchAll(/\x60([^\x60\n]{2,150})\x60/g)].map(m=>m[1]).filter(v=>/(?:\.[A-Za-z]{1,8}\b|\w+\(\)|\/)/.test(v));
      const missing=[...result.unmatched.map(c=>c.text),...named.filter(v=>!corpus.includes(v))];
      const current=e.materials.filter(v=>v.trim());
      const dates=current.flatMap(v=>[...v.matchAll(/\b20\d\d-\d\d-\d\d\b/g)].map(m=>Date.parse(m[0]))).filter(Number.isFinite);
      const timely=/最新|近期|最近|刚刚|今天|当前|latest|recent|current/i.test(e.human);
      const fresh=dates.some(d=>d<=Date.now()+86400000&&Date.now()-d<=90*86400000);
      led.record(t,'source_freshness',!!current.length&&(!timely||fresh),timely?'需有近 90 天的来源日期，检测到 '+dates.length+' 个日期':'本轮读取来源 '+current.length+' 项');
      const noSources=!e.materials.some(v=>v.trim());led.record(t,'grounding',!noSources&&!missing.length,noSources?'No source was read in this turn':missing.length?'未证实：'+missing.slice(0,12).join('，'):'Concrete claims and named code references checked against '+e.materials.length+' source observations');
    }
    if(ctx.studioRuntime)await receipts.checkFiles(ctx.studioRuntime,t);
    return {domains,turn,summary:e,ticket:t};
  };
  ctx.tools.register(defineTool({name:'delivery_gate_status',description:'Read current host-observed delivery evidence, missing validators and last gate decision. Reports cannot be written/forged with this tool.',parameters:{},output,async execute(_a:any,e:any){return JSON.stringify({...svc.snapshot(e.agent),craft:ctx.get('hoshinoCraft')?.status(e.agent.id)});}} as any));
  ctx.tools.register(defineTool({name:'delivery_verify_project',description:'Run fixed, local, bounded project validators for this delivery. Project must include the changed files; no model-supplied command, host, port or pass status is accepted.',parameters:{project:{type:'string',description:'Relative project directory, if different from the current agent working directory'},entry:{type:'string',description:'Local HTML or script entry if needed'}},output,async execute(args:any,e:any){const r=await verify(e.agent,args.project,args.entry,e.signal,true);return JSON.stringify({domains:r.domains,...svc.snapshot(e.agent)});}} as any));
  tap('agent/turn-stopping',async({agent,turn,signal})=>{
    if(signal.aborted || (ctx as any).get?.('hoshinoSquadPolicy')?.locked?.(agent.id))return;
    const e=summarize(events(agent)),domains=domainOf(agent,e);if(e.ended||textOnly(agent))return;
    const craft=await ctx.get('hoshinoCraft')?.missing(agent,e.human,e.files,turn,signal)
      .catch(()=>['craft_audit · 本轮渲染证据无法核对'])??[];
    if(signal.aborted||!domains.length&&!craft.length)return;
    if(domains.length)try{
      const checked=await verify(agent,undefined,undefined,signal);
      await reviews.crossCheck(ctx,led,checked.ticket,domains,signal);
    }catch(err){if(signal.aborted)return;const t=svc.begin(agent);svc.record(t,domains.includes('research')?'grounding':domains.includes('android')?'compile':'static',false,String((err as Error).message));}
    if(signal.aborted)return;
    const previous=svc.snapshot(agent);
    const permissionBlocked=domains.includes('android')&&(previous.proof.permissions?.ok===false||previous.proof.manifest_perms?.ok===false);
    const decision=led.decide(agent.id,turn,domains,permissionBlocked,craft);
    if(decision.state==='PASS'||decision.state==='SKIP')return;
    if(decision.changeStrategy&&!craft.length)ctx.get('hoshinoQuota')?.escalate?.(agent.id);
    const lines=decision.issues.slice(0,10).map(x=>'• '+x).join('\n');
    const digest=agent.id+':'+turn;
    if(decision.state==='BLOCK'){
      // The host, not the model, publishes the failure. One final disclosure steer is bounded and cannot clear BLOCK.
      if(disclosures.get(agent.id)===digest)return;disclosures.set(agent.id,digest);
      ctx.hoshinoContext.notify(ctx.androidBridge,agent.id,'delivery-gate','交付未通过验证。\n'+lines,{deliveryGate:'BLOCK',turn});
    }
    const body=decision.state==='BLOCK'?'交付未通过，停止自动重试。直接告诉用户以下未通过项，不能宣称完成：\n'+lines:
      '交付拦截 '+decision.attempt+'/'+decision.limit+'。'+(decision.changeStrategy?'相同诊断重复，换一种修复或验证方法。优先调用 codegraph_query 定位根因，使用已配置的高能力模型复核。':'按实测错误定位并修复。')+'\n'+lines+'\n无权限或宿主不支持的能力请如实报告；不要伪造证明。';
    agent.steer(createUserMessage({content:[{type:'text',text:body}],source:{kind:'hoshino-delivery-gate',form:'notice',summary:decision.state} as any}));
  });
}
