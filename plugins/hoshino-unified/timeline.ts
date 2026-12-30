import type {Context} from '../../node-host/src/platform.js';
import type {} from '@deepseek-ai/dsh-working-directory';
import type {} from '@deepseek-ai/dsh-api-session-controller';
import type {StudioRuntime} from './studio.js';
import {TimeTravel} from './time-travel.js';
import {WorktreeSwarm} from './swarm.js';
import {Worktrees} from './worktree.js';
import {join} from 'node:path';
import {createHash} from 'node:crypto';
import {mkdir} from 'node:fs/promises';
export function installTimeline(ctx:Context,rt:StudioRuntime,wt:Worktrees,home:string,workspace:string){
  const swarm=new WorktreeSwarm(wt,rt);
  const snapshots=new TimeTravel(join(home,'state','timeline'),workspace,wt,{
    async forkDsh(owner,seq,id,cwd){
      const controller=ctx.get('sessionController'),dirs=ctx.get('workingDirectory');
      if(!controller||!dirs)throw Error('DSH 会话控制器未就绪');
      const result=await controller.forkSession(owner as any,()=>({
        cut:{kind:'exact',seq:seq as any},
        afterPresetMount:async(_,agent)=>{await dirs.set(agent,cwd);}
      }));
      const opts=ctx.get('mobilePolicy')?.options,source=opts?.get(owner);
      if(source)opts?.set(result.sessionId,{...source});
      return result.sessionId;
    },
    async forkCodex(sid,cwd,point){
      const native=ctx.get('hoshinoCodex');
      if(!native)throw Error('Codex 未就绪');
      return native.forkInto(sid,cwd,point);
    },
    async rollbackDsh(sid){await ctx.get('workspaceRegistry')?.deleteSession(sid as any);}
  });
  ctx.provide('hoshinoTimeline',snapshots);
  ctx.provide('hoshinoSwarm',swarm);
  ctx.on('session/event',(session:any,e:any)=>{
    if(e.type!=='turn/end'||!session.id)return;
    const owner=String(session.id);
    const root=wt.forSession(owner)?.path??ctx.get('workingDirectory')?.get(session)??session.header?.cwd;
    if(!root||!Number.isInteger(e.seq))return;
    const native=ctx.get('hoshinoCodex');
    const codex=native?.checkpoint(owner);
    const op=snapshots.capture({owner,root,seq:e.seq,turn:Number(e.data?.turn??0),codex});
    ctx.fiber.task(()=>op.catch(()=>{}));
  });
  const id={type:'string'},list={type:'array',items:id};
  rt.register(ctx,{name:'worktree_swarm',description:'Create an exclusive writer on a clean Git project (owned and contracts are relative paths), compare, or integrate several writers after intersection tests and fast-forward checks.',
    parameters:{action:{type:'string',enum:['create','list','merge','compare'],required:true},task:id,writer:id,owned:list,contracts:list,ids:list,tests:list},
    run:async(a,e,root)=>{
      const ids:string[]=a.ids??[];
      if(ids.some(id=>wt.get(id).base!==root))throw Error('工作副本不属于当前项目');
      if(a.action==='list')return wt.list().filter(w=>w.base===root);
      if(a.action==='compare')return snapshots.compare(ids[0],ids[1]);
      if(a.action==='merge')return swarm.merge(ids,a.tests,e.signal);
      if(a.action!=='create')throw Error('工作副本操作无效');
      const w=await swarm.create(root,a.task??'分支任务',a.owned,a.contracts??[],a.writer);
      if(a.writer){
        const agent=ctx.agents.get(a.writer);
        try{
          if(!agent||agent===e.agent)throw Error('请选择活动的独立写者');
          await ctx.get('workingDirectory')!.set(agent,w.path,e.signal);
        }catch(err){await wt.discard(w.id);throw err;}
      }
      return w;
    }});
  rt.register(ctx,{name:'time_travel',description:'List verified end-of-turn snapshots or fork an earlier DSH and optional Codex turn into its own worktree. Does not overwrite the current project.',
    parameters:{action:{type:'string',required:true,enum:['list','fork']},seq:{type:'number'},label:id},
    run:async(a,e)=>a.action==='fork'?snapshots.fork(e.agent.id,a.seq,a.label):snapshots.list(e.agent.id)});
}
declare module '@deepseek-ai/cordis'{interface Context{hoshinoTimeline:TimeTravel;hoshinoSwarm:WorktreeSwarm}}
