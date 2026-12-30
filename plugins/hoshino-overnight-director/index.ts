import {join,relative} from 'node:path';
import {existsSync} from 'node:fs';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/index.js';
import type {} from '../hoshino-unified/studio.js';
import type {} from '../hoshino-unified/timeline.js';
import type {} from '../hoshino-delivery-gate/index.js';
import {Director} from './director.js';
import {MissionGraph} from './graph.js';
import {DshEngine,accessFor} from './adapter.js';
import {planOf} from './spec.js';

export const name='hoshino-overnight-director';
export const inject=['androidBridge','tools','mobilePolicy','mobileM2','studioRuntime','hoshinoUnified','agents',
  'hoshinoSwarm','hoshinoTimeline','hoshinoQuota','hoshinoDeliveryGate','workingDirectory'];
declare module '@deepseek-ai/cordis'{
  interface Context{hoshinoMissions:MissionService}
}
class MissionService{
  private active?:Director;
  private runtime:DshEngine;
  private home:string;
  constructor(private ctx:Context){
    const b=ctx.androidBridge.bootstrap;
    this.home=join(b.selfHome??join(b.home,'hoshino'),'state','overnight');
    this.runtime=new DshEngine(ctx);
  }
  private director(){return this.active??=new Director(new MissionGraph(this.home),this.runtime);}
  async boot(){
    if(!this.ctx.androidBridge.bootstrap.safeMode&&existsSync(join(this.home,'missions.db')))await this.director().ready();
  }
  async shutdown(){await this.active?.close();}
  stop(sid?:string){this.active?.stop(sid);}
  launch(sid:string,root:string,plan:unknown,opId?:string){
    const d=this.director();
    const job=d.graph.create(sid,root,plan,accessFor(this.ctx,sid),opId);
    const task=d.start(job.id);
    this.ctx.fiber.task(()=>task.catch(()=>this.ctx.logger.warn('后台任务中断，请查本机验收记录')));
    return d.graph.brief(job.id,sid);
  }
  async control(sid:string,q:Record<string,unknown>,signal?:AbortSignal){
    if(!sid)throw Error('请先打开一个会话');
    const d=this.director(),id=String(q.id??''),act=String(q.action??'list');
    if(act==='list'){
      const jobs=d.graph.list(sid);
      return {items:jobs.map(job=>{
        const {nodes,...row}=d.graph.brief(job.id,sid);
        return {...row,count:nodes.length};
      })};
    }
    if(act==='artifact'){
      d.graph.job(id,sid);
      const node=d.graph.one(id,String(q.node)),file=String(q.path);
      const record=node.point.outputs?.find(r=>r.path===file);
      if(!record||!['PASSED','MERGED'].includes(node.phase))throw Error('没有已验收的交付物');
      const rt=this.ctx.studioRuntime,p=await rt.file(node.point.root,file);
      if(await rt.hash(p)!==record.sha256)throw Error('文件已改变，请重新验收');
      const rel=relative(this.ctx.androidBridge.bootstrap.workspace,p);
      if(!rel||rel.startsWith('../')||rel==='..')throw Error('文件不在当前工作区');
      return {path:rel,sha256:record.sha256,bytes:record.bytes};
    }
    return d.action(sid,id,act,q.node?String(q.node):undefined,signal);
  }
  async beforeDelete(sid:string){
    if(!this.active&&!existsSync(join(this.home,'missions.db')))return;
    const d=this.director(),jobs=d.graph.list(sid,true);
    d.stop(sid);
    await Promise.allSettled(jobs.map(j=>d.start(j.id)));
  }
  async forget(sid:string){
    if(!this.active&&!existsSync(join(this.home,'missions.db')))return;
    const d=this.director();
    for(const j of d.graph.list(sid)){
      if(d.graph.nodes(j.id).some(s=>s.phase==='RUNNING'))throw Error('任务尚未停止或回执待核对');
      for(const s of d.graph.nodes(j.id))await this.ctx.hoshinoTimeline.forget('mission-'+s.sid);
      d.graph.forget(j.id,sid,true);
    }
  }
}
export function apply(ctx:Context){
  const rt=ctx.studioRuntime,service=new MissionService(ctx);
  ctx.provide('hoshinoMissions',service);
  ctx.effect(()=>ctx.hoshinoUnified.component('overnight-director','agents','可恢复任务图、执行预算和次日验收',
    ['plugins/hoshino-overnight-director/index.ts','plugins/hoshino-overnight-director/director.ts']));
  ctx.effect(()=>rt.onStop(sid=>service.stop(sid)));
  ctx.effect(()=>()=>service.shutdown());
  const text={type:'string'},id={...text,required:true};
  rt.register(ctx,{name:'mission_plan',readOnly:true,description:'拆解多步目标或校验任务图。仅预览，不运行。可传逐行目标或 plan。',
    parameters:{goal:text,plan:{type:'json'}},run:async a=>planOf(a.plan??a.goal)});
  rt.register(ctx,{name:'mission_start',description:'用户要求持续运行时，启动可恢复任务。传 goal 或 plan {title,nodes:[{id,steps:[{tool,args,expect?,alternate?,expected?,milestone?}],after?,domains?,write?,outputs?,display?,maxMs?,maxTokens?}],tests?,parallel?}。仅引用已配置的账户。工具 agent 的 args.prompt 是子目标。',
    parameters:{goal:text,plan:{type:'json'},operation_id:text},
    run:async(a,e,root)=>service.launch(e.agent.id,root,a.plan??a.goal,a.operation_id)});
  rt.register(ctx,{name:'mission_brief',readOnly:true,description:'不传 id 列出本会话任务，传 id 查看真实回执、检查点、用量和交付物摘要。',
    parameters:{id:text},run:(a,e)=>service.control(e.agent.id,{id:a.id,action:a.id?'brief':'list'},e.signal)});
  rt.register(ctx,{name:'mission_control',description:'暂停后在当前原子步骤结束时停下，继续、仅合并通过实测的隔离副本，或回滚一个未合并副本。',
    parameters:{id,action:{...id,enum:['pause','resume','merge','rollback']},node:text},
    run:(a,e)=>service.control(e.agent.id,a,e.signal)});
}
