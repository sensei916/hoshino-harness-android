import {randomUUID} from 'node:crypto';
import {join,relative,resolve} from 'node:path';
import {stat} from 'node:fs/promises';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-browser-cdp/index.js';
import type {} from '../hoshino-studio-3d/index.js';
import type {} from '../hoshino-studio-media/index.js';
import type {} from '../hoshino-hive-mesh/index.js';
import type {} from '../hoshino-unified/index.js';
import type {} from '../hoshino-delivery-gate/index.js';
import {resolveRecipe,kindFor,guidance,plans,visual} from './planner.js';
import {audit,compactReport} from './render.js';
import {refine,sameVision} from './refiner.js';
import {Gallery} from './gallery.js';
import {CraftTournament} from './tournament.js';
import type {Dependencies,Audit,Recipe,Plan} from './types.js';
type Row={turn:number;root:string;result:Audit;state:string;draft?:string;target?:string;fixes:number};
const caller=(m:any)=>m?.role==='user'&&(!m.source||m.source.kind==='user');
export function projectBlueprint(messages:any[],native=false){
  const i=messages.findLastIndex(caller);
  if(i<0)return messages;
  const content=messages[i].content;
  const text=typeof content==='string'?content:Array.isArray(content)?
    content.filter(b=>b&&['text','input_text'].includes(b.type)).map(b=>String(b.text)).join('\n'):'';
  if(text.includes('【交付预检】'))return messages;
  const note=guidance(text);
  if(!note)return messages;
  const out=messages.slice();
  out[i]={...messages[i],content:typeof content==='string'?note+'\n'+content:[{type:native?'input_text':'text',text:note+'\n'},...content]};
  return out;
}
export function turnInput(agent:any){
  const tasks:string[]=[];
  for(let i=agent.session.seq-1;i>=0&&agent.session.seq-i<=8192;i--){
    const ev=agent.session.eventAt(i);
    if(ev?.type==='turn/start')return {turn:Number(ev.data.turn),human:tasks.reverse().join('\n')};
    if(ev?.type==='user/message'&&ev.data?.source?.kind==='user')
      tasks.push(ev.data.content?.filter((x:any)=>x.type==='text').map((x:any)=>x.text).join('\n').slice(0,6000));
  }
  return {turn:0,human:tasks.reverse().join('\n')};
}
const accepted=(row:Row)=>row.result.pass&&['RENDERED','CLEAN','VISION_MODEL_REQUIRED'].includes(row.state);
export const summary=(r:Row)=>({...compactReport(r.result),geometryPass:r.result.pass,pass:accepted(r),state:r.state,draft:r.draft,fixes:r.fixes,model:r.target,turn:r.turn});

export class CraftService{
  readonly dep:Dependencies;
  readonly tournament:CraftTournament;
  readonly gallery:Gallery;
  private tasks=new Map<string,Map<string,Row>>();
  private rounds=new Map<string,{turn:number;count:number}>();
  private queue=new Set<string>();
  constructor(private ctx:Context){
    this.dep={rt:ctx.studioRuntime,browser:ctx.hoshinoBrowser,mesh:ctx.hoshinoMeshCheck,media:ctx.hoshinoFrameCheck,
      ledger:sid=>ctx.hoshinoDeliveryGate.latest(sid)};
    this.gallery=new Gallery(this.dep.rt,join(ctx.androidBridge.bootstrap.home,'state','craft'));
    this.tournament=new CraftTournament(ctx,this.dep,this.gallery);
  }
  get enabled(){return this.ctx.hoshinoUnified.switches.get('craftLoop');}
  project(sid:string,messages:any[],native=false){
    if(!this.enabled||this.ctx.hoshinoSwarm.wt.forSession(sid)?.owned)return messages;
    const a=this.ctx.agents.get(sid as any);
    if(!a||!this.ctx.tools.getAll(a).some(t=>t.name==='craft_audit'))return messages;
    return projectBlueprint(messages,native);
  }
  score(sid:string,root:string,target:Record<string,unknown>,signal:AbortSignal){return this.tournament.score(sid,root,target,signal);}
  forget(sid:string){this.tasks.delete(sid);this.rounds.delete(sid);}
  status(sid:string){
    return [...(this.tasks.get(sid)?.values()??[])].slice(-10).map(summary);
  }
  private put(sid:string,key:string,row:Row){
    const rows=this.tasks.get(sid)??new Map<string,Row>();
    rows.delete(key);rows.set(key,row);
    if(rows.size>24)rows.delete(rows.keys().next().value!);
    this.tasks.set(sid,rows);
  }
  async run(agent:any,root:string,signal:AbortSignal,args:Recipe&{limit?:number},polish:boolean){
    const sid=String(agent.id),{turn,human}=turnInput(agent);
    if(this.queue.has(sid))throw Error('当前会话已有作品在检查');
    if(this.ctx.hoshinoSwarm.wt.forSession(sid)?.owned)throw Error('隔离候选由外层只读检查');
    const target=resolveRecipe(args,plans(human));
    const key=resolve(root,target.path);
    this.queue.add(sid);
    try{
      const observer=(name:string,fields:Record<string,unknown>)=>this.ctx.hoshinoDeliveryGate.observeStudio(agent,root,name,fields);
      const task={root,sid,signal,out:'hoshino-isolated/inspections/'+randomUUID()};
      const prior=this.tasks.get(sid)?.get(key);
      if(!polish){
        const result=await audit(this.dep,task,target,observer);
        const invalidated=prior&&prior.turn===turn&&!accepted(prior)&&prior.result.pass&&prior.result.sha256===result.sha256;
        const row={turn,root,result,state:invalidated?prior.state:result.pass?'RENDERED':'NEEDS_FIX',fixes:0};
        this.put(sid,key,row);
        if(result.sheet)await this.gallery.save(sid,root,{label:target.path,kind:'single',state:row.state,
          right:{...result.sheet,name:'实测渲染'}}).catch(()=>{});
        return summary(row);
      }
      const previous=this.rounds.get(sid),budget=previous?.turn===turn?previous:{turn,count:0};
      this.rounds.set(sid,budget);
      if(!visual(target.kind))throw Error('只支持可视作品。代码请用 ast_edit 后重新运行测试');
      const vision=await sameVision(this.ctx,agent,signal);
      const limit=Math.min(args.limit??3,3-budget.count);
      if(vision){
        const apply=vision.apply;
        vision.apply=async(...values)=>{
          if(++budget.count>3)throw Error('本轮已执行三次局部修复');
          await apply(...values);
        };
      }
      const r=await refine(this.dep,task,target,vision,human,limit,observer);
      const state=r.state==='VISION_MODEL_REQUIRED'&&prior?.turn===turn&&!accepted(prior)&&prior.result.sha256===r.result.sha256?
        prior.state:r.state;
      const row={turn,root,result:r.result,state,draft:r.draft.sheet?.path,target:r.target?.model,
        fixes:r.rounds.filter(x=>x.patch).length};
      this.put(sid,key,row);
      if(r.result.sheet){
        const before=r.draft.sheet;
        const pair=before&&before.sha256!==r.result.sheet.sha256;
        await this.gallery.save(sid,root,{label:target.path,kind:pair?'repair':'single',state:r.state,
          left:pair?{...before,name:'初稿'}:undefined,right:{...r.result.sheet,name:pair?'修订稿':'实测渲染'}}).catch(()=>{});
      }
      return {...summary(row),rounds:r.rounds,critique:r.critic&&{rating:r.critic.rating,issues:r.critic.issues}};
    }finally{this.queue.delete(sid);}
  }
  async fresh(row:Row,root:string){
    const {rt}=this.dep,r=row.result;
    if(row.root!==root||!r.report||!r.sheet||!r.pass)return false;
    try{
      if(await rt.hash(await rt.file(root,r.path))!==r.sha256)return false;
      const files=[r.sheet,r.report,...(r.views??[]).flatMap(v=>[...v.frames,...(v.after?[v.after]:[])])];
      for(const f of files){
        const path=await rt.file(root,f.path);
        if((await stat(path)).size!==f.bytes||await rt.hash(path)!==f.sha256)return false;
      }
      return true;
    }catch{return false;}
  }
  async missing(agent:any,human:string,files:string[],turn:number,signal:AbortSignal){
    const sid=String(agent.id);
    if(!this.enabled||this.ctx.hoshinoSwarm.wt.forSession(sid)?.cohort||
      !this.ctx.tools.getAll(agent).some(t=>t.name==='craft_audit'))return [];
    const ps=plans(human).filter(p=>visual(p.kind));
    const requested=files.filter(f=>{const k=kindFor(f);return k&&visual(k)&&!f.includes('hoshino-isolated/');});
    const rows=[...(this.tasks.get(sid)?.values()??[])].filter(r=>r.turn===turn&&visual(r.result.kind));
    if(!ps.length&&!requested.length&&!rows.length)return [];
    const root=await this.dep.rt.root({agent,signal});
    const paths=new Set(requested.map(f=>resolve(root,f)));
    const needs=(p:Plan)=>!rows.some(r=>r.result.kind===p.kind||(p.kind==='vector'&&r.result.kind==='web'));
    const issues:string[]=[];
    for(const p of ps.filter(needs))if(!requested.some(f=>kindFor(f)===p.kind||p.kind==='vector'&&kindFor(f)==='web'))
      issues.push('craft_audit · '+p.kind+' 尚未取得本轮的渲染证据');
    for(const r of rows)paths.add(resolve(root,r.result.path));
    for(const path of paths){
      signal.throwIfAborted();
      const row=this.tasks.get(sid)?.get(path);
      const file=relative(root,path).slice(0,180);
      if(!row||row.turn!==turn||!accepted(row))
        issues.push('craft_audit '+file+' · '+(row?.result.issues[0]?.code??row?.state??'需要渲染实际文件'));
      else if(!await this.fresh(row,root))issues.push('craft_audit '+file+' · 文件或检查图片已变更，请重新验证');
    }
    return issues.slice(0,20);
  }
}
