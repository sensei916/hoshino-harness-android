import {randomUUID,createHash} from 'node:crypto';
import type {WorktreeSwarm} from '../hoshino-unified/swarm.js';
import type {CandidateScore} from '../hoshino-delivery-gate/candidates.js';
type Core='codex'|'dsh';
type Route={provider:string;model:string;reasoningEffort?:string};
type Lane={goal:string;owned:string[];core:Core;model?:string;peer?:string};
export type Assignment=Lane&{owner:string;sid:string;root:string;base:string;contracts:string[];operation:string;pinned?:Route};
type Request={lanes:Lane[];tests:string[];contracts?:string[];visual?:Record<string,unknown>;merge?:boolean;sameModel?:boolean};
type Audit={ok:boolean;score:number;hash?:string;issues?:number};
export interface Runners{
  run:(q:Assignment,signal:AbortSignal)=>Promise<{tokens?:number;received?:number;model?:string;core?:Core}>;
  judge:(sid:string,root:string,tests:string[],signal:AbortSignal)=>Promise<CandidateScore>;
  audit?:(sid:string,root:string,target:Record<string,unknown>,signal:AbortSignal)=>Promise<Audit>;
}
const reason=(e:unknown)=>createHash('sha256').update(String(e)).digest('hex').slice(0,14);
const overlaps=(a:string,b:string)=>a===b||a.startsWith(b+'/')||b.startsWith(a+'/');
function validate(q:Request,race:boolean){
  if(!Array.isArray(q?.lanes)||q.lanes.length<2||q.lanes.length>3||!Array.isArray(q.tests)||!q.tests.length||
    q.tests.length>24||!q.tests.every(f=>typeof f==='string'&&/\.[mc]?js$/.test(f)))throw Error('需要 2–3 个分支和可复查的验收用例');
  if(q.contracts!==undefined&&(!Array.isArray(q.contracts)||q.contracts.length>24))throw Error('共享契约无效');
  const contracts=[...new Set([...(q.contracts??[]),...q.tests])];
  const claimed:string[]=[];
  for(const lane of q.lanes){
    if(!['dsh','codex'].includes(lane?.core)||!Array.isArray(lane.owned)||!lane.owned.length||lane.owned.length>24||
       lane.owned.some(s=>typeof s!=='string'||!s||s.length>480)||typeof lane.goal!=='string'||!lane.goal.trim()||
       lane.goal.length>9000||lane.model!==undefined&&!/^[\w][\w@.:/-]{0,110}$/.test(lane.model))throw Error('分支输入无效');
    if(lane.owned.some(p=>contracts.some(k=>p===k||p.startsWith(k+'/'))))throw Error('不能声明对共享契约的写入权');
    if(!race&&claimed.some(p=>lane.owned.some(k=>overlaps(p,k))))throw Error('不同写者目录不可相交');
    claimed.push(...lane.owned);
  }
  if(race){
    if(new Set(q.lanes.map(l=>JSON.stringify([...l.owned].sort()))).size>1)throw Error('竞赛分支需要相同写入范围');
    if(q.sameModel!==false&&new Set(q.lanes.map(l=>l.model??'')).size!==1)throw Error('同模型竞赛不允许切换模型');
    if(q.sameModel!==false&&q.lanes.some(l=>l.peer&&!l.model))throw Error('远端同模型竞赛需要显式指定模型');
  }
  return contracts;
}
export class Coordinator{
  readonly actors=new Map<string,AbortController>();
  constructor(readonly swarm:WorktreeSwarm,private runners:Runners){}
  stop(owner?:string){for(const [k,op] of this.actors)if(!owner||k.startsWith(owner+'/'))op.abort();}
  async run(owner:string,root:string,q:Request,race:boolean,outer:AbortSignal,pinned?:Route){
    if(this.swarm.wt.forSession(owner))throw Error('不允许从隔离副本嵌套派发');
    if(pinned&&q.lanes.some(l=>l.model!==pinned.model||l.peer))throw Error('固定路线只允许同一模型的本机副本');
    const contracts=validate(q,race),run=randomUUID(),key=owner+'/'+run;
    const op=new AbortController();this.actors.set(key,op);
    const signal=AbortSignal.any([op.signal,outer,AbortSignal.timeout(3600000)]);
    const rows:Array<{id:string;assignment:Assignment}>=[];
    let keep=false;
    try{
      for(const [i,l] of q.lanes.entries()){
        signal.throwIfAborted();
        const sid=randomUUID(),w=await this.swarm.create(root,(race?'竞赛':'分工')+' '+(i+1),l.owned,contracts,sid,race?run:undefined);
        rows.push({id:w.id,assignment:{...l,pinned,owned:w.owned!,sid,root:w.path,owner,base:w.baseHead!,contracts,operation:run+'-'+i}});
        if(rows[0].assignment.base!==w.baseHead)throw Error('主项目在派发时变化');
      }
      if(q.visual&&!this.runners.audit)throw Error('缺少视觉验收器');
      const workers=await Promise.all(rows.map(async({id,assignment:a},i)=>{
        const start=performance.now();let phase='execute';
        let gate:CandidateScore|undefined,visual:Audit|undefined;
        const summary={id,i,core:a.core,model:a.model,peer:a.peer};
        try{
          const r=await this.runners.run(a,signal);signal.throwIfAborted();
          phase='checkpoint';const tip=await this.swarm.checkpoint(id,signal);
          if(tip===a.base)throw Error('没有提交改动');
          phase='diff';const diff=await this.swarm.wt.diff(id);if(diff.conflicts.length)throw Error('写入冲突');
          if(race){
            phase='test';gate=await this.runners.judge(a.sid,a.root,q.tests,signal);
            if(!gate.ok||!gate.repeatable||gate.tip!==tip)throw Error('候选未通过验收');
            if(q.visual){
              phase='inspect';visual=await this.runners.audit!(a.sid,a.root,q.visual,signal);
              phase='visual-check';if(!visual.ok||!Number.isFinite(visual.score)||visual.score<0||visual.score>100)throw Error('视觉约束未通过');
              phase='recheck';if(await this.swarm.checkpoint(id,signal)!==tip)throw Error('视觉巡检改动了已验收的副本');
            }
          }
          phase='selection';const model=r.model??a.model;
          if(a.model&&model!==a.model||r.core&&a.core!==r.core)throw Error('执行参数未满足');
          return {...summary,model,ok:true as const,tip,seconds:(performance.now()-start)/1000,gate,visual,
            tokens:r.tokens,received:r.received,files:diff.changed.length};
        }catch(e:any){const stage=typeof e?.phase==='string'&&/^[a-z-]{2,18}$/.test(e.phase)?e.phase:phase;
          return {...summary,ok:false as const,stage,gate,visual,diagnostic:reason(e)};}
      }));
      signal.throwIfAborted();
      const valid=workers.filter(row=>row.ok);
      if(race&&q.sameModel!==false&&new Set(valid.map(row=>row.model)).size>1)throw Error('实际模型不匹配，未自动选优');
      valid.sort((a,b)=>(b.visual?.score??0)-(a.visual?.score??0)||(b.gate?.pass??0)-(a.gate?.pass??0)||
        (a.tokens??Infinity)-(b.tokens??Infinity)||a.files-b.files||a.i-b.i);
      const ids=race?valid.slice(0,1).map(v=>v.id):valid.length===workers.length?rows.map(r=>r.id):[];
      const summary={run,mode:race?'think':'split',base:rows[0].assignment.base,workers,selection:ids};
      for(const row of rows)if(!ids.includes(row.id))this.swarm.wt.get(row.id).frozen=true;
      await this.swarm.wt.checkpoint();
      if(!ids.length)return {...summary,ok:false,merged:false,reason:'没有符合接口与验收要求的完整方案'};
      keep=true;
      if(q.merge===false)return {...summary,ok:true,merged:false};
      try{
        const result=await this.swarm.merge(ids,q.tests,signal);
        return {...summary,ok:true,...result};
      }catch(e){
        return {...summary,ok:false,merged:false,diagnostic:reason(e),reason:'交集验收或快进条件未通过，项目保持原状'};
      }
    }finally{
      this.actors.delete(key);
      if(!keep){
        for(const row of rows){const w=this.swarm.wt.get(row.id);if(!w.merged)w.frozen=true;}
        await this.swarm.wt.checkpoint();
      }
    }
  }
}
