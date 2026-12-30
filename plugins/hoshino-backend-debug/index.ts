import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/studio.js';
import type {} from '../hoshino-token-diet/index.js';
import {Backend} from './runner.js';
export const name='hoshino-backend-debug';
export const inject=['studioRuntime','tools','hoshinoUnified','hoshinoDiet'];
declare module '@deepseek-ai/cordis'{interface Context{hoshinoBackend:Backend}}
export function apply(ctx:Context){
  const rt=ctx.studioRuntime,svc=new Backend(rt,ctx.hoshinoDiet.redact);
  ctx.provide('hoshinoBackend',svc);
  ctx.effect(()=>ctx.hoshinoUnified.component('backend-debug','executors','本地服务契约测试',['plugins/hoshino-backend-debug/index.ts']));
  ctx.on('agent/disposed',({agent})=>{void svc.dispose(agent.id);});
  ctx.effect(()=>rt.onStop(sid=>{void svc.dispose(sid);}));
  ctx.effect(()=>()=>{void svc.dispose();});
  const id={type:'string',required:true};
  const contract={path:{type:'string'},method:{type:'string',enum:['GET','POST','PUT','PATCH','DELETE']},
    kind:{type:'string',enum:['normal','invalid','boundary']},body:{type:'string'},schema:{type:'string'},status:{type:'number'}};
  rt.register(ctx,{name:'service_launch',description:'Launch a local Node or Python entry in an isolated process group. The app must listen on HOST and PORT and expose health (default /health).',
    parameters:{entry:id,args:{type:'array',items:{type:'string'}},health:{type:'string'},timeoutMs:{type:'number'}},
    run:(a,e,root)=>svc.launch(root,e.agent.id,a,e.signal)});
  rt.register(ctx,{name:'service_probe',description:'Assert status and JSON schema on the current session’s launched service. Supply body and schema as JSON strings.',
    parameters:{id,...contract},run:(a,e)=>svc.probe(e.agent.id,a.id,a,e.signal)});
  rt.register(ctx,{name:'service_logs',description:'Incremental, redacted log tail. Use the returned cursor as since.',
    parameters:{id,since:{type:'number'}},readOnly:true,run:async(a,e)=>{
      const {text,...r}=svc.logs(e.agent.id,a.id,a.since);
      if(!text)return {...r,text};
      const result=await ctx.hoshinoDiet.pack(e.agent.id,text,/\berror|fail|panic|exception/i.test(text)?1:0,e.signal);
      return {...r,text:result.text,uri:result.uri};
    }});
  rt.register(ctx,{name:'service_bench',description:'Replay a seeded test matrix against this process only. Report throughput, P50, P95, P99, mismatches and response classes.',
    parameters:{id,seeds:{type:'array',items:{type:'number'}},count:{type:'number'},concurrency:{type:'number'},
      cases:{type:'array',required:true,items:{type:'object',additionalProperties:false,properties:contract}}},
    run:(a,e)=>svc.bench(e.agent.id,a.id,a.cases,a.seeds??[17,67,109],a.count,a.concurrency,e.signal)});
  rt.register(ctx,{name:'service_teardown',description:'Stop the owned process group. Verify the group is gone and its loopback port can be rebound.',
    parameters:{id},run:(a,e)=>svc.stop(e.agent.id,a.id)});
}
