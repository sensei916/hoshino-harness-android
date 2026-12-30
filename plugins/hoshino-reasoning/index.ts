import {defineTool} from '@deepseek-ai/dsh-tools';
import type {Agent as ParentAgent} from '@deepseek-ai/dsh-agent';
function parentAgentOptionsForDelegation(agent?: ParentAgent) {return {...agent?.options,...agent?.model.current()};}
import type {Context} from '../../node-host/src/platform.js';
import {randomUUID} from 'node:crypto';
import type {} from '../hoshino-unified/index.js';
import {LEVELS,LABELS,parseLevel,wireEffort,childEffort,deepThinkPrompt,ultraPrompt,runPool,clampConcurrency,parseFloor,clipArgs,outputText,rank,type Level,type ChildStep} from './core.js';

/**
 * m2.32 推理等级插件（详见 docs/m2.32-reasoning-slider-ultra.md）。
 * - 会话的推理档由 App 每轮随 session-options 送来（reasoning / nativeReasoning / ultraConcurrency / ultraFloor，存在 mobilePolicy.options）。
 * - 不支持原生推理参数的模型：按档注入「深度思考」提示词；Ultra：注入编排策略 + 开放 subagent_batch。
 * - subagent_batch：复用 dsh 原生子代理运行时（ctx.subagents.startActivation，spawn 后端，独立上下文），delivery=caller 同步收结果；
 *   并发上限（默认 3，1–5）、单个超时、随父工具调用取消；子代理推理等级保底「高」（可设 Max）；子代理的每一步经桥
 *   subagent-progress 推给 App，在步骤流里显示成可折叠的「子代理 · 名称」组。
 * - reasoning_level：AI 查询 / 设置当前推理等级（设置经桥 reasoning-level 回写 App 输入栏，推理参数从下一条消息起生效）。
 */
export const name='hoshino-reasoning';
export const inject=['androidBridge','tools','systemPrompt','agents','mobilePolicy','mobileM2','hoshinoUnified'];
type Opt={reasoning?:string;nativeReasoning?:boolean;wireEffort?:string;ultraConcurrency?:number;ultraFloor?:string;model?:string};
const text={schema:{type:'string'} as const,render:(_:unknown,value:string)=>[{type:'text' as const,text:value}]};

export function apply(ctx:Context){
 const kernel=ctx.hoshinoUnified;
 const unregister=[kernel.component('subagents','agents','并行子代理（Ultra，只读、输出上限）与推理等级',['plugins/hoshino-reasoning/index.ts','plugins/hoshino-reasoning/core.ts']),
  kernel.component('skills','agents','技能引擎（DSH 原版 skill + 自定义技能目录）',['plugins/android-skills/index.ts'])];
 ctx.effect(()=>()=>{unregister.forEach(f=>f());});
 const bridge=ctx.androidBridge;
 const opts=(id:string|undefined):Opt=>(id?ctx.mobilePolicy.options.get(id) as Opt|undefined:undefined)??{};
 const levelOf=(id:string|undefined):Level=>parseLevel(opts(id).reasoning)??'medium';
 // ---- 提示词：每轮按会话档位附上（Ultra 编排 / 非原生模型的深度思考） ----
 ctx.systemPrompt.context({name:'hoshino-reasoning',order:502,required:true,text:()=>{
  const id=ctx.agents.currentInitiator()?.id;const o=opts(id);if(!o.reasoning)return '';
  const level=levelOf(id);const parts:string[]=[];
  if(o.nativeReasoning===false)parts.push(deepThinkPrompt(level==='ultra'?'max':level));
  if(level==='ultra')parts.push(ultraPrompt(clampConcurrency(o.ultraConcurrency),parseFloor(o.ultraFloor)));
  return parts.filter(Boolean).join('\n');
 }});
 // ---- reasoning_level ----
 ctx.tools.register(defineTool({name:'reasoning_level',
  description:'Read or change this conversation\'s reasoning level (off, low, medium, high, xhigh, max, ultra). ultra = max reasoning plus parallel subagents (subagent_batch). Set it only when the user asks or clearly wants deeper/faster work; the new level\'s model parameters apply from the next message.',
  parameters:{action:{type:'string',enum:['get','set'],description:'get (default) or set'},level:{type:'string',enum:[...LEVELS],description:'Required for set.'}},
  output:text,
  async execute(args:any,exec:any){
   const id=String(exec.agent?.id??'');const o=opts(id);
   if(args.action==='set'){
    const level=parseLevel(args.level);if(!level)throw Error('level must be one of '+LEVELS.join(', '));
    await bridge.call('reasoning-level',{sessionId:id,level});
    const cur=ctx.mobilePolicy.options.get(id) as Opt|undefined;if(cur){cur.reasoning=level;ctx.mobileM2.syncTools(id);}
    return JSON.stringify({ok:true,level,label:LABELS[level],note:level==='ultra'?'Ultra (max reasoning, subagent_batch and its strategy) applies from the next user message.':'Applies from the next user message.'});
   }
   let efforts:string[]|undefined;
   try{const p=parentAgentOptionsForDelegation(exec.agent) as any;const llm:any=ctx.get('llm' as any);if(llm&&p?.provider&&p?.model){const info=await llm.resolveModelInfo(p.provider,p.model,exec.signal);efforts=info?.reasoning?.efforts?.map((e:any)=>String(e.id));}}catch{}
   const level=levelOf(id);
   return JSON.stringify({level,label:LABELS[level],nativeReasoning:o.nativeReasoning!==false,
    sentEffort:o.nativeReasoning===false?null:(o.wireEffort??wireEffort(level,efforts)??null),modelEfforts:efforts??[],
    promptStrategy:o.nativeReasoning===false&&rank(level)>=rank('medium')?'deep-think prompt':null,
    ultra:{subagentConcurrency:clampConcurrency(o.ultraConcurrency),subagentFloor:parseFloor(o.ultraFloor),active:level==='ultra'},
    levels:LEVELS.map(l=>({id:l,label:LABELS[l]}))});
  }}) as any);
 // ---- subagent_batch（仅 Ultra 会话可见，见 hoshino-m2 tool-mask） ----
 type Live={parentId:string;callId:string;title:string;tasks:Array<{id:string;childId:string;name:string;status:'pending'|'running'|'done'|'failed';steps:ChildStep[];startedAt:number;durationMs:number;tokens:{input:number;output:number;reasoning:number};effort:string;error?:string}>;timer?:NodeJS.Timeout;dirty:boolean};
 const byChild=new Map<string,{live:Live;index:number;abort?:AbortController}>();
 const push=(live:Live,now=false)=>{
  live.dirty=true;if(live.timer&&!now)return;
  const send=()=>{live.timer=undefined;if(!live.dirty)return;live.dirty=false;
   void bridge.call('subagent-progress',{sessionId:live.parentId,callId:live.callId,title:live.title,tasks:live.tasks.map(t=>({id:t.id,name:t.name,status:t.status,steps:t.steps.slice(-60),startedAt:t.startedAt,durationMs:t.durationMs,tokens:t.tokens,effort:t.effort,error:t.error??''}))}).catch(()=>{});};
  if(now){if(live.timer)clearTimeout(live.timer);send();}else live.timer=setTimeout(send,300);
 };
 ctx.on('session/event',(session:any,event:any)=>{
  const hit=byChild.get(String(session?.id??''));if(!hit)return;const t=hit.live.tasks[hit.index]!;const d=event?.data??{};
  try{
   if(event.type==='tool/call'){t.steps.push({id:String(d.callId??t.steps.length),name:String(d.name??'tool'),args:clipArgs(d.arguments),state:'running',startedAt:Date.now(),ms:0});push(hit.live);}
   else if(event.type==='tool/result'){const m=d.message??{};const s=t.steps.find(x=>x.id===String(m.toolCallId));if(s){s.state=m.isError?'failed':'done';s.ms=Date.now()-s.startedAt;}push(hit.live);}
   else if(event.type==='assistant/message'){const u=d.usage??{};t.tokens.input+=Number(u.inputTokens??0);t.tokens.output+=Number(u.outputTokens??0);t.tokens.reasoning+=Number(u.reasoningTokens??0);if(t.tokens.output>=12_000)hit.abort?.abort(new Error('Subagent output token budget reached'));push(hit.live);}
  }catch{}
 });
 ctx.tools.register(defineTool({name:'subagent_batch',
  description:'Ultra reasoning only: run several self-contained subtasks in parallel subagents (own context each, reasoning at High or above) and wait for all results. Use once per decomposition with 2+ independent tasks; then verify and synthesize yourself.',
  parameters:{tasks:{type:'array',required:true,description:'2 or more independent subtasks.',items:{type:'object',additionalProperties:true,properties:{name:{type:'string',description:'Short label (2-6 words).'},prompt:{type:'string',description:'Complete task with every fact the child needs; it cannot see this conversation.'}}}},
   timeout_s:{type:'number',description:'Per-subagent time limit in seconds (default 600, max 1800).'}},
  output:text,
  isConcurrencySafe:()=>false,
  async execute(args:any,exec:any){
   const parent=exec.agent;if(!parent)throw Error('subagent_batch requires a calling agent');
   const id=String(parent.id);const o=opts(id);
   if(levelOf(id)!=='ultra')throw Error('subagent_batch is only available at the Ultra reasoning level (reasoning_level set ultra, or the user picks Ultra).');
   const subagents:any=ctx.get('subagents' as any);if(!subagents)throw Error('Subagent runtime is still starting; retry in a few seconds.');
   const raw=Array.isArray(args.tasks)?args.tasks:[];
   const tasks=raw.map((t:any,i:number)=>({name:String(t?.name??t?.description??`任务 ${i+1}`).slice(0,40),prompt:String(t?.prompt??t?.task??'').trim()})).filter((t:any)=>t.prompt);
   if(!tasks.length)throw Error('tasks needs at least one {name, prompt}');
   if(tasks.length>12)throw Error('At most 12 subtasks per batch');
   const concurrency=clampConcurrency(o.ultraConcurrency);const floor=parseFloor(o.ultraFloor);
   const timeoutMs=Math.min(1800,Math.max(30,Number(args.timeout_s)||600))*1000;
   const p=parentAgentOptionsForDelegation(parent) as any;
   let efforts:string[]|undefined;
   try{const llm:any=ctx.get('llm' as any);if(llm&&p?.provider&&p?.model){const info=await llm.resolveModelInfo(p.provider,p.model,exec.signal);efforts=info?.reasoning?.efforts?.map((e:any)=>String(e.id));}}catch{}
   const native=p?.reasoningEffort!==undefined&&o.nativeReasoning!==false;
   const effort=native?childEffort(floor,efforts,String(p.reasoningEffort)):undefined;
   const live:Live={parentId:id,callId:String(exec.rootCallId??exec.callId??randomUUID()),title:`Ultra · ${tasks.length} 个子代理并行`,dirty:false,
    tasks:tasks.map((t:any,i:number)=>({id:`${i}`,childId:randomUUID(),name:t.name,status:'pending' as const,steps:[],startedAt:0,durationMs:0,tokens:{input:0,output:0,reasoning:0},effort:effort??(floor==='max'?'prompt:max':'prompt:high')}))};
   live.tasks.forEach((t,i)=>byChild.set(t.childId,{live,index:i}));
   push(live,true);
   const maxDepth=(()=>{try{return subagents.resolveMaxDepth(3);}catch{return undefined;}})();
   const preface=`You are subagent "${'$NAME'}" working for a main agent that runs at Ultra reasoning. Work on your task independently using read-only inspection; do not ask the user questions unless truly blocked. `+
    `End with a concise, self-contained result (findings, evidence, file paths, open issues) for the main agent to merge.`+(native?'':'\n'+deepThinkPrompt(floor==='max'?'max':'high'));
   const results=await runPool<{text:string;stop:string}>(tasks.map((t:any,i:number)=>({index:i,run:async(parentSignal:AbortSignal)=>{
    const row=live.tasks[i]!;
    const budget=new AbortController();
    const signal=AbortSignal.any([parentSignal,budget.signal]);
    const state=byChild.get(row.childId);
    if(state)state.abort=budget;
    const childPolicy=ctx.mobilePolicy.options;
    childPolicy.set(row.childId,{tier:'read-only',planMode:true});
    try {
    const receipt=await subagents.startActivation({provider:'spawn',label:t.name,childId:row.childId,signal,delivery:'caller',
     prompt:[{type:'text',text:preface.replace('$NAME',t.name)+'\n\nTask:\n'+t.prompt}],parent,agentOptions:{maxTokens:Math.min(6_000,Number(p?.maxTokens)||6_000),...(effort?{reasoningEffort:effort}:{})},...(maxDepth!==undefined?{maxDepth}:{})});
    const onAbort=()=>{void Promise.resolve().then(()=>receipt.dispose()).catch(()=>{});};
    if(signal.aborted)onAbort();else signal.addEventListener('abort',onAbort,{once:true});
    try{const r=await receipt.result;return {text:outputText(r?.output),stop:String(r?.stopReason??'')};}
    finally{signal.removeEventListener('abort',onAbort);}
    } finally { childPolicy.delete(row.childId); }
   }})),concurrency,timeoutMs,exec.signal,{onStart:i=>{const row=live.tasks[i]!;row.status='running';row.startedAt=Date.now();push(live);}});
   const lines:string[]=[];
   results.forEach((r,i)=>{const row=live.tasks[i]!;row.durationMs=row.startedAt?Date.now()-row.startedAt:0;
    for(const s of row.steps)if(s.state==='running'){s.state=r.status==='fulfilled'?'done':'failed';s.ms=Date.now()-s.startedAt;}
    if(r.status==='fulfilled'&&r.value.stop!=='error'){row.status='done';row.durationMs=row.durationMs||0;}else{row.status='failed';row.error=r.status==='rejected'?r.reason:'stopped with an error';}
    byChild.delete(row.childId);
    const tok=row.tokens;const head=`## ${i+1}. ${row.name} — ${row.status==='done'?'done':'failed: '+row.error} (${Math.round(row.durationMs/1000)}s, ${row.steps.length} steps, tokens in ${tok.input} / out ${tok.output}${tok.reasoning?` / reasoning ${tok.reasoning}`:''})`;
    lines.push(head+'\n'+(r.status==='fulfilled'?(r.value.text||'(no final text)'):'').slice(0,12000));});
   push(live,true);
   const total=live.tasks.reduce((a,t)=>({i:a.i+t.tokens.input,o:a.o+t.tokens.output}),{i:0,o:0});
   return `Subagents: ${live.tasks.filter(t=>t.status==='done').length}/${live.tasks.length} done, concurrency ${concurrency}, child reasoning ${effort??'deep-think prompt'}; tokens in ${total.i} / out ${total.o}.\nVerify and synthesize these yourself:\n\n`+lines.join('\n\n');
  }}) as any);
}
