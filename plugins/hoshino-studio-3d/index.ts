import {blenderMesh} from './blender-mesh.js';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/studio.js';
import {meshTask} from './mesh-qa.js';
declare module '@deepseek-ai/cordis'{interface Context{hoshinoMeshCheck:typeof meshTask}}
export const name='hoshino-studio-3d';
export const inject=['studioRuntime','tools','hoshinoUnified'];
export function apply(ctx:Context){
  ctx.provide('hoshinoMeshCheck',meshTask);
  const rt=ctx.studioRuntime;
  ctx.effect(()=>ctx.hoshinoUnified.component('studio-3d','executors','三维建模与拓扑检查',['plugins/hoshino-studio-3d/index.ts']));
  rt.register(ctx,{name:'model3d_blender',description:'Desktop Blender Cycles turntable. Input is validated as a self-contained GLB before launch.',
    parameters:{path:{type:'string',required:true},output:{type:'string',required:true},frames:{type:'number'},compute:{type:'string',enum:['auto','local','worker']}},
    run:async(a,e,root)=>{
      const local=()=>blenderMesh(rt,root,a.path,a.output,a.frames,e.signal);
      const mesh=ctx.get('hoshinoMesh');
      return mesh?mesh.route(e.agent.id,root,{task:'blender',path:a.path,output:a.output,frames:a.frames},e.signal,local,a.compute):local();
    }});
  for(const [kind,description] of [
    ['build','Export a GLB from Sculta-Pipe code or a local Python primitive, then inspect the actual exported topology.'],
    ['qa','Check GLB edge manifold, winding, volume, triangle count, origin and scale.'],
    ['turntable','Render four lit, depth-tested views of an existing GLB as one 1080 JPEG.']
  ] as const){
    rt.register(ctx,{name:'model3d_'+kind,description,
      parameters:{path:{type:'string',required:true},budget:{type:'number'},plate:{type:'string'},
        ...(kind==='build'?{shape:{type:'string',enum:['box','sphere','cylinder','gyroscope']},
          code:{type:'string'},dimensions:{type:'array',items:{type:'number'}},bevel:{type:'number'}}:{})},
      run:(a,e,root)=>meshTask(rt,root,a,kind,e.signal,e.agent.id)});
  }
}
