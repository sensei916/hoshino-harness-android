import {randomUUID} from 'node:crypto';
import {setTimeout as delay} from 'node:timers/promises';
import {MissionGraph,block,passed,receiptKey,type RecordState,type Result,type Job,type Checkpoint,type Artifact} from './graph.js';
import {ladder,StallDetector,initial,fingerprint,type Strategy} from './watchdog.js';
import {digest,meets,type Invocation} from './spec.js';

export type Outcome=Partial<Pick<Result,'diff'|'tree'|'tokens'|'saved'|'account'|'metrics'|'checks'>> &
  {ok:boolean;value?:unknown;reason?:string;retry?:boolean};
export type ContextOfStep={node:RecordState;job:Job;signal:AbortSignal;strategy:Strategy};
export interface MissionEngine {
  safe(call:Invocation):boolean;
  execute(q:Invocation,c:ContextOfStep):Promise<Outcome>;
  prepare?(c:ContextOfStep):Promise<Checkpoint>;
  save?(c:ContextOfStep):Promise<Checkpoint>;
  fork?(c:ContextOfStep):Promise<Checkpoint>;
  review?(c:ContextOfStep):Promise<void>;
  verify?(c:ContextOfStep):Promise<Artifact[]>;
  find?(node:RecordState):Promise<Result|undefined>;
  commit?(node:RecordState,r:Result):Promise<void>;
  release?(s:RecordState):Promise<void>;
  merge?(job:Job,s:RecordState[],signal:AbortSignal):Promise<unknown>;
  discard?(job:Job,s:RecordState):Promise<void>;
}
const amount=(x:unknown)=>Number.isSafeInteger(x)&&Number(x)>0?Math.min(Number(x),1e9):0;
const strategy=(s:RecordState)=>ladder[Math.min(s.attempt,3)];
const tag=(s:RecordState)=>s.run+'/'+s.id;
function collect(s:RecordState,r:Result){
  s.tokens+=r.tokens;s.saved+=r.saved;s.elapsed+=r.ms;
  const key=r.account??'local';
  s.account[key]=(s.account[key]??0)+r.tokens;
}
export class Director{
  private clients=new Map<string,AbortController>();
  private tasks=new Map<string,Promise<void>>();
  private stopping=false;
  private union=new Set<string>();
  constructor(readonly graph:MissionGraph,readonly engine:MissionEngine,readonly backoff=200){}
  private put(s:RecordState,event:string){return this.graph.mutate(s,event,s.fault);}
  private fail(s:RecordState,reason:string,e?:unknown){
    block(s,reason,e?fingerprint(String(e)):undefined);
    return this.put(s,'BLOCKED');
  }
  async recover(){
    const g=this.graph;
    for(const j of g.list(undefined,true))for(let s of g.nodes(j.id)){
      if(s.phase!=='RUNNING'||this.clients.has(tag(s)))continue;
      s.recovered++;
      if(s.pending){
        const known=g.receipt(s.pending.key)??await this.engine.find?.(s).catch(()=>undefined);
        if(known?.ok){
          s.lastDigest=s.pending.key;collect(s,known);
          s=g.finish(s,known,true,'RECONCILED');
          s.needsSnapshot=true;
        }else if(s.pending.safe){
          s.elapsed+=Math.min(60000,Math.max(0,g.now()-s.pending.since));
          s.pending=undefined;
        }else{
          this.fail(s,'外部写入回执未知，已保留现场并停止重复执行',s.pending.key);continue;
        }
      }
      s.phase=j.paused?'PAUSED':'READY';this.put(s,'RESUME');
    }
  }
  async ready(){
    await this.recover();
    for(const job of this.graph.list(undefined,true))if(!job.paused)this.start(job.id);
  }
  start(id:string){
    const old=this.tasks.get(id);if(old)return old;
    if(this.stopping)return Promise.resolve();
    const job=this.graph.job(id);
    const task=this.drive(job).finally(()=>this.tasks.delete(id));
    this.tasks.set(id,task);void task.catch(()=>{});return task;
  }
  private async drive(job:Job){
    const g=this.graph;
    const live=new Set<Promise<void>>();
    try{
      while(!this.stopping&&!g.job(job.id).paused){
        const ready=g.nodes(job.id).filter(v=>v.phase==='READY');
        for(const row of ready){
          if(this.clients.size>=3)break;
          const s=g.claim(job.id,row.id);if(!s)continue;
          const task=this.runNode(job,s).finally(()=>live.delete(task));
          live.add(task);
        }
        if(live.size){await Promise.race(live);continue;}
        const pending=g.nodes(job.id).filter(v=>v.phase==='READY');
        if(!pending.length)break;
        if(pending.length<ready.length)continue;
        if(this.clients.size||pending.some(v=>v.notBefore&&v.notBefore>g.now())){
          await delay(Math.min(250,Math.max(10,this.backoff)));continue;
        }
        break;
      }
    }finally{await Promise.allSettled(live);}
  }
  private async runNode(job:Job,s:RecordState){
    const g=this.graph,engine=this.engine,controller=new AbortController(),id=tag(s);
    this.clients.set(id,controller);
    const remaining=s.spec.maxMs-s.elapsed;
    const timeout=AbortSignal.timeout(Math.max(1,remaining));
    const signal=AbortSignal.any([controller.signal,timeout]);
    const context=():ContextOfStep=>({node:s,job,signal,strategy:strategy(s)});
    const timed=()=>timeout.aborted||s.elapsed>=s.spec.maxMs;
    try{
      if(timed()){this.fail(s,'时间预算已用尽');return;}
      if(!s.prepared){
        if(engine.prepare)s.point=await engine.prepare(context());
        s.prepared=true;s=this.put(s,'PREPARED');
      }
      if(s.needsSnapshot&&engine.save){
        s.point=await engine.save(context());s.needsSnapshot=false;s=this.put(s,'RECOVER_SNAPSHOT');
      }
      while(true){
        if(s.tokens>s.spec.maxTokens||timed()){this.fail(s,'时间或用量预算已用尽');return;}
        if(signal.aborted||g.job(job.id).paused){s.phase=this.stopping?'READY':'PAUSED';this.put(s,'PAUSE');return;}
        const step=s.spec.steps[s.cursor];
        if(!step){
          if(!engine.verify&&(s.spec.domains.length||s.spec.outputs.length))throw Error('没有配置验收器');
          const outputs=await engine.verify?.(context())??[];
          if(!s.spec.outputs.every(p=>outputs.some(a=>a.path===p&&a.bytes>0&&/^[0-9a-f]{64}$/.test(a.sha256))))
            throw Error('交付文件缺失');
          signal.throwIfAborted();s.point.outputs=outputs;s.phase='PASSED';s.fault=undefined;this.put(s,'VERIFIED');return;
        }
        if(s.tokens===s.spec.maxTokens){this.fail(s,'用量预算已用尽');return;}
        const level=strategy(s);
        if(s.recoveryDue){
          try{
            if(level==='fork'){
              if(!engine.fork)throw Error('无快照');
              const point=await engine.fork(context());
              s.previous=s.point;s.point=point;
            }
            if(level==='review'){
              if(!engine.review)throw Error('无升级通道');
              await engine.review(context());
            }
          }catch(err){
            if(level==='review'){this.fail(s,'自动恢复策略已耗尽',err);return;}
            s.attempt++;s=this.put(s,'STRATEGY_UNAVAILABLE');continue;
          }
          s.strategyUsed=level;s.recoveryDue=false;s=this.put(s,'STRATEGY');
        }
        const call=s.attempt&&step.alternate?step.alternate:step;
        const key=receiptKey(s,call.tool,call.args),safe=engine.safe(call);
        const since=g.now();
        s=g.begin(s,{key,step:s.cursor,tool:call.tool,safe,since,ticket:randomUUID()});
        let reply:Outcome;
        try{reply=await engine.execute(call,context());}
        catch(e){
          if(!safe){this.fail(s,'操作结果未知，保留操作编号等待核对',e);return;}
          reply={ok:false,reason:String(e),retry:true};
        }
        const ok=reply.ok&&meets(step,reply.value);
        const fault=ok?undefined:(reply.reason??(reply.ok?'验收条件未满足':'操作失败'));
        const ms=Math.max(0,g.now()-since);
        const result:Result={ok,tokens:amount(reply.tokens),saved:amount(reply.saved),ms,tree:reply.tree,diff:reply.diff,
          account:reply.account?'A-'+digest(reply.account).slice(0,10):undefined,checks:reply.checks,metrics:reply.metrics,
          milestone:ok?step.milestone:undefined,fault:fault?fingerprint(fault):undefined,
          valueHash:digest(JSON.stringify(reply.value??null))};
        collect(s,result);
        const detector=new StallDetector(s.watch);
        const axes=detector.sample({...result,expected:step.expected,failure:fault});
        s.watch=detector.state;
        if(ok){
          s.lastDigest=key;s.fault=undefined;s.needsSnapshot=true;
          g.record(s,result);
          if(engine.commit)await engine.commit(s,result);
          s=g.finish(s,result,true,'COMMIT');
          if(engine.save){s.point=await engine.save(context());}
          s.needsSnapshot=false;s=this.put(s,'CHECKPOINT');
        }else{
          s.fault=reply.ok?'步骤验收未通过':'工具执行未通过';s.diagnostic=result.fault;
          if(!safe&&(!reply.retry||reply.ok)){this.fail(s,'操作未确认可重试，已保留回执指纹',fault);return;}
          s=g.finish(s,result,false,'FAILED');
        }
        if((axes.length&&s.cursor<s.spec.steps.length)||(!ok&&s.receipts.filter(r=>!r.ok).length>=(s.attempt+1)*4)){
          if(s.attempt>=ladder.length-1){this.fail(s,'自动恢复策略已耗尽',fault??axes.join());return;}
          s.attempt++;s.watch=initial();s.recoveryDue=true;
          s=g.mutate(s,'STALL',axes.join(' ')||'RETRY_LIMIT');
        }
        if(!ok&&this.backoff)await delay(Math.min(4000,this.backoff*(1+s.attempt)),undefined,{signal}).catch(()=>{});
      }
    }catch(e){
      const current=g.one(s.run,s.id);
      if(current.phase==='RUNNING'){
        if(signal.aborted&&!timeout.aborted&&!current.pending){
          current.phase=this.stopping?'READY':'PAUSED';this.put(current,'STOP');
        }else this.fail(current,timed()?'时间预算已用尽':current.pending?'回执入账中断':'准备、快照或交付验收失败',e);
      }
    }finally{
      await engine.release?.(s).catch(()=>{});this.clients.delete(id);
    }
  }
  stop(owner?:string){
    for(const j of this.graph.list(owner,true)){
      this.graph.pause(j.id,true);
      for(const s of this.graph.nodes(j.id))this.clients.get(tag(s))?.abort();
    }
  }
  async close(){
    this.stopping=true;
    for(const c of this.clients.values())c.abort();
    await Promise.allSettled([...this.tasks.values()]);this.graph.close();
  }
  async action(owner:string,id:string,op:string,node?:string,signal=new AbortController().signal){
    const g=this.graph,j=g.job(id,owner);
    if(op==='brief')return {...g.brief(id,owner),history:g.history(id)};
    if(op==='pause'||op==='resume'){
      g.pause(id,op==='pause');if(op==='resume')this.start(id);
      return g.brief(id,owner);
    }
    if(this.union.has(id))throw Error('本批任务正在合并或回滚');
    this.union.add(id);
    try{
      const all=g.nodes(id);
      if(all.some(n=>n.phase==='RUNNING'||n.phase==='READY'))throw Error('请先等正在执行的节点结束');
      if(op==='merge'){
        const writers=all.filter(n=>n.point.worktree&&n.phase==='PASSED');
        if(!writers.length||!this.engine.merge)throw Error('没有可合并的验收副本');
        const receipt=await this.engine.merge(j,writers,signal);
        for(const s of writers){s.phase='MERGED';s.point.root=j.root;this.put(s,'MERGED');}
        return receipt;
      }
      if(op==='rollback'){
        const s=g.one(id,node??'');
        if(!s.point.worktree||s.phase==='MERGED'||s.pending||!this.engine.discard||
          all.some(n=>n.spec.after.includes(s.id)&&passed(n)))throw Error('仅能回滚已确定、未合并且没有已通过依赖的隔离工作副本');
        await this.engine.discard(j,s);s.phase='ROLLED_BACK';s.point.outputs=[];this.put(s,'ROLLBACK');
        return g.brief(id,owner);
      }
      throw Error('未知任务动作');
    }finally{this.union.delete(id);}
  }
}
