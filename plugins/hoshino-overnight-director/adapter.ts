import {stat,realpath} from 'node:fs/promises';
import {isAbsolute,relative} from 'node:path';
import type {Agent,AgentHandle} from '@deepseek-ai/dsh-agent';
import type {} from '@deepseek-ai/dsh-session-persistence';
import type {SessionId} from '@deepseek-ai/dsh-session';
import {createUserMessage,type ToolCallId} from '@deepseek-ai/dsh-llm';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/timeline.js';
import type {} from '../hoshino-token-diet/index.js';
import type {} from '../hoshino-quota-router/index.js';
import type {} from '../hoshino-delivery-gate/index.js';
import type {} from '../android-policy/index.js';
import type {} from '../hoshino-m2/index.js';
import type {} from '@deepseek-ai/dsh-working-directory';
import type {} from '../hoshino-unified/studio.js';
import {digest,object,type Invocation} from './spec.js';
import type {Job,RecordState,Result,Access} from './graph.js';
import type {MissionEngine,ContextOfStep,Outcome} from './director.js';

export function accessFor(ctx:Context,owner:string):Access{
  const o=ctx.mobilePolicy.options.get(owner)??{},model=ctx.agents.get(owner as SessionId)?.model.current();
  return {mode:o.mode,model:model?.model??o.model,provider:model?.provider,reasoning:o.reasoning,tier:o.tier,planMode:o.planMode};
}
const reads=new Set(['read','repo_map_snapshot','file_fingerprint','delivery_gate_status','codegraph_query',
  'kernel_status','self_inspect','phone_observe','phone_device_status','macro_list','service_logs',
  'local_memory_search','db_schema','craft_status','app_atlas_query','hive_status','netlab_status']);
const nums=['pass','passed','failed','tests','durationMs','latencyMs','elapsedMs','p95','frames','polygons','bytes','views','fps','statusCode'];
function metrics(v:any){
  return object(v)?Object.fromEntries(nums.filter(k=>Number.isFinite(v[k])).map(k=>[k,v[k]])):{};
}
function unpack(v:unknown){
  if(typeof v==='string'&&v.length<2000000){try{return JSON.parse(v);}catch{}}
  return v;
}
type Usage={tokens:number;attempts:number;account?:string;reason?:string;tools:number;bad:boolean;max:number};
export class DshEngine implements MissionEngine{
  readonly sessions=new Map<string,AgentHandle>();
  private usage=new Map<string,Usage>();
  constructor(readonly ctx:Context){
    ctx.on('agent/request-finish',async(p,next)=>{
      const u=this.usage.get(p.agent.id),v=p.usage;
      if(u){
        u.reason=p.reason.kind;u.attempts++;u.account=p.config.provider;
        if(v)u.tokens+=v.totalTokens??(v.inputTokens+v.outputTokens+(v.cacheReadTokens??0)+(v.cacheWriteTokens??0));
        if(u.tokens>u.max)p.agent.cancel({kind:'user'});
      }
      return next();
    },{prepend:true});
    ctx.on('agent/error',({agent})=>{const u=this.usage.get(agent.id);if(u)u.bad=true;});
    ctx.on('tools/pre-execute',async(e:any,next:any)=>{
      const u=this.usage.get(e.agent?.id);if(u)u.tools++;
      return next();
    });
  }
  safe(call:Invocation){return reads.has(call.tool);}
  private async checked(path:string){
    const workspace=await realpath(this.ctx.androidBridge.bootstrap.workspace);
    const p=await realpath(path),r=relative(workspace,p);
    if(p!==path||isAbsolute(r)||r==='..'||r.startsWith('../'))throw Error('原工作区不可用');
    return p;
  }
  private async handle(c:ContextOfStep){
    const ctx=this.ctx,{job,node:n,signal}=c,id=n.sid as SessionId;
    const cwd=await this.checked(n.point.root);
    const parent=ctx.mobilePolicy.options.get(job.owner)??{},previous=job.access;
    const policy={...previous,...parent,
      planMode:previous.planMode||parent.planMode,
      tier:previous.tier==='read-only'?'read-only':(parent.tier??previous.tier)};
    ctx.mobilePolicy.options.set(id,policy);
    const opened=this.sessions.get(id);
    if(opened)return opened.agent;
    const record=await ctx.get('sessionPersistence')?.stat(id,{signal});
    const handle=record?await ctx.agents.resume({resumeSessionId:id,signal}):
      await ctx.agents.create({sessionId:id,signal,meta:{cwd,parentSession:job.owner as SessionId}});
    if(handle.agent.session.header.parentSession!==job.owner){
      await handle.dispose();throw Error('恢复会话不属于本任务');
    }
    this.sessions.set(id,handle);ctx.mobilePolicy.options.set(id,policy);
    const route=ctx.agents.get(job.owner as SessionId)?.model.current();
    if(route)handle.agent.model.select(route);
    else if(previous.provider&&previous.model)handle.agent.model.select({provider:previous.provider,model:previous.model});
    await ctx.workingDirectory.set(handle.agent,cwd,signal);
    return handle.agent;
  }
  private async prompt(a:Agent,c:ContextOfStep,q:Invocation){
    const note=c.strategy==='alternate'?'请换一种工具或验证手段，先核对上次结果，再作最小变更。':
      c.strategy==='fork'?'这是上次有效快照的隔离分支，先复现问题。':
      c.strategy==='review'?'请深度交叉审查并修复前面未完成的步骤。':'';
    const text=[note,'当前任务 '+c.job.title+'，只执行此节点。',String(q.args.prompt),
      '不要创建新的夜间任务。完成后核实交付情况。'].filter(Boolean).join('\n');
    const cancel=()=>a.cancel({kind:'user'});
    c.signal.addEventListener('abort',cancel,{once:true});
    try{
      c.signal.throwIfAborted();
      a.followup(createUserMessage({source:{kind:'user'},content:[{type:'text',text}]}));
      await a.whenIdle();
    }finally{c.signal.removeEventListener('abort',cancel);}
  }
  private async invoke(a:Agent,c:ContextOfStep,q:Invocation,u:Usage):Promise<Outcome>{
    const n=c.node,slot=n.spec.display;
    if(slot&&slot>3&&q.tool!=='hive_handset')throw Error('第 4–9 路需已配对的远端虚拟屏');
    if(q.tool==='agent'){
      await this.prompt(a,c,q);
      const ok=u.reason==='stop'&&!u.bad;
      return {ok,value:{ok,requests:u.attempts},reason:u.reason??'未取得模型回执',retry:!u.tools&&!c.signal.aborted};
    }
    const args={...q.args};
    if(slot&&/^(?:phone_intent_route|phone_display_pool|live_screen_\w+|macro_replay|hive_handset|hybrid_locate)$/.test(q.tool))args.lane=slot;
    else if(slot&&slot!==1&&q.tool.startsWith('phone_'))throw Error('该工具不支持指定的虚拟屏');
    const batch=await this.ctx.tools.execute({agent:a,signal:c.signal,calls:[{type:'tool-call',
      id:n.pending!.ticket as ToolCallId,name:q.tool,arguments:JSON.stringify(args)}]});
    const r=batch.results[0]?.result,value=unpack(r?.value);
    const ok=!!r&&!r.isError&&!(object(value)&&(value.ok===false||value.success===false||value.error));
    return {ok,value,retry:this.safe(q),reason:ok?undefined:String(value??'没有工具回执').slice(0,480)};
  }
  async execute(q:Invocation,c:ContextOfStep):Promise<Outcome>{
    const n=c.node,id=n.sid,a=await this.handle(c),ctx=this.ctx;
    const u:Usage={tokens:0,attempts:0,tools:0,max:n.spec.maxTokens-n.tokens,bad:false};
    this.usage.set(id,u);
    const meter=ctx.get('hoshinoDiet')?.meter;
    meter?.start(id);
    try{
      const before=ctx.get('hoshinoDiet')?.status(id);
      const r=await this.invoke(a,c,q,u);
      const savings=await meter?.finish(id,c.signal);
      const after=ctx.get('hoshinoDiet')?.status(id);
      const v=object(r.value)?r.value:{};
      const bytes=before&&after?after.rawBytes-before.rawBytes-(after.briefBytes-before.briefBytes):0;
      const delta=await this.git(n,'diff','--no-ext-diff','--binary','HEAD').catch(()=>undefined);
      const tree=v.treeHash??v.tree_hash??v.tree??v.elements??v.observation??(q.tool==='phone_observe'?r.value:undefined);
      const latest=ctx.hoshinoDeliveryGate.latest(id);
      const checks=Object.entries(latest.proof).filter(([,p])=>p.ok&&p.revision===latest.revision).map(([k])=>k);
      return {...r,tokens:u.tokens,saved:u.attempts?savings?.saved??0:0,account:u.account,metrics:{...metrics(v),modelRequests:u.attempts,
        measuredOutputs:savings?.count??0,unmeasuredOutputs:savings?.skipped??0,
        reducedBytes:Math.max(0,bytes),toolCalls:u.tools},checks,
        diff:delta===undefined?undefined:digest(delta),tree:tree===undefined?undefined:digest(JSON.stringify(tree))};
    }finally{meter?.cancel(id);this.usage.delete(id);}
  }
  private async git(n:RecordState,...args:string[]){
    const r=await this.ctx.studioRuntime.run('git',args,{cwd:n.point.root,timeoutMs:15000,sid:n.sid});
    return r.stdout.toString().trimEnd();
  }
  async prepare(c:ContextOfStep){
    const n=c.node,swarm=this.ctx.hoshinoSwarm;
    await this.checked(c.job.root);
    if(n.spec.write.length){
      const w=swarm.wt.forSession(n.sid)??await swarm.create(c.job.root,n.spec.title,n.spec.write,c.job.plan.contracts,n.sid);
      if(w.base!==c.job.root)throw Error('工作副本已变化');
      n.point={...n.point,root:w.path,worktree:w.id};
    }
    return this.save(c);
  }
  async save(c:ContextOfStep){
    const n=c.node,p=n.point;
    const root=await this.checked(p.root);
    const commit=p.worktree&&n.spec.write.length?await this.ctx.hoshinoSwarm.checkpoint(p.worktree,c.signal):
      await this.git(n,'rev-parse','--verify','HEAD').catch(()=>null);
    const sequence=p.sequence+1;
    const snapshot=await this.ctx.hoshinoTimeline.capture({owner:'mission-'+n.sid,root,seq:sequence,turn:n.cursor});
    return {...p,commit,sequence,snapshot:snapshot.seq};
  }
  async fork(c:ContextOfStep){
    const n=c.node;if(!n.point.snapshot)throw Error('未保存有效检查点');
    const w=await this.ctx.hoshinoTimeline.rewind('mission-'+n.sid,n.point.snapshot,c.job.root,n.sid,n.point.worktree);
    const a=this.sessions.get(n.sid)?.agent;if(a)await this.ctx.workingDirectory.set(a,w.path,c.signal);
    return {...n.point,root:w.path,worktree:w.id,commit:w.baseHead??null};
  }
  async review(c:ContextOfStep){this.ctx.hoshinoQuota.escalate(c.node.sid);}
  async release(n:RecordState){
    const handle=this.sessions.get(n.sid);
    this.sessions.delete(n.sid);this.ctx.mobilePolicy.options.delete(n.sid);await handle?.dispose();
  }
  async verify(c:ContextOfStep){
    const n=c.node,latest=this.ctx.hoshinoDeliveryGate.latest(n.sid);
    const keys=n.spec.domains.flatMap(d=>[...latest.domains[d]]);
    const proof:Partial<Record<string,{ok:boolean;revision:number}>>=latest.proof;
    if(keys.some(k=>!proof[k]?.ok||proof[k]?.revision!==latest.revision))
      throw Error('验收证据缺失或已过期 '+keys.filter(k=>!proof[k]?.ok).join(','));
    const out=[];
    for(const path of n.spec.outputs){
      c.signal.throwIfAborted();
      const file=await this.ctx.studioRuntime.file(n.point.root,path),before=await stat(file);
      const sha256=await this.ctx.studioRuntime.hash(file),after=await stat(file);
      if(!after.size||before.ino!==after.ino||before.mtimeMs!==after.mtimeMs)throw Error('交付物为空或仍在写入');
      out.push({path,bytes:after.size,sha256});
    }
    return out;
  }
  async find(n:RecordState){
    const p=n.pending!,ledger=this.ctx.hoshinoUnified.ledger;
    await ledger.load();
    const row=ledger.find(p.tool,p.key,n.sid);if(!row)return;
    const r=JSON.parse(row.receipt);
    if(r.ok===true&&/^[0-9a-f]{64}$/.test(r.valueHash))return r as Result;
  }
  async commit(n:RecordState,r:Result){
    const p=n.pending!;
    const {ok,tokens,saved,ms,account,valueHash}=r;
    await this.ctx.hoshinoUnified.ledger.complete({tool:p.tool,key:p.key,sessionId:n.sid,
      receipt:JSON.stringify({ok,tokens,saved,ms,account,valueHash})});
  }
  async merge(job:Job,states:RecordState[],signal:AbortSignal){
    const ids=states.map(s=>s.point.worktree!);
    const sw=this.ctx.hoshinoSwarm;
    if(ids.some(id=>sw.wt.get(id).base!==job.root))throw Error('工作副本不属于本项目');
    if(ids.length===1&&!sw.wt.get(ids[0]).owned){
      const result=await sw.wt.merge(ids[0]);if(!result.merged)throw Error('文件发生冲突，保持主项目不变');return result;
    }
    return sw.merge(ids,job.plan.tests,signal);
  }
  async discard(job:Job,s:RecordState){
    const wt=this.ctx.hoshinoSwarm.wt,id=s.point.worktree!;
    if(wt.get(id).base!==job.root||!wt.get(id).sessions.includes(s.sid))throw Error('隔离副本不属于当前任务');
    await wt.discard(id);
  }
}
