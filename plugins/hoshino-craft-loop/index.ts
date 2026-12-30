import type {Context} from '../../node-host/src/platform.js';
import {CraftService,turnInput} from './service.js';
import {blueprint,kinds,plans} from './planner.js';
export const name='hoshino-craft-loop';
export const inject=['agents','tools','attachments','llm','studioRuntime','hoshinoBrowser','hoshinoMeshCheck','hoshinoFrameCheck',
  'hoshinoHive','hoshinoTimeline','hoshinoSwarm','hoshinoDeliveryGate','hoshinoUnified','hoshinoDiet'];
declare module '@deepseek-ai/cordis'{interface Context{hoshinoCraft:CraftService}}

const str={type:'string'},list={type:'array',items:str};
const recipe={path:{...str,required:true},kind:{...str,enum:[...kinds]},animate:{type:'boolean'},linked:{type:'boolean'},
  links:{type:'array',items:list,description:'Pairs of part IDs, e.g. [["lever","pivot"]]. Or use data-connect.'},
  actions:{type:'array',items:{type:'object',additionalProperties:false,properties:{
    kind:{type:'string',enum:['tap','fill','focus','swipe','wait','press','scroll']},selector:str,value:str,
    x:{type:'number'},y:{type:'number'},x2:{type:'number'},y2:{type:'number'},ms:{type:'number'}}}},
  expect:{...str,description:'New visible label after input'},interactive:{type:'boolean'},budget:{type:'integer'},
  audio:{type:'boolean'},citations:{type:'boolean'}};
export function apply(ctx:Context){
  const service=new CraftService(ctx),rt=ctx.studioRuntime;
  ctx.provide('hoshinoCraft',service);
  ctx.effect(()=>ctx.hoshinoUnified.component('craft-loop','signals','作品渲染、几何验收、局部修复和同模候选',
    ['plugins/hoshino-craft-loop/index.ts','plugins/hoshino-craft-loop/refiner.ts'],{switch:['craftLoop','交付前核对本轮渲染证据',true]}));
  ctx.on('agent/disposed',({agent})=>service.forget(agent.id));
  rt.register(ctx,{name:'craft_plan',description:'Get a short checklist before writing the actual deliverable. Includes required interaction, contact and motion tests.',
    parameters:{kind:{...str,enum:[...kinds]},goal:str},readOnly:true,run:async(a,e)=>{
      const goal=a.goal??turnInput(e.agent).human;
      return {checks:a.kind?[blueprint(a.kind,goal)]:plans(goal)};
    }});
  rt.register(ctx,{name:'craft_status',description:'List prior inspection evidence and draft/final images for this session. Delivery rechecks file hashes.',
    parameters:{},readOnly:true,run:async(_,e)=>service.status(e.agent.id)});
  rt.register(ctx,{name:'craft_audit',description:'Render a local SVG/standalone HTML, Markdown with Mermaid, image, GLB or video. Supply actual touch actions + expect for interactive work. Returns JPEG sheet, issues and hashes. Other domains read real delivery evidence.',
    parameters:recipe,run:(a,e,root)=>service.run(e.agent,root,e.signal,a,false)});
  rt.register(ctx,{name:'craft_refine',description:'Inspect one local artifact using the current image-capable model. Sends the small sheet, short source excerpts and defect table to it. limit=0 for critique only, otherwise permit up to three exact local apply_patch calls and re-render each.',
    parameters:{...recipe,limit:{type:'integer'}},run:(a,e,root)=>service.run(e.agent,root,e.signal,a,true)});
  rt.register(ctx,{name:'craft_tournament',description:'Create 2–3 worktrees from the same clean Git baseline and model. Pass distinct styles, identical owned paths and committed Node tests. For visual work supply target as craft_audit arguments. Merge only a rechecked winner.',
    parameters:{goal:{...str,required:true},styles:{...list,required:true},owned:{...list,required:true},
      tests:{...list,required:true},core:{type:'string',enum:['dsh','codex']},target:{type:'json'},merge:{type:'boolean'}},
    run:(a,e,root)=>service.tournament.conduct(e.agent,root,a,e.signal,turnInput(e.agent).turn)});
}
