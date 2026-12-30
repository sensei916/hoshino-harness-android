import {randomUUID} from 'node:crypto';
import {mkdtemp,rm,copyFile,stat} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/timeline.js';
import type {} from '../hoshino-hive-mesh/index.js';
import type {} from '../hoshino-codex-native/index.js';
import type {Dependencies,Recipe} from './types.js';
import {targetOf,refine,sameVision,type Vision} from './refiner.js';
import {resolveRecipe,visual,plans} from './planner.js';
import type {Gallery} from './gallery.js';
import {readEvidence,store} from './io.js';

type Entry={goal:string;styles:string[];owned:string[];tests:string[];core?:'dsh'|'codex';merge?:boolean;target?:Recipe};
type Run={id:string;goal:string;vision?:Vision;thumbs:Map<string,Buffer>};
export function tournamentRequest(q:Entry,model:string,core:'dsh'|'codex',token:string){
  if(!q||typeof q.goal!=='string'||!q.goal.trim()||q.goal.length>6000||!model)throw Error('需要具体目标和同一已选模型');
  if(!Array.isArray(q.styles)||q.styles.length<2||q.styles.length>3||q.styles.some(s=>typeof s!=='string'||!s.trim()||s.length>800)||
     new Set(q.styles.map(s=>s.trim().toLowerCase())).size!==q.styles.length)throw Error('请给出 2–3 种不同的实现思路');
  if(!Array.isArray(q.owned)||!q.owned.length||!Array.isArray(q.tests)||!q.tests.length)throw Error('需要指定写入范围和已提交的独立测试文件');
  if(q.target&&(!q.owned.some(f=>q.target!.path===f||q.target!.path.startsWith(f+'/'))||
    !visual(resolveRecipe(q.target).kind)))throw Error('待比较文件必须在候选写入范围内');
  const lanes=q.styles.map(style=>({model,core,owned:[...q.owned],goal:q.goal+'\n本候选采用以下思路：'+style+
    '\n只改指定文件，不改验收脚本。完工由外层在独立副本做两次测试和视觉检查。'}));
  return {lanes,tests:q.tests,merge:q.merge!==false,sameModel:true,
    ...(q.target?{visual:{...resolveRecipe(q.target,plans(q.goal)),contest:token}}:{})};
}

export class CraftTournament{
  private jobs=new Map<string,Run>();
  constructor(private ctx:Context,private dep:Dependencies,private gallery?:Gallery){}
  async conduct(agent:any,root:string,q:Entry,signal:AbortSignal,turn:number){
    const current=targetOf(agent),ctx=this.ctx,sid=String(agent.id);
    if(!current)throw Error('请先为当前会话选择模型');
    if(ctx.hoshinoSwarm.wt.forSession(sid))throw Error('隔离副本不嵌套竞赛');
    if([...this.jobs.values()].some(x=>x.id===sid))throw Error('当前会话已有候选在运行');
    const core=q.core??(ctx.get('hoshinoCodex')?.status(sid).last?.core==='codex'?'codex':'dsh');
    const key=randomUUID(),request=tournamentRequest(q,current.model,core,key);
    const job:Run={id:sid,goal:q.goal,thumbs:new Map()};
    this.jobs.set(key,job);
    try{
      const checkpoint=await ctx.hoshinoTimeline.capture({owner:sid,root,seq:Math.max(0,Number(agent.session.seq)-1),turn,
        codex:ctx.get('hoshinoCodex')?.checkpoint(sid)});
      if(q.target)job.vision=await sameVision(ctx,agent,signal);
      if(JSON.stringify(current)!==JSON.stringify(targetOf(agent)))throw Error('所选模型已变化');
      const r=await ctx.hoshinoHive.run(sid,root,request,true,signal,current);
      const previews=[];
      for(const worker of r.workers){
        const buf=job.thumbs.get(worker.id);
        if(buf)previews.push({id:worker.id,champion:r.selection.includes(worker.id),
          ...await store(this.dep.rt,root,'hoshino-isolated/inspections/'+key+'/candidate-'+(worker.i+1)+'.jpg',buf)});
      }
      if(q.target&&previews.length>1&&this.gallery){
        const right=previews.find(p=>p.champion)??previews.at(-1)!;
        for(const [i,left] of previews.entries())if(left!==right){
          await this.gallery.save(sid,root,{label:q.target.path,kind:'contest',state:r.ok?'SELECTED':'NEEDS_FIX',
            left:{...left,name:'候选 '+(i+1)},right:{...right,name:right.champion?'入选方案':'候选 '+previews.length}}).catch(()=>{});
        }
      }
      return {...r,previews,checkpoint,configured:current,visualReview:q.target?job.vision?'SAME_MODEL':'DETERMINISTIC_ONLY':'NOT_APPLICABLE'};
    }finally{this.jobs.delete(key);}
  }
  // Writers and contract suites run independently. A phone shares one compositor and one mesh/video budget.
  private tail:Promise<void>=Promise.resolve();
  score(sid:string,root:string,target:Record<string,unknown>,signal:AbortSignal){
    const run=this.tail.then(()=>{signal.throwIfAborted();return this.inspect(sid,root,target,signal);});
    this.tail=run.then(()=>{},()=>{});
    return run;
  }
  private async inspect(sid:string,root:string,target:Record<string,unknown>,signal:AbortSignal){
    const wt=this.ctx.hoshinoSwarm.wt.forSession(sid);
    if(!wt||wt.path!==root||wt.merged||wt.frozen)throw Error('候选工作区不可用');
    const job=typeof target.contest==='string'?this.jobs.get(target.contest):undefined;
    const t=resolveRecipe(target as Recipe);
    if(!visual(t.kind))throw Error('必须指定可见交付件');
    const temp=await mkdtemp(join(tmpdir(),'craft-qa-'));
    try{
      const {rt}=this.dep;
      const f=await rt.file(root,t.path);
      if((await stat(f)).size>512*1024*1024)throw Error('候选文件超过本机检查预算');
      const sha=await rt.hash(f),copy=t.kind==='model'||t.kind==='video';
      if(copy)await copyFile(f,await rt.file(temp,t.path,'output'));
      const r=await refine(this.dep,{root:copy?temp:root,artRoot:temp,out:'output',sid,signal},t,job?.vision,job?.goal??'',0);
      if(r.result.sha256!==sha||await rt.hash(f)!==sha)throw Error('候选已变化');
      if(r.result.sheet&&job)job.thumbs.set(wt.id,await readEvidence(rt,temp,r.result.sheet));
      const ok=r.result.pass&&(!job?.vision||r.state==='CLEAN');
      const rating=r.critic?.rating;
      const score=rating===undefined?r.result.score:Number((r.result.score*.6+rating*.4).toFixed(2));
      return {ok,score,hash:sha,issues:r.result.issues.length+(r.critic?.issues.length??0),
        geometry:r.result.score,rating,vision:r.state,plate:r.result.sheet?.sha256};
    }finally{await rm(temp,{force:true,recursive:true});}
  }
}
